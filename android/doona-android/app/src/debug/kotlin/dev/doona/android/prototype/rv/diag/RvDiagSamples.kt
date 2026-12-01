package dev.doona.android.prototype.rv.diag

import androidx.compose.runtime.Composable
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.feature.diagnostics.RvDnsCacheScreen
import dev.doona.android.feature.diagnostics.RvDnsCacheUsage
import dev.doona.android.feature.diagnostics.RvDnsLogRecord
import dev.doona.android.feature.diagnostics.RvDnsLogScreen
import dev.doona.android.feature.diagnostics.RvDnsQueryScreen
import dev.doona.android.feature.diagnostics.RvDnsRecordScreen
import dev.doona.android.feature.diagnostics.RvDnsResult
import dev.doona.android.feature.diagnostics.RvDnsStatsScreen
import dev.doona.android.feature.diagnostics.RvEvent
import dev.doona.android.feature.diagnostics.RvEventsScreen
import dev.doona.android.feature.diagnostics.RvFlow
import dev.doona.android.feature.diagnostics.RvFlowDetailScreen
import dev.doona.android.feature.diagnostics.RvFlowMapScreen
import dev.doona.android.feature.diagnostics.RvFlowsScreen
import dev.doona.android.feature.diagnostics.RvLogRecord
import dev.doona.android.feature.diagnostics.RvLogsScreen
import dev.doona.android.feature.diagnostics.RvOverviewScreen
import dev.doona.android.feature.model.RvLabel
import dev.doona.android.prototype.rv.samples.sampleText

/** The diagnostic pages as release draws them, from [RvDiagData] and with callbacks that do nothing. */
@Composable
internal fun RvFlowsSample(flows: List<RvFlow> = RvDiagData.flows) =
    RvFlowsScreen(flows, RvDiagData.map, RvDiagData.coverage, RvLabel.Text(sampleText("自動", "Auto")), onBack = {}, onMap = {}, onFlow = {})

@Composable
internal fun RvFlowDetailSample(flow: RvFlow = RvDiagData.flows.first()) = RvFlowDetailScreen(flow, onBack = {}, onConnection = {}, onAddRule = {})

@Composable
internal fun RvFlowMapSample(byDevice: Boolean = false) = RvFlowMapScreen(RvDiagData.map, RvDiagData.flows.size, byDevice, onByDevice = {}, onBack = {})

@Composable
internal fun RvDnsQuerySample(results: List<RvDnsResult> = RvDiagData.query) =
    RvDnsQueryScreen("www.youtube.com", {}, bypass = false, onBypass = {}, results, banner = null, onQuery = {}, onBack = {}, onViewCache = {}, onAddRule = {})

@Composable
internal fun RvDnsCacheSample() = RvDnsCacheScreen(RvDiagData.cache, RvDiagData.CACHE_ENTRIES.toLong(), banner = null, clearing = false, onClear = {}, onBack = {})

@Composable
internal fun RvDnsLogSample(records: List<RvDnsLogRecord> = RvDiagData.dnsLog, banner: RvNotice? = null) =
    RvDnsLogScreen(listOf(records), RvDiagData.LOG_RETAINED, banner = banner, onOlder = {}, onRecord = {}, onBack = {})

@Composable
internal fun RvDnsRecordSample(record: RvDnsLogRecord = RvDiagData.dnsLog.first()) = RvDnsRecordScreen(record, onBack = {}, onAddRule = {})

@Composable
internal fun RvDnsStatsSample(byDomain: Boolean = true) = RvDnsStatsScreen(
    RvDiagData.dnsLog,
    RvDiagData.dnsLog.size,
    RvDnsCacheUsage(RvDiagData.CACHE_ENTRIES.toLong(), RvDiagData.CACHE_CAPACITY.toLong(), positive = true, negative = true, persistent = false),
    byDomain,
    onByDomain = {},
    onBack = {},
    onDnsConfig = {},
    onViewCache = {},
)

@Composable
internal fun RvLogsSample(records: List<RvLogRecord> = RvDiagData.logs) = RvLogsScreen(records, onBack = {})

@Composable
internal fun RvEventsSample(events: List<RvEvent> = RvDiagData.events) = RvEventsScreen(events, onBack = {})

@Composable
internal fun RvOverviewSample() = RvOverviewScreen(RvDiagData.overview, onBack = {}, onPage = {})
