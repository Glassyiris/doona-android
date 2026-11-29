package dev.doona.android.feature.connections

import androidx.compose.runtime.mutableStateMapOf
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
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeCatalog
import dev.doona.android.honk.NativeConnections
import dev.doona.android.honk.NativeRouting
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal sealed interface CloseResult {
    data object Closing : CloseResult
    data object Closed : CloseResult
    data object NotClosable : CloseResult
    data class Failed(val code: ErrorCode) : CloseResult
}

/**
 * 連線's state holder, shared by the list and a connection's page: [watch] reads the connections honk has open with the
 * groups and nodes they went through; [close] closes one and reads again. A failed read keeps what was shown.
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

    internal val ui: StateFlow<RvConnectionsUi> = state.asStateFlow()

    internal fun watch(session: Long?, id: String? = null) = viewModelScope.launch {
        if (state.value.session != session) {
            closeNotices.clear()
            state.value = RvConnectionsUi(session = session)
        }
        if (session == null) return@launch
        // An app is looked up once a watch: honk repeats a uid on every read.
        val owners = HashMap<Long, InstalledApp?>()
        val owner = { uid: Long -> if (uid in owners) owners[uid] else apps.owner(uid).also { owners[uid] = it } }
        // A rule list honk cannot read now only leaves each rule's place unknown; the connections still show.
        val map by lazy(LazyThreadSafetyMode.NONE) { connectionMapper(catalog.groups(), catalog.nodes(), places, runCatching { routing.rules().rules }.getOrDefault(emptyList()), owner) }
        while (true) {
            withContext(io) {
                runCatching {
                    val page = connections.list()
                    RvConnectionsUi(page.rows.map(map), clock(), loaded = true, session = session, truncatedTotal = if (page.truncated) page.totalTcp + page.totalUdp else null)
                }
            }.onSuccess { next ->
                if (state.value.session != session) return@launch
                if (next.truncatedTotal == null) closeNotices.keys.removeAll { closed -> next.connections.none { it.id == closed } }
                if (id == null || next.truncatedTotal == null || next.connections.any { it.id == id } || !state.value.loaded) state.value = next
            }.onFailure { if (state.value.session == session) state.value = state.value.copy(error = it.errorCode()) }
            withTimeoutOrNull(MS_PER_SECOND) { refresh.receive() }
        }
    }

    internal fun canClose(id: String): Boolean = closeNotices[id].let { it == null || it is CloseResult.Failed }

    internal fun close(session: Long, id: String) {
        if (ui.value.session != session || !canClose(id)) return
        closeNotices[id] = CloseResult.Closing
        viewModelScope.launch {
            val error = withContext(io) { runCatching { connections.close(id) }.exceptionOrNull()?.errorCode() }
            if (ui.value.session == session && id in closeNotices) {
                closeNotices[id] = when (error) {
                    null, ErrorCode.NotFound -> CloseResult.Closed.also { refresh.trySend(Unit) }
                    ErrorCode.InvalidArgument, ErrorCode.Unsupported -> CloseResult.NotClosable
                    else -> CloseResult.Failed(error)
                }
            }
        }
    }

    companion object {
        internal fun factory(api: NativeApi, apps: InstalledApps, places: NodePlaces = CoreNodePlaces): ViewModelProvider.Factory = viewModelFactory {
            initializer { ConnectionsViewModel(api, apps, places, System::currentTimeMillis) }
        }
    }
}
