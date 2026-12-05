package dev.doona.android.feature.subscriptions

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.attempt
import dev.doona.android.feature.errorCode
import dev.doona.android.feature.localnetwork.LocalNetworkAccess
import dev.doona.android.feature.model.RvSubscription
import dev.doona.android.honk.DaeSubscription
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeCatalog
import dev.doona.android.honk.NativeConfig
import dev.doona.android.honk.daeSubscription
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * A subscription's page as it is drawn: the subscription and the sheet open on it. Once a
 * read finds no such provider (removed here or elsewhere, or before a back stack restored after process death) [gone]
 * is set and the page leaves; [sub] then stays the last one read, so the page is still drawn while it leaves. Before
 * the first read the page draws nothing and stays. While the page's own update runs, [updating] is set and 立即更新 waits;
 * one another page started is honk's to refuse ([ErrorCode.Busy]). [editable] while honk edits the subscription itself,
 * which the update interval needs; [cleared] after an edit for which honk dropped the nodes, until the next read.
 * [route] is the download route the subscription itself is fetched by, null when unknown, and [routeGroups] the groups
 * honk lists for one; [routeEditable] while its entry is in a file doona can rewrite, which a route needs.
 */
@Immutable
internal data class SubDetailUiState(
    val sub: RvSubscription?,
    val sheet: RvSubDetailState = RvSubDetailState(),
    val gone: Boolean = false,
    val readError: ErrorCode? = null,
    val updating: Boolean = false,
    val editable: Boolean = false,
    val cleared: Boolean = false,
    val route: String? = null,
    val routeGroups: List<String> = emptyList(),
    val routeEditable: Boolean = false,
)

/** honk's provider as last read, and whether honk edits it; [gone] once a read finds none. */
private data class SubRead(
    val sub: RvSubscription? = null,
    val gone: Boolean = false,
    val error: ErrorCode? = null,
    val retryName: String? = null,
    val editable: Boolean = false,
    val cleared: Boolean = false,
    val route: String? = null,
    val groups: List<String> = emptyList(),
    val routeEditable: Boolean = false,
)

/**
 * Subscription [id]'s page state holder (plan §2.2): honk's provider, read on [io] at start and after each change. The
 * page offers 立即更新, 重新命名, the User-Agent and update interval sheets and 刪除訂閱. honk edits a subscription
 * declared in its main file itself (`PATCH /x-honk/providers/{id}`) and answers with it, its id new when its
 * User-Agent changed; one declared in an included file is renamed or given a User-Agent by rewriting its entry in the
 * `subscription {}` block, as doona web does, and honk reloads, after which the page follows it by its name. Only
 * honk's edit sets the interval, and only the rewrite the download route, which honk's edit has no field for. A call that fails leaves the subscription as honk has it and says why: a rename
 * under its field, the others in the page's banner.
 */
