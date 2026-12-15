package dev.doona.android.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.doona.android.engine.Engine
import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import dev.doona.android.engine.Status
import dev.doona.android.feature.RvActionHaptic
import dev.doona.android.feature.RvRejectHaptic
import dev.doona.android.feature.errorCode
import dev.doona.android.feature.model.RvGeoDetails
import dev.doona.android.feature.model.RvGeoKind
import dev.doona.android.feature.model.RvGeoOrigin
import dev.doona.android.feature.model.RvGeoSources
import dev.doona.android.feature.model.RvGeoUpdate
import dev.doona.android.feature.rvAnswered
import dev.doona.android.feature.subscriptions.urlProblem
import dev.doona.android.honk.NativeSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URI
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The two download lists as the page edits them, each in the order honk tries its addresses. */
internal data class GeoLists(val geoip: List<String>, val geosite: List<String>) {
    /** A list with no address: honk takes none, so the draft cannot be saved while one is empty. */
    val hasEmpty: Boolean get() = geoip.isEmpty() || geosite.isEmpty()

    fun of(kind: RvGeoKind): List<String> = if (kind == RvGeoKind.GeoIp) geoip else geosite

    fun with(kind: RvGeoKind, urls: List<String>): GeoLists = if (kind == RvGeoKind.GeoIp) copy(geoip = urls) else copy(geosite = urls)

    /** These lists once honk's read moved from [was] to [now]: a list nobody edited since [was] takes honk's, an edited one stays. */
    fun following(was: GeoLists, now: GeoLists): GeoLists =
        GeoLists(if (geoip == was.geoip) now.geoip else geoip, if (geosite == was.geosite) now.geosite else geosite)
}

/** The address being typed on 新增下載位址's sheet, for the file it is added to. */
internal data class GeoAdding(val kind: RvGeoKind, val text: String)

/** What is wrong with an address typed for a list, one for each rule honk's address schema and limit state. */
internal enum class GeoUrlProblem { Scheme, Userinfo, Fragment, TooLong, Duplicate, Full }

/**
 * Why the last save or reset did not land: honk's [code], and for a refused input (400) honk's own [message]. [unavailable]:
 * honk could not take the request now (503), which is not another change being applied.
 */
internal sealed interface GeoDataFailure {
    val code: ErrorCode
    val unavailable: Boolean

    data class Save(override val code: ErrorCode, val message: String?, override val unavailable: Boolean = false) : GeoDataFailure

    data class Reset(override val code: ErrorCode, override val unavailable: Boolean = false) : GeoDataFailure
}

/**
 * What GeoIP/GeoSite shows: the loaded files ([details]) and the download addresses honk uses ([sources], null while
 * honk keeps none to edit), the lists as the user edited them ([draft], honk's own while nothing is changed), the open
 * add sheet ([adding]), where the update stands ([update], with honk's error code in [updateReason]), whether the
 * sources were just [saved], the last [failure] and the last read's [readFailure]. [writing]: a save or a reset is in
 * flight, and nothing is edited or sent meanwhile; [reading]: honk is read, and a retry waits for it. [connected] is
 * whether the VPN runs, which an update needs.
 */
internal data class GeoDataUiState(
    val details: RvGeoDetails? = null,
    val sources: RvGeoSources? = null,
    val draft: GeoLists? = null,
    val adding: GeoAdding? = null,
    val update: RvGeoUpdate = RvGeoUpdate.Idle,
    val updateReason: String? = null,
    val saved: Boolean = false,
    val failure: GeoDataFailure? = null,
    val readFailure: ErrorCode? = null,
    val connected: Boolean = true,
    val writing: Boolean = false,
    val reading: Boolean = false,
) {
    /** The edited lists differ from honk's. */
    val changed: Boolean get() = sources != null && draft != null && draft != GeoLists(sources.geoip, sources.geosite)

    /** A change to send: there is one, no list is empty and no other save is in flight. */
    val canSave: Boolean get() = changed && draft?.hasEmpty == false && !writing

    /** An update runs, whoever asked for it: this page, 設定's row, honk's schedule. */
    val updating: Boolean get() = update == RvGeoUpdate.Updating || details?.updating == true
}

