package dev.doona.android.feature.diagnostics

import dev.doona.android.R
import dev.doona.android.designsystem.rv.RV_NO_VALUE
import dev.doona.android.engine.ErrorCode
import dev.doona.android.engine.Status
import dev.doona.android.feature.errorCode
import dev.doona.android.feature.localnetwork.LocalNetworkAccess
import dev.doona.android.feature.localnetwork.refused
import dev.doona.android.feature.model.RvLabel
import dev.doona.android.feature.settings.RvLogLevel
import dev.doona.android.honk.HonkSocketError
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeEvent
import dev.doona.android.honk.NativeRevisions
import dev.doona.android.honk.StreamCursor
import dev.doona.android.honk.epochMs
import dev.doona.android.honk.events
import dev.doona.android.honk.nativeJson
import dev.doona.android.honk.read
import dev.doona.android.report.VpnDeath
import dev.doona.android.report.VpnDeaths
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/** What a stream page shows: its [items], newest first, and [failure] when honk refused the stream (null: it did not). */
internal data class DiagStreamState<T>(val items: List<T> = emptyList(), val failure: ErrorCode? = null)

/**
 * A stream page's items, held by the process ([DiagStreams]) so they outlive the page: it follows honk's stream at
 * [path] in [scope] while a viewer holds it ([shown] to [hidden]) and keeps the newest [limit] of what [item] makes of
 * each event, or of the gap (null). Shown again, the stream resumes after the last event handled, so what honk kept
 * meanwhile (a minute) arrives too, without a second 串流就緒; a new [path] starts from honk's head.
 */
internal class DiagStream<T>(
    private val api: NativeApi,
    private val scope: CoroutineScope,
    private val path: () -> String,
    private val limit: Int,
    private val passivePath: (() -> String)? = null,
    private val passiveEnabled: () -> Boolean = { false },
    private val item: suspend (NativeEvent?) -> T?,
) {
    private var cursor = StreamCursor()
    private var cursorPath: String? = null
    private val state = MutableStateFlow(DiagStreamState<T>())
    val uiState: StateFlow<DiagStreamState<T>> = state.asStateFlow()
    private var job: Job? = null
    private var viewers = 0 // Main thread only, as the pages that show and hide it.

    /** A viewer more: a page in sight. A stream honk refused tries again for a new viewer. */
    fun shown() {
        if (viewers++ == 0 || state.value.failure != null) retry()
    }

    fun hidden() {
        if (viewers > 0 && --viewers == 0) retry()
    }

    /** Reconciles the passive background stream with [passiveEnabled] while no UI viewer is attached. */
    fun refreshPassive() {
        if (viewers > 0) return
        val want = passivePath != null && passiveEnabled()
        if (want != (job != null)) retry()
    }

    /** Drops buffered items when Android trims memory and no viewer is attached (main thread). */
    fun trimIfHidden() {
        if (viewers == 0) state.update { if (it.items.isEmpty()) it else it.copy(items = emptyList()) }
    }

    /** [item] below every item, as what happened before this process read the stream; the newest [limit] stay. */
    fun addOldest(item: T) {
        state.update { it.copy(items = it.items.take(limit - 1) + item) }
    }

    /** 重試 after honk refused the stream, or switches between active, passive and stopped modes. */
    fun retry() {
        stop()
        if (viewers > 0 || (passivePath != null && passiveEnabled())) follow(active = viewers > 0)
    }

    private fun stop() {
        job?.cancel()
        job = null
    }

    private fun follow(active: Boolean) {
        val at = if (active) path() else checkNotNull(passivePath)()
        val resume = if (active) {
            if (at != cursorPath) {
                cursor = StreamCursor() // honk binds a cursor to its stream's filter.
                cursorPath = at
            }
            state.update { it.copy(failure = null) }
            cursor
        } else {
            StreamCursor()
        }
        job = scope.launch {
            api.events(at, resume)
                .catch { e -> if (active) state.update { it.copy(failure = e.errorCode()) } }
                .collect { event ->
                    // A resumed stream opens with 串流就緒 at the cursor it resumed after.
                    val resumed = event != null && event.event == STREAM_READY && event.id == resume.id
                    val new = if (resumed) null else item(event)
                    ensureActive()
                    if (active && new != null) state.update { it.copy(items = (listOf(new) + it.items).take(limit)) }
                    resume.handled(event)
                }
        }
    }
}

