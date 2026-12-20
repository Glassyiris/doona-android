package dev.doona.android.feature.diagnostics

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.res.stringResource
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RV_NO_VALUE
import dev.doona.android.designsystem.rv.RvCard
import dev.doona.android.designsystem.rv.RvCardHeader
import dev.doona.android.designsystem.rv.RvGutter
import dev.doona.android.designsystem.rv.RvSize
import dev.doona.android.designsystem.rv.RvStatRow
import dev.doona.android.designsystem.rv.SEPARATOR
import dev.doona.android.designsystem.rv.rememberRvFormat
import dev.doona.android.feature.model.RvLabel
import dev.doona.android.feature.model.text
import dev.doona.android.feature.nodes.rememberRowsComposed
import kotlinx.coroutines.flow.first
import java.util.Locale

/**
 * 總覽 (doona web's 系統狀態, `GET /runtime`, `/version`, `/runtime/memory`, `/datapath`, `/capabilities`): one card per web card, each
 * with its in-card header. 狀態 is the web's status row (the engine's state, the configuration's revision, uptime, CPU
 * and the last reload); 引擎 the version, API, build, instance and times, its observability profile as the header's tag;
 * 流量計數 the open connections and bytes since the counters began; 記憶體 the process and its cgroup; 資料路徑 honk's
 * datapath on a phone, userspace; 後端能力 every feature honk offers. 匯出狀態 JSON and 重載 end the page. The web's
 * 未開啟的功能 card shows only when honk reports one; on a phone doona turns every feature on. The web's 暫停 and 恢復
 * are the VPN switch on a phone.
 */
@Composable
internal fun RvOverviewScreen(o: RvOverview, onBack: () -> Unit, onPage: (RvDiagPageKind) -> Unit, onHistory: () -> Unit) {
    val cards = statusFacts(o, onHistory) + countFacts(o) + systemFacts(o)
    // What fills the window first, the rest, out of sight, a row a frame after; a card's header counts as a row.
    val composed = rememberPageRows(RvDiagPageKind.entries.size + cards.sumOf { it.lines } + END_ROWS)
    RvDiagPage(stringResource(R.string.rv_diag_title), onBack) {
        RvGutter {
            RvCard {
                RvDiagPageKind.entries.forEach { RvDiagNavRow(it.icon, stringResource(it.title), onClick = { onPage(it) }) }
            }
            var room = composed() - RvDiagPageKind.entries.size
            cards.forEach { card ->
                if (room > 0) FactCard(card, minOf(room, card.lines) - 1)
                room -= card.lines
            }
            // doona has no status export or reload on this page yet: both rows stay disabled.
            if (room > 0) {
                RvCard {
                    RvDiagNavRow(R.drawable.rv_sym_download, stringResource(R.string.rv_diag_export_status_json), onClick = null)
                    RvDiagNavRow(R.drawable.rv_sym_sync_alt, stringResource(R.string.rv_diag_reload), onClick = null)
                }
            }
        }
    }
}

/**
 * How many of the page's [total] rows are composed. Once all are in, that is saved: the page made anew (a rotation) has
 * them from its first frame, so it comes back to the scroll it was left at.
 */
@Composable
private fun rememberPageRows(total: Int): () -> Int {
    val composed = rememberRowsComposed(total, RvSize.rowOneLine)
    var saved by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(total) {
        snapshotFlow(composed).first { it >= total }
        saved = total
    }
    return { maxOf(saved, composed()) }
}

/** The rows of the page's last card. */
private const val END_ROWS = 2

/** One of 總覽's cards: its header's [title] and [tag], and its [facts]. */
private class FactSheet(val title: String, val tag: String? = null, val facts: List<Fact>) {
    /** Its rows, the header one of them. */
    val lines = facts.size + 1
}

/** A stat row of a [FactSheet]; [keepWords] and [onClick] are [RvStatRow]'s. */
private class Fact(val label: String, val value: String?, val keepWords: Boolean = true, val onClick: (() -> Unit)? = null)

/** [sheet]'s card with the first [rows] of its facts. */
@Composable
private fun FactCard(sheet: FactSheet, rows: Int) {
    RvCard {
        RvCardHeader(sheet.title, tag = sheet.tag)
        sheet.facts.take(rows).forEach { RvStatRow(it.label, it.value ?: RV_NO_VALUE, valueKeepWords = it.keepWords, onClick = it.onClick) }
    }
}