/** The address as typed, ready for [geoUrlProblem] and the list: trimmed, its scheme in lower case, the only form honk's schema takes. */
internal fun geoAddress(typed: String): String {
    val url = typed.trim()
    val cut = url.indexOf("://")
    return if (cut > 0) url.substring(0, cut).lowercase() + url.substring(cut) else url
}

/** The longest address honk takes, in characters. */
internal const val GEO_URL_MAX_CHARS = 4096

/**
 * What is wrong with [url] as the next address of a list that holds [listed] and takes at most [max], or null. The
 * address is honk's own schema: an http or https URL with a host that parses as a URL ([urlProblem], as a subscription's),
 * no userinfo, no fragment, at most [GEO_URL_MAX_CHARS] characters, and none already in the list.
 */
internal fun geoUrlProblem(url: String, listed: List<String>, max: Int): GeoUrlProblem? = when {
    url.any { it.isWhitespace() } || urlProblem(url) != null -> GeoUrlProblem.Scheme
    '@' in URI(url).rawAuthority.orEmpty() -> GeoUrlProblem.Userinfo
    '#' in url -> GeoUrlProblem.Fragment
    url.length > GEO_URL_MAX_CHARS -> GeoUrlProblem.TooLong
    url in listed -> GeoUrlProblem.Duplicate
    listed.size >= max -> GeoUrlProblem.Full
    else -> null
}

/**
 * GeoIP/GeoSite's page over honk: the loaded files and the last update ([NativeSettings.geoDetails]) and the download
 * addresses ([NativeSettings.geoSources]), read at the start, when honk opens, and after each change. The user edits
 * the two lists in a draft ([save] sends the lists that differ from honk's in one PATCH); [reset] removes honk's
 * overrides. One of them runs at a time, and nothing is edited while it does. Neither downloads: new addresses are used
 * by the next update, which [update] starts and follows as 設定's row does ([followGeoUpdate]); an update that runs
 * already, whoever started it, is followed instead of asked for again, and one seen on opening is followed by reading
 * alone: only a press sends the request. Each read lands by one rule: a list nobody edited follows honk, an edited one
 * stays. A refusal (400) keeps the draft and says what honk found wrong.
 */