internal class SubDetailViewModel(
    api: NativeApi,
    private var id: String,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val localNetwork: LocalNetworkAccess = LocalNetworkAccess { true },
) : ViewModel() {
    private val catalog = NativeCatalog(api)
    private val config = NativeConfig(api)
    private val read = MutableStateFlow(SubRead())
    private val sheet = MutableStateFlow(RvSubDetailState())
    private val updating = MutableStateFlow(false)
    private var reading: Job? = null

    /** The link honk gave with the last read, kept for [copyLink] alone: never in the page's state, never logged. */
    private var link: String? = null

    val uiState: StateFlow<SubDetailUiState> =
        combine(read, sheet, updating) { read, sheet, updating -> SubDetailUiState(read.sub, sheet, read.gone, read.error, updating, read.editable, read.cleared, read.route, read.groups, read.routeEditable) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_MS), SubDetailUiState(null))

    init {
        load()
    }

    fun retryRead() = load(read.value.retryName)

    /** Reads the provider again, by [name] after a change to its entry, else by its id; a failed read keeps the last. */
    private fun load(name: String? = null) {
        reading?.cancel()
        reading = viewModelScope.launch {
            val provider = withCatalog { providers().firstOrNull { if (name != null) it.name == name else it.id == id } }.getOrElse { e ->
                read.update { it.copy(error = e.errorCode(), retryName = name) }
                return@launch
            }
            if (provider == null) {
                read.update { it.copy(gone = true) }
                return@launch
            }
            val files = withCatalog { config.config() }.getOrNull()
            val declared = files?.sources?.firstOrNull { daeSubscription(it.content, provider.name) != null }
            // Unknown, the page keeps to rewriting the entry, which works wherever it is declared.
            val editable = declared != null && declared.id == files?.main?.id && withCatalog { canEditProviders() }.getOrDefault(false)
            val groups = withCatalog { summaries() }.getOrDefault(emptyList())
            // The entry's own route names a group; honk's names it by id, and says what applies when the entry sets none.
            val route = declared?.let { daeSubscription(it.content, provider.name)?.route } ?: when (provider.download?.route) {
                ROUTE_DIRECT -> ROUTE_DIRECT

                ROUTE_ROUTING -> ROUTE_ROUTING

                // A group the list does not name, or a list that could not be read: unknown, not the routing rules.
                "group" -> groups.firstOrNull { it.id == provider.download?.groupId }?.name

                else -> null
            }
            id = provider.id
            link = provider.urlRedacted
            read.value = SubRead(rvSubscription(provider), editable = editable, route = route, groups = groups.map { it.name }, routeEditable = declared?.writable == true)
        }
    }

    /** Hands the subscription's link to [copy] (the clipboard), when honk gave one. */
    fun copyLink(copy: (String) -> Unit) {
        link?.let(copy)
    }

    fun change(state: RvSubDetailState) = sheet.update { state }

    /** Updates through honk (重試 on the banner, again), then runs [done]; a refusal shows the banner, saying why. */
    fun update(done: () -> Unit = {}) {
        // honk-gap:sub-refresh-state
        if (!updating.compareAndSet(expect = false, update = true)) return
        call({ code ->
            if (code == ErrorCode.FetchFailed || code == ErrorCode.ParseFailed || code == ErrorCode.TooLarge || code == ErrorCode.PublicationDegraded) load()
            RvSubDetailFailure.Update(code)
        }) {
            withCatalog {
                try {
                    refreshAsking(id, localNetwork)
                } finally {
                    updating.value = false
                }
            }.onSuccess {
                load()
                done()
            }
        }
    }

    /**
     * Renames the provider's entry; a refusal (a name already in use, which honk's reload rejects, among them) opens
     * the sheet again on [name] with why under it.
     */
    fun rename(name: String) {
        viewModelScope.launch {
            save(buildJsonObject { put("name", name) }, follow = name) { it.renamed(name) }
                .onFailure { e -> sheet.update { it.copy(sheet = RvSubSheet.Rename, name = name, renameFailed = e.errorCode()) } }
        }
    }

    /** Saves [userAgent], null for honk's default (重試 on the banner, again); a refusal shows the banner, saying why. */
    fun setUserAgent(userAgent: String?) = call({ RvSubDetailFailure.UserAgent(it, userAgent) }) {
        save(buildJsonObject { put("user_agent", userAgent) }) { it.withUserAgent(userAgent) }
    }

    /** Sets the update interval in [seconds], 0 for none, through honk's edit (重試 on the banner, again). */
    fun setInterval(seconds: Int) = call({ RvSubDetailFailure.Interval(it, seconds) }) { patch(buildJsonObject { put("update_interval", seconds) }) }

    /**
     * Sets the download [route] by rewriting the entry (重試 on the banner, again), [ROUTE_ROUTING] written out too: an
     * entry without one takes `assets.route`, direct in the starting configuration. Once the page has read the
     * provider again, it is updated through that route.
     */
    fun setRoute(route: String) = call({ RvSubDetailFailure.Route(it, route) }) {
        withCatalog { edit { it.withRoute(route) } }.map { name ->
            load(name)
            reading?.join()
            update()
        }
    }

    /**
     * Deletes through honk (重試 on the banner, again); a refusal shows the banner over the page, saying why.
     */
    fun delete() = call({ code ->
        // A delete honk did not confirm may have landed: the read finds out.
        if (code == ErrorCode.NotFound || code == ErrorCode.Unconfirmed) load()
        RvSubDetailFailure.Delete(code)
    }) { withCatalog { removeProvider(id) }.onSuccess { read.update { it.copy(gone = true) } } }

    /** The provider [name]'s entry and the configuration file that holds it; null when no file has one. */
    private fun entry(name: String) = config.config().sources.firstNotNullOfOrNull { source -> daeSubscription(source.content, name)?.let { source to it } }

    /**
     * [fields] through honk's edit when it makes one, else [source] of the provider's entry and a read by its name
     * after the change, [follow] for a rename.
     */
    private suspend fun save(fields: JsonObject, follow: String? = null, source: (DaeSubscription) -> String): Result<Unit> =
        if (read.value.editable) patch(fields) else withCatalog { edit(source) }.map { load(follow ?: it) }

    /** [fields] through honk's edit; the page takes the provider honk answers, its id and node count included. */
    private suspend fun patch(fields: JsonObject): Result<Unit> = withCatalog { editProvider(id, fields) }.map { edit ->
        reading?.cancel()
        id = edit.provider.id
        link = edit.provider.urlRedacted
        read.value = SubRead(rvSubscription(edit.provider), editable = true, cleared = edit.nodesCleared, route = read.value.route, groups = read.value.groups, routeEditable = read.value.routeEditable)
    }

    /** Replaces the file holding the provider's entry with [change] of it, and waits for honk's reload; the provider's name. */
    private suspend fun edit(change: (DaeSubscription) -> String): String {
        val name = checkNotNull(read.value.sub) { "a change before the first read" }.name
        val (source, entry) = entry(name) ?: throw EngineException(ErrorCode.NotFound)
        config.replace(source, change(entry))
        return name
    }

    /** Runs [action] in place of the banner; its refusal becomes the banner [failure] makes of its code. */
    private fun call(failure: (ErrorCode) -> RvSubDetailFailure, action: suspend () -> Result<*>) {
        sheet.update { it.copy(failed = null) }
        viewModelScope.launch {
            action().onFailure { e ->
                val failed = failure(e.errorCode())
                sheet.update { it.copy(failed = failed) }
            }
        }
    }

    /** [action] on honk's catalog on [io], through [attempt]. */
    private suspend fun <T> withCatalog(action: suspend NativeCatalog.() -> T): Result<T> = attempt { withContext(io) { catalog.action() } }
}