/** The process-wide log and event streams, with the previous process's VPN drop and the current tunnel's LAN prompt. */
internal class DiagStreams(
    api: NativeApi,
    scope: CoroutineScope,
    val logLevel: StateFlow<RvLogLevel>,
    val tunnel: StateFlow<Status>,
    localNetwork: LocalNetworkAccess,
    deaths: Flow<VpnDeath?> = VpnDeaths.last,
) {
    private val lookup = NativeEventLookup(api)
    private var lanNotice: Job? = null
    val logs = DiagStream(api, scope, { logsPath(logLevel.value.asRvLevel()) }, LOG_LIMIT) { rvLogRecord(it) }
    val events = DiagStream(
        api,
        scope,
        { ACTIVE_EVENTS_PATH },
        EVENT_LIMIT,
        passivePath = { PASSIVE_EVENTS_PATH },
        passiveEnabled = { tunnel.value is Status.Running && !localNetwork.isAllowedFlow.value },
    ) { event ->
        if (event?.event != "x-honk.socket_error") return@DiagStream withContext(Dispatchers.IO) { rvEvent(event, lookup) }
        if (tunnel.value is Status.Running && lanNotice?.isActive != true &&
            runCatching { nativeJson.decodeFromString<HonkSocketError>(event.data) }.getOrNull()?.refused() == true
        ) {
            lanNotice = scope.launch { localNetwork.noticed() }
        }
        null
    }

    init {
        scope.launch { deaths.filterNotNull().collect { events.addOldest(rvDrop(it)) } }
        scope.launch { tunnel.collect { if (it !is Status.Running) lanNotice?.cancel() } }
        scope.launch {
            combine(tunnel, localNetwork.isAllowedFlow) { status, allowed -> status is Status.Running && !allowed }
                .distinctUntilChanged()
                .collect { events.refreshPassive() }
        }
    }

    fun trimHidden() {
        logs.trimIfHidden()
        events.trimIfHidden()
    }
}

/** A session's drop with its process as an event: 「VPN 已中斷連線」 and why, as its notice says. */
internal fun rvDrop(death: VpnDeath) = RvEvent(RvLabel.Res(R.string.vpn_failed_title), RvLabel.Res(death.cause.text), death.atEpochMs)

/** 日誌等級 as the level of a record. */
internal fun RvLogLevel.asRvLevel(): RvLevel = RvLevel.valueOf(name)

/** 日誌檢視's stream: records at [level] and above. */
internal fun logsPath(level: RvLevel) = "/api/v1/logs?level=" + level.name.lowercase()

/** 事件's stream while 事件 is shown: every kind the page renders plus local-network socket errors. */
internal const val ACTIVE_EVENTS_PATH = "/api/v1/events?kinds=flow.updated,flow.gap,operation.updated,generation.changed,x-honk.socket_error"

/** 事件's passive background stream while Android 17 local-network access is ungranted (Demand::NONE). */
internal const val PASSIVE_EVENTS_PATH = "/api/v1/events?kinds=x-honk.socket_error"

private const val STREAM_READY = "stream.ready"

/** The records 日誌檢視 keeps, newest first. */
internal const val LOG_LIMIT = 200

/** A `log` event as a record, or the gap as its marker; null for anything else, such as `stream.ready`. */
internal fun rvLogRecord(event: NativeEvent?, now: Long = System.currentTimeMillis()): RvLogRecord? {
    if (event == null) return RvLogRecord(now, RvLevel.Info, null, "", gap = true)
    if (event.event != "log") return null
    val data = fields(event) ?: return null
    val level = RvLevel.entries.firstOrNull { it.name.equals(data.text("level"), ignoreCase = true) } ?: return null
    return RvLogRecord(data.time() ?: return null, level, data.text("target"), data.text("message") ?: return null, data["fields"] as? JsonObject)
}

/**
 * What honk's events name by id only, read from honk as each event arrives; null where honk has no answer, such as an
 * operation or a flow it no longer keeps. Blocking.
 */
internal interface EventLookup {
    /** The operation's `kind`, such as `provider_refresh`. */
    fun operationKind(id: String): String?

    /** The configuration revision now active, which a new generation runs. */
    fun activeRevision(): Long?

    /** The flow's target and port. */
    fun flowTarget(id: String): String?
}

/** [EventLookup] through honk's native API. */
internal class NativeEventLookup(private val api: NativeApi) : EventLookup {
    override fun operationKind(id: String) = runCatching { api.read("GET", "/api/v1/operations/$id", OperationKindDto.serializer()).kind }.getOrNull()

    override fun activeRevision() = runCatching { NativeRevisions(api).revisions().active }.getOrNull()

    override fun flowTarget(id: String) = runCatching { api.flowTarget(id) }.getOrNull()
}

/** Looks nothing up: every event keeps its fallback summary. */
internal object NoEventLookup : EventLookup {
    override fun operationKind(id: String): String? = null

    override fun activeRevision(): Long? = null

    override fun flowTarget(id: String): String? = null
}