internal class GeoDataViewModel(
    private val engine: Engine,
    private val honk: NativeSettings,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val poll: Duration = 1.seconds,
    private val followFor: Duration = 10.minutes,
) : ViewModel() {
    private val local = MutableStateFlow(GeoDataUiState())
    private var updateJob: Job? = null
    private var reads = 0

    val uiState: StateFlow<GeoDataUiState> = combine(local, engine.status) { state, status -> state.copy(connected = status is Status.Running) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), local.value.copy(connected = engine.status.value is Status.Running))

    init {
        viewModelScope.launch { load() }
        // A read made before honk opened, or while it was in recovery, failed: read again once it answers.
        viewModelScope.launch { engine.ready.drop(1).filter { it }.collect { load() } }
    }

    /** Reads again, the failure of the last change dismissed; edited lists stay, as on every read. Waits for a read in flight. */
    fun retry() {
        val state = local.value
        if (state.reading || state.writing) return
        local.update { it.copy(failure = null) }
        viewModelScope.launch { load() }
    }

    /** Opens the add sheet for [next], types into it, or closes it with null. */
    fun adding(next: GeoAdding?) = local.update { if (next != null && it.adding == null && it.writing) it else it.copy(adding = next) }

    /** Adds the typed address to the end of its list in the draft, when it passes [geoUrlProblem]. */
    fun add() {
        local.update { state ->
            val adding = state.adding
            val draft = state.draft
            val url = geoAddress(adding?.text.orEmpty())
            if (state.writing || adding == null || draft == null || state.sources == null) return@update state
            val listed = draft.of(adding.kind)
            if (geoUrlProblem(url, listed, state.sources.max) != null) return@update state
            state.copy(draft = draft.with(adding.kind, listed + url), adding = null, saved = false)
        }
    }

    /** Takes [url] out of its list in the draft; a list may be emptied, which [GeoDataUiState.canSave] then refuses until an address is added. */
    fun remove(kind: RvGeoKind, url: String) = local.update { state ->
        val draft = state.draft ?: return@update state
        if (state.writing) state else state.copy(draft = draft.with(kind, draft.of(kind) - url), saved = false)
    }

    /**
     * Sends the lists of the draft that differ from honk's in one PATCH, so the other keeps honk's value and its origin;
     * honk then shows the whole as the user's own. What was sent is the draft and honk's lists from then on, until the
     * read after it finds more: a list nobody edited meanwhile follows it, an edited one stays.
     */
    fun save() {
        val state = local.value
        val draft = state.draft ?: return
        val baseline = state.sources ?: return
        if (!state.canSave) return
        val geoip = draft.geoip.takeIf { it != baseline.geoip }
        val geosite = draft.geosite.takeIf { it != baseline.geosite }
        write({ GeoDataFailure.Save(it.errorCode(), (it as? EngineException)?.nativeMessage, it.unavailable()) }, { honk.setGeoSources(geoip, geosite) }) {
            it.copy(sources = it.sources?.copy(origin = RvGeoOrigin.Custom, geoip = draft.geoip, geosite = draft.geosite), draft = draft)
        }
    }

    /** Removes every override and file value (the addresses, the automatic update, the download route, the checksum check), so honk's built-in ones apply again. */
    fun reset() = write({ GeoDataFailure.Reset(it.errorCode(), it.unavailable()) }, { honk.resetGeoSources() }, confirmedByRead = true) { state ->
        // What was edited before the reset is gone with it; an edit after it is kept by the read that follows.
        state.copy(draft = state.sources?.let { GeoLists(it.geoip, it.geosite) })
    }

    /**
     * Runs [send], one at a time; [landed] is the state once honk took it, before it is read again. With [confirmedByRead]
     * the lists on the page are not known until that read, so the saved notice waits for it and a read that fails shows
     * the read's banner instead. [GeoDataUiState.writing] stays set through the send and the read after it, so nothing is
     * edited against lists the read has not replaced yet.
     */
    private fun write(failure: (Throwable) -> GeoDataFailure, send: suspend () -> Unit, confirmedByRead: Boolean = false, landed: (GeoDataUiState) -> GeoDataUiState) {
        if (local.value.writing) return
        local.update { it.copy(failure = null, saved = false, writing = true) }
        viewModelScope.launch {
            try {
                sendAndRead(failure, send, confirmedByRead, landed)
            } finally {
                local.update { it.copy(writing = false) }
            }
        }
    }

    private suspend fun sendAndRead(failure: (Throwable) -> GeoDataFailure, send: suspend () -> Unit, confirmedByRead: Boolean, landed: (GeoDataUiState) -> GeoDataUiState) {
        try {
            withContext(io) { send() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            local.update { it.copy(failure = failure(error)) }
            // A change honk did not confirm may have landed: the read after it lands by the usual rule, so what was edited stays.
            load()
            return
        }
        local.update { landed(it).copy(saved = !confirmedByRead) }
        load()
        if (confirmedByRead) local.update { if (it.readFailure == null && !it.changed) it.copy(saved = true) else it }
    }

    /** 更新 (立即更新 after a save): honk downloads through the VPN, and the page follows it to the end, as 設定's row does. Not while one runs, or honk takes none. */
    fun update() {
        val state = local.value
        if (state.updating || state.details?.canUpdate == false) return
        followUpdate(ask = true)
    }

    /**
     * Follows an update to its end; only with [ask], a press, does it ask honk for one. An update seen on opening is
     * followed by reading alone. When the follow ends and honk still reports an update (the follow ran out of time, or
     * another update began), it is watched again, by reading alone.
     */
    private fun followUpdate(ask: Boolean) {
        if (updateJob?.isActive == true) return
        updateJob = viewModelScope.launch {
            var asking = ask
            do {
                local.update { it.copy(update = RvGeoUpdate.Updating, updateReason = null, saved = false) }
                val done = honk.followGeoUpdate(io, poll, followFor, asking) { local.update { it.copy(update = RvGeoUpdate.Idle) } }
                // However the follow ended, no update runs here any more: a read that fails after it must not leave 更新 off.
                local.update { it.copy(update = done?.update ?: RvGeoUpdate.Failed, updateReason = done?.reason, details = it.details?.copy(updating = false)) }
                val running = load(follow = false)
                asking = false
                if (running) delay(poll)
            } while (running)
        }
    }

    /**
     * Reads the files, whether honk takes an update, and the addresses; the last read of them becomes honk's lists
     * ([GeoDataUiState.sources]), and the draft follows [draftAfter]. A failed read keeps what was read before. An
     * update honk runs is followed, by reading alone, when [follow]. Answers whether honk reports an update running.
     */
    private suspend fun load(follow: Boolean = true): Boolean {
        val (files, canUpdate, sources) = reading { Triple(read { honk.geoFiles() }, read { honk.geoCanUpdate() }, read { honk.geoSources() }) }
        local.update { state ->
            state.copy(
                // A query that failed leaves the files readable and the update off, with the read's banner over a retry.
                details = files.getOrNull()?.copy(canUpdate = canUpdate.getOrDefault(false)) ?: state.details,
                sources = if (sources.isSuccess) sources.getOrNull() else state.sources,
                draft = state.draftAfter(sources),
                readFailure = (files.exceptionOrNull() ?: canUpdate.exceptionOrNull() ?: sources.exceptionOrNull())?.errorCode(),
            )
        }
        val running = files.getOrNull()?.updating == true
        if (follow && running) followUpdate(ask = false)
        return running
    }

    /**
     * The draft once [read] landed: a failed read keeps it; with none yet, honk's lists replace it; otherwise
     * each list nobody edited (it equals what honk gave before) follows honk, and an edited one stays.
     */
    private fun GeoDataUiState.draftAfter(read: Result<RvGeoSources?>): GeoLists? {
        val was = sources?.let { GeoLists(it.geoip, it.geosite) }
        val now = read.getOrNull()?.let { GeoLists(it.geoip, it.geosite) }
        return when {
            read.isFailure -> draft ?: was
            now == null -> null
            draft == null || was == null -> now
            else -> draft.following(was, now)
        }
    }

    private suspend fun <T> reading(block: suspend () -> T): T {
        reads++
        local.update { it.copy(reading = true) }
        try {
            return block()
        } finally {
            reads--
            local.update { it.copy(reading = reads > 0) }
        }
    }

    private suspend fun <T> read(block: suspend () -> T): Result<T> = try {
        Result.success(withContext(io) { block() })
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }

    companion object {
        fun factory(engine: Engine, honk: NativeSettings): ViewModelProvider.Factory = viewModelFactory {
            initializer { GeoDataViewModel(engine, honk) }
        }
    }
}

/** 503 on a write: honk could not take the request now, which is not another change being applied. */
private fun Throwable.unavailable(): Boolean = (this as? EngineException)?.nativeCode == "temporarily_unavailable"

/** GeoIP/GeoSite in the app, over [honk]: the page reads and edits honk's settings whether or not the VPN runs. */
@Composable
internal fun GeoDataRoute(engine: Engine, honk: NativeSettings, onBack: () -> Unit) {
    GeoDataPage(viewModel(factory = GeoDataViewModel.factory(engine, honk)), onBack)
}

/** The page on [viewModel]'s state; the goldens drive their own ViewModel through it. */
@Composable
internal fun GeoDataPage(viewModel: GeoDataViewModel, onBack: () -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // A save or a reset is felt when honk refuses it, an update when honk answers it.
    RvRejectHaptic(state.failure)
    RvActionHaptic(state.update) { before, now -> rvAnswered(before == RvGeoUpdate.Updating, now == RvGeoUpdate.Failed) }
    RvGeoDataScreen(state, GeoDataActions(viewModel::adding, viewModel::add, viewModel::remove, viewModel::save, viewModel::reset, viewModel::update, viewModel::retry), onBack)
}
