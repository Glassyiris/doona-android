package dev.doona.android.feature.diagnostics

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RvPlace
import dev.doona.android.feature.model.RvLabel
import kotlinx.serialization.json.JsonObject

/** One fact of a card: its label and its value. */
@Immutable
internal class RvFact(val label: RvLabel, val value: RvLabel)

/** A connection state as `GET /flows` reports it (`observed` to `unknown`), in doona web's words. */
internal enum class RvFlowState(@StringRes val label: Int, val trouble: Boolean = false) {
    Observed(R.string.rv_diag_observed),
    Routing(R.string.rv_diag_routing),
    Dialing(R.string.rv_diag_dialing),
    Active(R.string.rv_diag_active),
    Closed(R.string.rv_diag_closed),
    Blocked(R.string.rv_diag_blocked),
    Failed(R.string.rv_score_trial_failed, trouble = true),
    Unknown(R.string.rv_diag_unknown),
}

/** Where a flow went: a group and the node it picked, or honk's `direct` or `block`. */
@Immutable
internal class RvFlowOut(val group: RvLabel, val node: String? = null)

/** A recorded stage of a flow's trace (`FlowStep`): its stage, when it was observed, its elapsed time and its fields. */
@Immutable
internal class RvFlowStep(val stage: RvLabel, val atEpochMs: Long?, val elapsedUs: Long?, val facts: List<RvFact>)

/**
 * One record of `GET /flows` with the parts of `GET /flows/{id}` the samples show: the routing input (domain or
 * destination, the client, the app's uid as the package it maps to), the rule that decided in the generation that
 * routed it ([recomputed] when honk had to evaluate it again), the outbound and its chain, the state, the start, and the
 * trace's status, revision, missing reasons and steps.
 */
@Immutable
internal class RvFlow(
    val id: String,
    val target: String?,
    val port: Int?,
    val app: String,
    val packageName: String,
    val udp: Boolean,
    val rule: String?,
    val out: RvFlowOut?,
    val state: RvFlowState,
    val startedAtEpochMs: Long?,
    val recomputed: Boolean = false,
    val complete: Boolean = true,
    val revision: Int = 1,
    val missing: List<RvLabel> = emptyList(),
    val connectionId: String? = null,
    val steps: List<RvFlowStep> = emptyList(),
)

/** A tile of the flow map (`flow.map`): a rule (or a device), an outbound, or a node, with the flows through it. */
@Immutable
internal class RvMapTile(
    val title: RvLabel,
    val line: RvLabel?,
    val flows: Int,
    val place: RvPlace? = null,
    val code: Boolean = false,
    @DrawableRes val glyph: Int? = null,
)

/** The flow map by rule: the rules on the left, the outbounds they send to, the nodes the groups picked. */
@Immutable
internal class RvFlowMap(val rules: List<RvMapTile>, val devices: List<RvMapTile>, val outbounds: List<RvMapTile>, val nodes: List<RvMapTile>)

/** The six populations `GET /flows` reports coverage for, with honk's answer on a phone: userspace partial, kernel none. */
@Immutable
internal class RvCoverage(val scope: RvLabel, val value: RvLabel)

/** One answer record: its owner when it is not the name asked, its type, TTL and data. */
@Immutable
internal class RvDnsAnswer(val owner: String?, val type: String, val ttl: Long, val data: String)

/** One result of `POST /dns/query`: a type's status, the cache, the upstream, the route and the answers. */
@Immutable
internal class RvDnsResult(
    val domain: String,
    val type: String,
    val status: String,
    val cached: Boolean,
    val upstream: String?,
    val routeSource: RvLabel,
    val routeRule: String?,
    val elapsedMs: Int,
    val answers: List<RvDnsAnswer>,
)

/** One entry of `GET /dns/cache`: an exact incarnation of a name and type, its status, expiry and stale end. */
@Immutable
internal class RvDnsCacheEntry(val domain: String, val type: String, val status: String, val expiresAtEpochMs: Long, val staleUntilEpochMs: Long?)

/** One record of `GET /dns/log`: a completed client query, with what answered it and how. */
@Immutable
internal class RvDnsLogRecord(
    val name: String,
    val type: String,
    val src: String?,
    val status: String,
    val cached: Boolean,
    val upstream: String?,
    val routeSource: RvLabel,
    val routeRule: String?,
    val elapsedMs: Int,
    val atEpochMs: Long,
    val answers: List<RvDnsAnswer>,
)

/** A log level as `GET /logs` names it, its words, and the glyph its rows lead with. */
internal enum class RvLevel(@StringRes val label: Int, @DrawableRes val glyph: Int) {
    Error(R.string.rv_log_error, R.drawable.rv_sym_error),
    Warn(R.string.rv_log_warn, R.drawable.rv_nodes_ic_warning),
    Info(R.string.rv_log_info, R.drawable.rv_sym_info),
    Debug(R.string.rv_log_debug, R.drawable.rv_settings_ic_description),
    Trace(R.string.rv_diag_trace, R.drawable.rv_settings_ic_description),
}

/** One record of the native log stream: its time, level, target, message and typed fields; or the gap marker. */
@Immutable
internal class RvLogRecord(val atEpochMs: Long, val level: RvLevel, val target: String?, val message: String, val fields: JsonObject? = null, val gap: Boolean = false)

/** One native event (`GET /events`): its kind, its summary and when honk observed it. */
@Immutable
internal class RvEvent(val kind: RvLabel, val summary: RvLabel, val atEpochMs: Long)
