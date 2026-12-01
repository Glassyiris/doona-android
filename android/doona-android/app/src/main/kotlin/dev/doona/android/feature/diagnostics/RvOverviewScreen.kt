package dev.doona.android.feature.diagnostics

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.res.stringResource
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RV_NO_VALUE
import dev.doona.android.designsystem.rv.RvCard
import dev.doona.android.designsystem.rv.RvCardHeader
import dev.doona.android.designsystem.rv.RvGutter
import dev.doona.android.designsystem.rv.RvStatRow
import dev.doona.android.designsystem.rv.SEPARATOR
import dev.doona.android.designsystem.rv.rememberRvFormat
import dev.doona.android.feature.model.RvLabel
import dev.doona.android.feature.model.text
import java.util.Locale

/**
 * 總覽 (doona web's 系統狀態, `GET /runtime`, `/version`, `/runtime/memory`, `/capabilities`): one card per web card, each
 * with its in-card header. 狀態 is the web's status row (the engine's state, the configuration's revision, uptime, CPU
 * and the last reload); 引擎 the version, API, build, instance and times, its observability profile as the header's tag;
 * 流量計數 the open connections and bytes since the counters began; 記憶體 the process and its cgroup; 資料路徑 honk's
 * datapath on a phone, userspace; 後端能力 every feature honk offers. 匯出狀態 JSON and 重載 end the page. The web's
 * 未開啟的功能 card shows only when honk reports one; on a phone doona turns every feature on. The web's 暫停 and 恢復
 * are the VPN switch on a phone.
 */
@Composable
internal fun RvOverviewScreen(o: RvOverview, onBack: () -> Unit, onPage: (RvDiagPageKind) -> Unit) {
    val format = rememberRvFormat()
    fun bytes(n: Long?) = n?.let { format.bytes(it).toString() } ?: RV_NO_VALUE
    fun count(n: Long?) = n?.let(::rvCount) ?: RV_NO_VALUE
    val caption = listOfNotNull(o.state?.text(), o.engine).joinToString(SEPARATOR).ifEmpty { null }
    RvDiagPage(stringResource(R.string.rv_diag_overview), onBack, caption = caption) {
        RvGutter {
            RvCard {
                RvDiagPageKind.entries.forEach { RvDiagNavRow(it.icon, stringResource(it.title), onClick = { onPage(it) }) }
            }
            StatusCards(o)
            RvCard {
                RvCardHeader(stringResource(R.string.rv_diag_traffic_counters))
                RvStatRow(stringResource(R.string.rv_diag_tcp_connections), count(o.tcp))
                RvStatRow(stringResource(R.string.rv_diag_udp_connections), count(o.udp))
                RvStatRow(stringResource(R.string.rv_diag_total_connections), count(o.total))
                RvStatRow(stringResource(R.string.ui_upload), bytes(o.up))
                RvStatRow(stringResource(R.string.ui_download), bytes(o.down))
                RvStatRow(stringResource(R.string.rv_diag_rate_window), o.rateWindow?.let { stringResource(R.string.rv_diag_seconds, it) } ?: RV_NO_VALUE)
                RvStatRow(stringResource(R.string.rv_diag_counting_since), listOfNotNull(o.counterSinceMs?.let(format::clock), o.scope?.text()).joinToString(SEPARATOR).ifEmpty { RV_NO_VALUE })
            }
            RvCard {
                RvCardHeader(stringResource(R.string.rv_diag_memory))
                RvStatRow(stringResource(R.string.rv_diag_resident_memory), bytes(o.rss))
                RvStatRow(stringResource(R.string.rv_diag_cgroup_used), bytes(o.cgroupUsed))
                RvStatRow(stringResource(R.string.rv_diag_cgroup_limit), o.cgroupLimit?.let(::bytes) ?: if (o.cgroupLimitRead) stringResource(R.string.rv_diag_no_limit) else RV_NO_VALUE)
                RvStatRow(stringResource(R.string.rv_diag_cgroup_scope), o.cgroupScope?.text() ?: RV_NO_VALUE)
                RvStatRow(stringResource(R.string.rv_diag_over_high_mark), count(o.high))
                RvStatRow(stringResource(R.string.rv_diag_oom_events), count(o.oom))
                RvStatRow(stringResource(R.string.rv_diag_oom_kills), count(o.oomKill))
            }
            RvCard {
                RvCardHeader(stringResource(R.string.rv_diag_datapath))
                RvStatRow(stringResource(R.string.rv_diag_kind), o.datapathKind?.text() ?: RV_NO_VALUE)
                RvStatRow(stringResource(R.string.rv_diag_state), o.datapathState?.text() ?: RV_NO_VALUE)
                RvStatRow(stringResource(R.string.rv_diag_visibility), o.visibility?.text() ?: RV_NO_VALUE)
            }
            RvCard {
                RvCardHeader(stringResource(R.string.rv_diag_backend_features))
                o.features.forEach { (label, available) ->
                    val value = available?.let { stringResource(if (it) R.string.rv_diag_available else R.string.rv_diag_unavailable) } ?: RV_NO_VALUE
                    RvStatRow(label.text(), value)
                }
            }
            // doona has no status export or reload on this page yet: both rows stay disabled.
            RvCard {
                RvDiagNavRow(R.drawable.rv_sym_download, stringResource(R.string.rv_diag_export_status_json), onClick = null)
                RvDiagNavRow(R.drawable.rv_sym_sync_alt, stringResource(R.string.rv_diag_reload), onClick = null)
            }
        }
    }
}

