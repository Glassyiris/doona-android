package dev.doona.android.prototype.rv.diag

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import dev.doona.android.feature.diagnostics.RvDiagPageKind
import dev.doona.android.feature.diagnostics.RvDnsCacheScreen
import dev.doona.android.feature.diagnostics.RvDnsCacheUsage
import dev.doona.android.feature.diagnostics.RvDnsLogScreen
import dev.doona.android.feature.diagnostics.RvDnsQueryScreen
import dev.doona.android.feature.diagnostics.RvDnsRecordScreen
import dev.doona.android.feature.diagnostics.RvDnsResult
import dev.doona.android.feature.diagnostics.RvDnsStatsScreen
import dev.doona.android.feature.diagnostics.RvEventsScreen
import dev.doona.android.feature.diagnostics.RvFlow
import dev.doona.android.feature.diagnostics.RvFlowDetailScreen
import dev.doona.android.feature.diagnostics.RvFlowMapScreen
import dev.doona.android.feature.diagnostics.RvFlowsScreen
import dev.doona.android.feature.diagnostics.RvLogsScreen
import dev.doona.android.feature.model.RvLabel
import dev.doona.android.prototype.rv.CONNECTION
import dev.doona.android.prototype.rv.DNS
import dev.doona.android.prototype.rv.policy.RvPolicyData
import dev.doona.android.prototype.rv.policy.RvPolicyEditRoutes
import dev.doona.android.prototype.rv.policy.RvPolicyPreviewRoutes
import dev.doona.android.prototype.rv.samples.sampleText

/**
 * 診斷's pages in the sample, as the app's diagnostics entries push them from 總覽: a page by its kind
 * (`diag-page:<kind>`), a flow (`diag-flow:<i>`) and the flows' map, and a DNS record (`diag-dns-record:<i>`).
 */
internal object RvDiagPreviewRoutes {
    const val PAGE = "diag-page"
    const val FLOW = "diag-flow"
    const val FLOW_MAP = "diag-flow-map"
    const val DNS_RECORD = "diag-dns-record"
    val all = setOf(PAGE, FLOW, FLOW_MAP, DNS_RECORD)
}

/**
 * The page at [route] on [RvDiagData], leading where the app's lead: a flow to its connection and a new rule for its
 * destination, DNS to the cache, a record and DNS; [push] opens a page over it and [pop] goes back. The app's 日誌 and
 * 事件 have nothing from honk yet (honk-gap:native-stream), so the sample's show nothing either.
 */
@Composable
internal fun RvDiagPreview(route: String, push: (String) -> Unit, pop: () -> Unit) {
    val r = RvDiagPreviewRoutes
    val arg = route.substringAfter(':', "")
    val nav = DiagNav(push)
    when (route.substringBefore(':')) {
        r.FLOW -> {
            val flow = RvDiagData.flows[arg.toInt()]
            RvFlowDetailScreen(flow, pop, onConnection = { nav.connection(flow) }, onAddRule = { nav.rule(flowTarget(flow)) })
        }

        r.FLOW_MAP -> {
            var byDevice by rememberSaveable { mutableStateOf(false) }
            RvFlowMapScreen(RvDiagData.map, RvDiagData.flows.size, byDevice, { byDevice = it }, pop)
        }

        r.DNS_RECORD -> {
            val record = RvDiagData.dnsLog[arg.toInt()]
            RvDnsRecordScreen(record, pop, onAddRule = { nav.rule(record.name.trimEnd('.')) })
        }

        else -> DiagPage(RvDiagPageKind.valueOf(arg), nav, pop)
    }
}

/** Where the diagnostic pages lead in the sample. */
private class DiagNav(private val push: (String) -> Unit) {
    fun page(kind: RvDiagPageKind) = push("${RvDiagPreviewRoutes.PAGE}:${kind.name}")