@Serializable
private class OperationKindDto(val kind: String)

/**
 * An event as 事件 shows it, or the gap as its marker; null for 運作狀態更新 and for what doona does not know. Its
 * summary names what changed, as [lookup] reads it, never honk's ids: the operation's kind, the revision a new
 * generation runs, the flow's target; 「—」 when [lookup] has no answer.
 */
internal fun rvEvent(event: NativeEvent?, lookup: EventLookup = NoEventLookup, now: Long = System.currentTimeMillis()): RvEvent? {
    if (event == null) return RvEvent(RvLabel.Res(R.string.rv_diag_events), RvLabel.Res(R.string.rv_diag_events_lost_from_the_disconnection), now)
    val data = fields(event) ?: return null
    val at = data.time() ?: return null
    if (event.event == "flow.gap") return rvFlowGap(data, at)
    val (kind, summary) = when (event.event) {
        STREAM_READY -> RvLabel.Res(R.string.rv_diag_event_stream_ready) to RvLabel.Res(R.string.rv_diag_event_engine_connected)

        "flow.updated" -> RvLabel.Res(R.string.rv_diag_event_flow_updated) to known(data.text("resource_id")?.let(lookup::flowTarget)?.let(RvLabel::Text))

        "operation.updated" -> rvOperation(data, lookup)

        "generation.changed" -> RvLabel.Res(R.string.rv_diag_configuration_active) to
            known(lookup.activeRevision()?.let { RvLabel.Format(R.string.rv_diag_event_revision, listOf(it.toString())) })

        else -> return null
    }
    return RvEvent(kind, summary, at)
}

/** `flow.gap` as why honk dropped records and how many it has dropped so far; a reason doona does not know stays honk's. */
private fun rvFlowGap(data: JsonObject, at: Long): RvEvent {
    val reason = data.text("reason") ?: RV_NO_VALUE
    val dropped = data.text("dropped_records") ?: RV_NO_VALUE
    val summary = when (reason) {
        "evicted" -> RvLabel.Format(R.string.rv_diag_event_flow_gap_evicted, listOf(dropped))
        "buffer_overflow" -> RvLabel.Format(R.string.rv_diag_event_flow_gap_overflow, listOf(dropped))
        "recording_changed" -> RvLabel.Format(R.string.rv_diag_event_flow_gap_recording, listOf(dropped))
        else -> RvLabel.Format(R.string.rv_diag_event_flow_gap_summary, listOf(reason, dropped))
    }
    return RvEvent(RvLabel.Res(R.string.rv_diag_event_flow_gap), summary, at, collapse = reason)
}

/** Neighbouring losses for the same reason as one row: the newest, whose count is honk's total, and how many it stands for. */
internal fun rvCollapsed(events: List<RvEvent>): List<RvEvent> = events.fold(emptyList<RvEvent>()) { shown, e ->
    val last = shown.lastOrNull()
    if (last != null && e.collapse != null && last.collapse == e.collapse) {
        shown.dropLast(1) + RvEvent(last.kind, last.summary, last.atEpochMs, last.collapse, last.repeats + e.repeats)
    } else {
        shown + e
    }
}

/** `operation.updated` as its status (the row's kind) and the operation's kind (its summary). */
private fun rvOperation(data: JsonObject, lookup: EventLookup): Pair<RvLabel, RvLabel> {
    val status = when (data.text("status")) {
        "queued" -> R.string.rv_diag_event_operation_queued
        "running" -> R.string.rv_diag_event_operation_running
        "succeeded" -> R.string.rv_diag_event_operation_succeeded
        "failed" -> R.string.rv_diag_event_operation_failed
        else -> R.string.rv_diag_event_operation_updated
    }
    val kind = when (data.text("resource_id")?.let(lookup::operationKind)) {
        "reload" -> R.string.rv_diag_operation_reload
        "probe" -> R.string.rv_diag_operation_probe
        "provider_refresh" -> R.string.rv_diag_operation_provider_refresh
        "group_update" -> R.string.rv_diag_operation_group_update
        "geodata_update" -> R.string.rv_diag_operation_geodata_update
        else -> R.string.rv_diag_operation
    }
    return RvLabel.Res(status) to RvLabel.Res(kind)
}

private fun known(label: RvLabel?): RvLabel = label ?: RvLabel.Text(RV_NO_VALUE)

private fun fields(event: NativeEvent): JsonObject? = runCatching { nativeJson.parseToJsonElement(event.data).jsonObject }.getOrNull()

private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull

/** When honk observed it: `observed_at` for events, `ts` for log records. */
private fun JsonObject.time(): Long? = (text("observed_at") ?: text("ts"))?.let { runCatching { epochMs(it) }.getOrNull() }