/** 總覽's 狀態 and 引擎 cards. */
@Composable
private fun StatusCards(o: RvOverview) {
    val format = rememberRvFormat()
    fun clock(ms: Long?) = ms?.let(format::clock) ?: RV_NO_VALUE
    val reloadState = o.reloadOk?.let { stringResource(if (it) R.string.rv_diag_succeeded else R.string.rv_score_trial_failed) }
    RvCard {
        RvCardHeader(stringResource(R.string.rv_diag_status))
        RvStatRow(stringResource(R.string.rv_diag_configuration), o.config ?: RV_NO_VALUE)
        RvStatRow(stringResource(R.string.rv_diag_uptime), o.uptimeS?.let { stringResource(R.string.rv_duration, (it / HOUR_S).toInt(), (it % HOUR_S / MINUTE_S).toInt()) } ?: RV_NO_VALUE)
        RvStatRow(stringResource(R.string.rv_diag_cpu), o.cpuPercent?.let { String.format(Locale.ROOT, "%.1f%%", it) } ?: RV_NO_VALUE)
        RvStatRow(stringResource(R.string.rv_diag_last_reload), listOfNotNull(o.reloadAtMs?.let(format::clock), reloadState).joinToString(SEPARATOR).ifEmpty { RV_NO_VALUE })
    }
    RvCard {
        RvCardHeader(stringResource(R.string.rv_diag_engine), tag = o.profile?.text())
        RvStatRow(stringResource(R.string.rv_diag_engine), o.engine ?: RV_NO_VALUE)
        RvStatRow(stringResource(R.string.rv_diag_api), o.api?.let { stringResource(R.string.rv_diag_api_value, it.name, it.major, it.status) } ?: RV_NO_VALUE)
        RvStatRow(stringResource(R.string.rv_diag_build), o.build ?: RV_NO_VALUE)
        RvStatRow(stringResource(R.string.rv_diag_target), o.target ?: RV_NO_VALUE)
        RvStatRow(stringResource(R.string.rv_diag_instance), o.instance ?: RV_NO_VALUE, valueKeepWords = false)
        RvStatRow(stringResource(R.string.rv_diag_started_2), clock(o.startedAtMs))
        RvStatRow(stringResource(R.string.rv_diag_configuration_active), clock(o.activatedAtMs))
    }
}

/** honk's `api` of `GET /version`: its name, major version and status, as honk names them. */
internal class RvApiVersion(val name: String, val major: Int, val status: String)

/**
 * 總覽's facts from `GET /runtime`, `/version`, `/runtime/memory` and `/capabilities`; each is null when honk has none,
 * and the page shows 「—」. [cgroupLimitRead] says honk read the cgroup's limit, so a null [cgroupLimit] is 未設上限.
 * [features] are 後端能力's rows: a label and whether honk offers it (null when it says nothing).
 */
@Immutable
internal class RvOverview(
    val state: RvLabel? = null,
    val engine: String? = null,
    val config: String? = null,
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
