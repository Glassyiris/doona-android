package dev.doona.android.feature.connections

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.doona.android.engine.ErrorCode
import dev.doona.android.engine.InstalledApp
import dev.doona.android.engine.InstalledApps
import dev.doona.android.feature.errorCode
import dev.doona.android.feature.model.CoreNodePlaces
import dev.doona.android.feature.model.NodePlaces
import dev.doona.android.honk.HonkConnection
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeCatalog
import dev.doona.android.honk.NativeConnections
import dev.doona.android.honk.NativeRouting
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal sealed interface CloseResult {
    data object Closing : CloseResult
    data object Closed : CloseResult
    data object NotClosable : CloseResult
    data class Failed(val code: ErrorCode) : CloseResult
}

/** What 全部關閉 did: how many are closed, and how many are skipped and may still be open. */
internal data class CloseAllCount(val closed: Int, val skipped: Int)

/**
 * 連線's state holder, shared by the list and a connection's page: [watch] reads the connections honk has open with the
 * groups and nodes they went through; [close] closes one and reads again, [closeAll] the ones the page lists, and a
 * closed connection leaves the list at once. A failed read keeps what was shown.
 */
class ConnectionsViewModel internal constructor(
    api: NativeApi,
    private val apps: InstalledApps,
    private val places: NodePlaces,
    private val clock: () -> Long,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val connections = NativeConnections(api)
    private val catalog = NativeCatalog(api)
    private val routing = NativeRouting(api)
    private val state = MutableStateFlow(RvConnectionsUi())
    internal val refresh = Channel<Unit>(Channel.CONFLATED)
    internal val closeNotices = mutableStateMapOf<String, CloseResult>()

    /** The last 全部關閉's counts, until the page's banner is dismissed. */
    internal var closedAll by mutableStateOf<CloseAllCount?>(null)

    /** The session whose 全部關閉 is running, null when none is. */
    internal var closingAll by mutableStateOf<Long?>(null)
        private set

    internal val ui: StateFlow<RvConnectionsUi> = state.asStateFlow()

    internal fun watch(session: Long?) = viewModelScope.launch {
        if (state.value.session != session) {
            closeNotices.clear()
            closedAll = null
            state.value = RvConnectionsUi(session = session)
        }
        if (session == null) return@launch
        // An app is looked up once a watch: honk repeats a uid on every read.
        val owners = HashMap<Long, InstalledApp?>()
        val owner = { uid: Long -> if (uid in owners) owners[uid] else apps.owner(uid).also { owners[uid] = it } }
        // A rule list honk cannot read now only leaves each rule's place unknown; the connections still show.
        var mapper: Pair<String?, (HonkConnection) -> RvConnection>? = null
        var ticks = 0
        while (true) {
            withContext(io) {
                runCatching {
                    val page = connections.list()
                    mapper = refreshMapper(mapper, ticks++, owner)
                    RvConnectionsUi(page.rows.map(checkNotNull(mapper).second), clock(), loaded = true, session = session, truncatedTotal = if (page.truncated) page.totalTcp + page.totalUdp else null)
                }
            }.onSuccess { next ->
                if (state.value.session != session) return@launch
                if (next.truncatedTotal == null) closeNotices.keys.removeAll { closed -> next.connections.none { it.id == closed } }
                // A read sent before a close ended still lists the connection.
                state.value = next.copy(connections = next.connections.filterNot { closeNotices[it.id] == CloseResult.Closed })
            }.onFailure { if (state.value.session == session) state.value = state.value.copy(error = it.errorCode()) }
            withTimeoutOrNull(MS_PER_SECOND) { refresh.receive() }
        }
    }

    private fun refreshMapper(
        current: Pair<String?, (HonkConnection) -> RvConnection>?,
        tick: Int,
        owner: (Long) -> InstalledApp?,
    ): Pair<String?, (HonkConnection) -> RvConnection> {
        if (current != null && tick % MAPPER_CHECK_TICKS != 0) return current
        val rules = runCatching { routing.rules() }.getOrNull()
        if (current != null && (rules == null || rules.generationId == current.first)) return current
        return rules?.generationId to connectionMapper(catalog.groups(), catalog.nodes(), places, rules?.rules.orEmpty(), owner)
    }

    internal fun canClose(id: String): Boolean = closeNotices[id].let { it == null || it is CloseResult.Failed }

    internal fun close(session: Long, id: String) {
        if (ui.value.session != session || !canClose(id)) return
        viewModelScope.launch { end(session, id) }
    }

    /**
     * Closes [ids], [CLOSES_AT_ONCE] at a time, as honk's bulk close cannot name them; one already gone counts as closed,
     * one honk refuses or does not answer in [CLOSE_WAIT_MS] as skipped.
     */
    internal fun closeAll(session: Long, ids: List<String>) {
        if (ui.value.session != session || closingAll == session) return
        closedAll = null
        closingAll = session
        viewModelScope.launch {
            val permits = Semaphore(CLOSES_AT_ONCE)
            val closed = ids.map { id -> async { permits.withPermit { end(session, id) } } }.awaitAll().count { it }
            if (closingAll == session) closingAll = null
            if (ui.value.session != session) return@launch
            closedAll = CloseAllCount(closed, ids.size - closed)
        }
    }

    /** Asks honk to close [id] and takes it off the list once it has; true when it is closed. */
    private suspend fun end(session: Long, id: String): Boolean {
        if (ui.value.session != session) return false
        closeNotices[id] = CloseResult.Closing
        // The core's call cannot be cancelled, so it runs apart from the wait for it.
        val call = viewModelScope.async(io) {
            when (val error = runCatching { connections.close(id) }.exceptionOrNull()?.errorCode()) {
                null, ErrorCode.NotFound -> CloseResult.Closed
                ErrorCode.InvalidArgument, ErrorCode.Unsupported -> CloseResult.NotClosable
                else -> CloseResult.Failed(error)
            }
        }
        val result = withTimeoutOrNull(CLOSE_WAIT_MS) { call.await() } ?: CloseResult.Failed(ErrorCode.Busy)
        if (ui.value.session == session) {
            if (id in closeNotices) closeNotices[id] = result
            if (result == CloseResult.Closed) {
                state.value = state.value.copy(connections = state.value.connections.filterNot { it.id == id })
                refresh.trySend(Unit)
            }
        }
        return result == CloseResult.Closed
    }

    companion object {
        /** How long a close is waited for: honk answers one it can make at once. */
        internal const val CLOSE_WAIT_MS = 3_000L
        private const val CLOSES_AT_ONCE = 16
        private const val MAPPER_CHECK_TICKS = 5

        internal fun factory(api: NativeApi, apps: InstalledApps, places: NodePlaces = CoreNodePlaces): ViewModelProvider.Factory = viewModelFactory {
            initializer { ConnectionsViewModel(api, apps, places, System::currentTimeMillis) }
        }
    }
}