/** 總覽's 狀態 and 引擎 cards. */
@Composable
private fun statusFacts(o: RvOverview, onHistory: () -> Unit): List<FactSheet> {
    val format = rememberRvFormat()
    val reloadState = o.reloadOk?.let { stringResource(if (it) R.string.rv_diag_succeeded else R.string.rv_score_trial_failed) }
    val status = listOf(
        Fact(stringResource(R.string.rv_diag_engine), o.state?.text()),
        Fact(stringResource(R.string.rv_diag_configuration), o.configRevision?.let { stringResource(R.string.rv_config_revision, it) }, onClick = onHistory),
        Fact(stringResource(R.string.rv_diag_uptime), o.uptimeS?.let { stringResource(R.string.rv_duration, (it / HOUR_S).toInt(), (it % HOUR_S / MINUTE_S).toInt()) }),
        Fact(stringResource(R.string.rv_diag_cpu), o.cpuPercent?.let { String.format(Locale.ROOT, "%.1f%%", it) }),
        Fact(stringResource(R.string.rv_diag_last_reload), joined(o.reloadAtMs?.let(format::clock), reloadState)),
    )
    val engine = listOf(
        Fact(stringResource(R.string.rv_settings_version), o.engine),
        Fact(stringResource(R.string.rv_diag_api), o.api?.let { stringResource(R.string.rv_diag_api_value, it.name, it.major, it.status) }),
        Fact(stringResource(R.string.rv_diag_build), o.build),
        Fact(stringResource(R.string.rv_diag_target), o.target),
        Fact(stringResource(R.string.rv_diag_instance), o.instance, keepWords = false),
        Fact(stringResource(R.string.rv_diag_started_2), o.startedAtMs?.let(format::clock)),
        Fact(stringResource(R.string.rv_diag_configuration_active), o.activatedAtMs?.let(format::clock)),
    )
    return listOf(FactSheet(stringResource(R.string.rv_diag_status), facts = status), FactSheet(stringResource(R.string.rv_diag_engine), o.profile?.text(), engine))
}

/** 總覽's 流量計數 and 記憶體 cards. */
@Composable
private fun countFacts(o: RvOverview): List<FactSheet> {
    val format = rememberRvFormat()
    fun bytes(n: Long?) = n?.let { format.bytes(it).toString() }
    fun count(n: Long?) = n?.let(::rvCount)
    val traffic = listOf(
        Fact(stringResource(R.string.rv_diag_tcp_connections), count(o.tcp)),
        Fact(stringResource(R.string.rv_diag_udp_connections), count(o.udp)),
        Fact(stringResource(R.string.rv_diag_total_connections), count(o.total)),
        Fact(stringResource(R.string.ui_upload), bytes(o.up)),
        Fact(stringResource(R.string.ui_download), bytes(o.down)),
        Fact(stringResource(R.string.rv_diag_rate_window), o.rateWindow?.let { stringResource(R.string.rv_diag_seconds, it) }),
        Fact(stringResource(R.string.rv_diag_counting_since), joined(o.counterSinceMs?.let(format::clock), o.scope?.text())),
    )
    val memory = listOf(
        Fact(stringResource(R.string.rv_diag_resident_memory), bytes(o.rss)),
        Fact(stringResource(R.string.rv_diag_cgroup_used), bytes(o.cgroupUsed)),
        Fact(stringResource(R.string.rv_diag_cgroup_limit), bytes(o.cgroupLimit) ?: if (o.cgroupLimitRead) stringResource(R.string.rv_diag_no_limit) else null),
        Fact(stringResource(R.string.rv_diag_cgroup_scope), o.cgroupScope?.text()),
        Fact(stringResource(R.string.rv_diag_over_high_mark), count(o.high)),
        Fact(stringResource(R.string.rv_diag_oom_events), count(o.oom)),
        Fact(stringResource(R.string.rv_diag_oom_kills), count(o.oomKill)),
    )
    return listOf(FactSheet(stringResource(R.string.rv_diag_traffic_counters), facts = traffic), FactSheet(stringResource(R.string.rv_diag_memory), facts = memory))
}