    /** 新增規則 for [target], or an empty one when there is none. */
    fun rule(target: String?) = push(target?.let { "${RvPolicyEditRoutes.RULE_TO}:$it" } ?: RvPolicyPreviewRoutes.RULE)

    /** 檢視連線: the sample's open connection from the flow's app, or its newest one. */
    fun connection(flow: RvFlow) = push("$CONNECTION:${RvPolicyData.connections.indexOfFirst { it.packageName == flow.packageName }.coerceAtLeast(0)}")

    fun dnsConfig() = push(DNS)

    fun flow(i: Int) = push("${RvDiagPreviewRoutes.FLOW}:$i")

    fun flowMap() = push(RvDiagPreviewRoutes.FLOW_MAP)

    fun record(i: Int) = push("${RvDiagPreviewRoutes.DNS_RECORD}:$i")
}

/** One of the pages 總覽 opens. */
@Composable
private fun DiagPage(kind: RvDiagPageKind, nav: DiagNav, pop: () -> Unit) {
    when (kind) {
        RvDiagPageKind.Flows -> {
            val flows = RvDiagData.flows
            RvFlowsScreen(flows, RvDiagData.map, RvDiagData.coverage, RvLabel.Text(sampleText("自動", "Auto")), pop, onMap = nav::flowMap, onFlow = { nav.flow(flows.indexOf(it)) })
        }

        RvDiagPageKind.DnsQuery -> DnsQueryPage(nav, pop)

        RvDiagPageKind.DnsCache -> {
            var cleared by rememberSaveable { mutableStateOf(false) }
            RvDnsCacheScreen(if (cleared) emptyList() else RvDiagData.cache, if (cleared) 0 else RvDiagData.CACHE_ENTRIES.toLong(), null, clearing = false, onClear = { cleared = true }, pop)
        }

        RvDiagPageKind.DnsLog -> RvDnsLogScreen(listOf(RvDiagData.dnsLog), RvDiagData.LOG_RETAINED, null, onOlder = null, onRecord = nav::record, pop)

        RvDiagPageKind.DnsStats -> {
            var byDomain by rememberSaveable { mutableStateOf(true) }
            val usage = RvDnsCacheUsage(RvDiagData.CACHE_ENTRIES.toLong(), RvDiagData.CACHE_CAPACITY.toLong(), positive = true, negative = true, persistent = false)
            val log = RvDiagData.dnsLog
            RvDnsStatsScreen(log, log.size, usage, byDomain, { byDomain = it }, pop, nav::dnsConfig, onViewCache = { nav.page(RvDiagPageKind.DnsCache) })
        }

        RvDiagPageKind.Logs -> RvLogsScreen(null, pop)

        RvDiagPageKind.Events -> RvEventsScreen(null, pop)
    }
}

/** DNS 查詢: 查詢 answers with the sample's results; 新增規則 starts a rule for the first answer's name. */
@Composable
private fun DnsQueryPage(nav: DiagNav, pop: () -> Unit) {
    var domain by rememberSaveable { mutableStateOf("www.youtube.com") }
    var bypass by rememberSaveable { mutableStateOf(false) }
    var results by remember { mutableStateOf(emptyList<RvDnsResult>()) }
    val answers = RvDiagData.query
    RvDnsQueryScreen(
        domain,
        { domain = it },
        bypass,
        { bypass = it },
        results,
        null,
        onQuery = { results = answers }.takeIf { domain.isNotBlank() },
        pop,
        onViewCache = { nav.page(RvDiagPageKind.DnsCache) },
        onAddRule = { nav.rule(results.firstOrNull()?.domain?.trimEnd('.')) },
    )
}

/** A flow's destination as a rule matches it: a name, or an address as a range of one, as the app's flow page gives it. */
private fun flowTarget(flow: RvFlow): String? = flow.target?.let {
    when {
        ':' in it -> "$it/128"
        it.all { c -> c.isDigit() || c == '.' } -> "$it/32"
        else -> it
    }
}