/** 總覽's 資料路徑 and 後端能力 cards. */
@Composable
private fun systemFacts(o: RvOverview): List<FactSheet> {
    val datapath = buildList {
        add(Fact(stringResource(R.string.rv_diag_kind), o.datapathKind?.text()))
        add(Fact(stringResource(R.string.rv_diag_state), o.datapathState?.text()))
        add(Fact(stringResource(R.string.rv_diag_visibility), o.visibility?.text()))
        o.preAcceptCapacityDrops?.let { add(Fact(stringResource(R.string.rv_diag_tcp_capacity_drops), rvCount(it))) }
        o.postAcceptBudgetAborts?.let { add(Fact(stringResource(R.string.rv_diag_tcp_budget_aborts), rvCount(it))) }
        o.tunWritePressureDrops?.let { add(Fact(stringResource(R.string.rv_diag_tun_pressure_drops), rvCount(it))) }
    }
    val features = o.features.map { (label, available) ->
        Fact(label.text(), available?.let { stringResource(if (it) R.string.rv_diag_available else R.string.rv_diag_unavailable) })
    }
    return listOf(FactSheet(stringResource(R.string.rv_diag_datapath), facts = datapath), FactSheet(stringResource(R.string.rv_diag_backend_features), facts = features))
}

/** The parts honk gave on one line, null without any. */
private fun joined(vararg parts: String?): String? = parts.filterNotNull().joinToString(SEPARATOR).ifEmpty { null }

/** honk's `api` of `GET /version`: its name, major version and status, as honk names them. */
internal class RvApiVersion(val name: String, val major: Int, val status: String)

/**
 * 總覽's facts from `GET /runtime`, `/version`, `/runtime/memory`, `/datapath` and `/capabilities`; each is null when honk has none,
 * and the page shows 「—」. [cgroupLimitRead] says honk read the cgroup's limit, so a null [cgroupLimit] is 未設上限.
 * [features] are 後端能力's rows: a label and whether honk offers it (null when it says nothing).
 */
@Immutable
internal class RvOverview(
    val state: RvLabel? = null,
    val engine: String? = null,
    val configRevision: Long? = null,
    val uptimeS: Long? = null,
    val cpuPercent: Double? = null,
    val reloadAtMs: Long? = null,
    val reloadOk: Boolean? = null,
    val profile: RvLabel? = null,
    val api: RvApiVersion? = null,
    val build: String? = null,
    val target: String? = null,
    val instance: String? = null,
    val startedAtMs: Long? = null,
    val activatedAtMs: Long? = null,
    val tcp: Long? = null,
    val udp: Long? = null,
    val total: Long? = null,
    val up: Long? = null,
    val down: Long? = null,
    val rateWindow: String? = null,
    val counterSinceMs: Long? = null,
    val scope: RvLabel? = null,
    val rss: Long? = null,
    val cgroupUsed: Long? = null,
    val cgroupLimit: Long? = null,
    val cgroupLimitRead: Boolean = false,
    val cgroupScope: RvLabel? = null,
    val high: Long? = null,
    val oom: Long? = null,
    val oomKill: Long? = null,
    val datapathKind: RvLabel? = null,
    val datapathState: RvLabel? = null,
    val visibility: RvLabel? = null,
    val preAcceptCapacityDrops: Long? = null,
    val postAcceptBudgetAborts: Long? = null,
    val tunWritePressureDrops: Long? = null,
    val features: List<Pair<RvLabel, Boolean?>> = emptyList(),
)

/** The pages 總覽 opens, in its order. */
internal enum class RvDiagPageKind(@StringRes val title: Int, @DrawableRes val icon: Int) {
    Flows(R.string.rv_diag_flows, R.drawable.rv_sym_call_split),
    DnsQuery(R.string.rv_diag_dns_query, R.drawable.rv_sym_dns),
    DnsCache(R.string.rv_diag_dns_cache, R.drawable.rv_sym_memory),
    DnsLog(R.string.rv_diag_dns_log, R.drawable.rv_sym_rule),
    DnsStats(R.string.rv_diag_dns_statistics, R.drawable.rv_sym_schedule),
    Logs(R.string.rv_diag_logs, R.drawable.rv_settings_ic_description),
    Events(R.string.rv_diag_events, R.drawable.rv_sym_info),
}

private const val HOUR_S = 3_600L
private const val MINUTE_S = 60L
