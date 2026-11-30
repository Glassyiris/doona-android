package dev.doona.android.feature.diagnostics

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RvGutter
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvNoticeKind
import dev.doona.android.engine.ErrorCode
import dev.doona.android.engine.InstalledApps
import dev.doona.android.feature.errorCode
import dev.doona.android.feature.messageRes
import dev.doona.android.feature.passing
import dev.doona.android.feature.readMessageRes
import dev.doona.android.honk.NativeApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The diagnostic pages on honk's routes. Each page reads once when it opens; a failed read keeps the page's frame with
// the failure and 重試, never an empty list; a read again that fails for a passing reason keeps what the page showed.
// Streams (日誌檢視, 事件) are off until the native API carries SSE.

/** Where the diagnostic pages lead outside themselves: a connection, a new rule for a destination (null: none), and DNS 組態. */
internal class DiagNav(
    val onPage: (RvDiagPageKind) -> Unit,
    val onFlow: (String) -> Unit,
    val onConnection: (String) -> Unit,
    val onAddRule: (String?) -> Unit,
    val onDnsConfig: () -> Unit,
)

/** 總覽 on `GET /runtime`, `/version`, `/runtime/memory` and `/capabilities`; its card opens the other pages. */
@Composable
internal fun DiagOverviewRoute(api: NativeApi, onBack: () -> Unit, onPage: (RvDiagPageKind) -> Unit) {
    DiagRead(stringResource(R.string.rv_diag_overview), onBack, { api.overview() }) { o, _, _ -> RvOverviewScreen(o, onBack, onPage) }
}

/** One of the pages 總覽 opens. */
@Composable
internal fun DiagPageRoute(api: NativeApi, page: RvDiagPageKind, nav: DiagNav, onBack: () -> Unit) {
    when (page) {
        RvDiagPageKind.Flows -> FlowsRoute(api, nav, onBack)

        RvDiagPageKind.DnsQuery -> DnsQueryRoute(api, nav, onBack)

        RvDiagPageKind.DnsCache -> DnsCacheRoute(api, onBack)

        RvDiagPageKind.DnsLog -> DnsLogRoute(api, nav, onBack)

        RvDiagPageKind.DnsStats -> DnsStatsRoute(api, nav, onBack)

        // honk-gap:native-stream: honk serves these as SSE, which NativeApi cannot carry yet.
        RvDiagPageKind.Logs -> RvLogsScreen(null, onBack)

        RvDiagPageKind.Events -> RvEventsScreen(null, onBack)
    }
}

/**
 * A flow by honk's [id] (`GET /flows/{id}`), its app found by its owner's uid in [apps]: 檢視連線 opens its connection, 新增規則 starts a rule for its target, or an
 * empty one when honk gives no host or address.
 */
@Composable
internal fun DiagFlowRoute(api: NativeApi, apps: InstalledApps, id: String, nav: DiagNav, onBack: () -> Unit) {
    DiagRead(stringResource(R.string.rv_diag_flows), onBack, { api.flow(id, apps) }) { flow, _, _ ->
        // A flow with no domain gives its address, which a rule matches as a CIDR (as 連線 does).
        val target = flow.target?.let {
            if (':' in it) {
                "$it/128"
            } else if (it.all { c -> c.isDigit() || c == '.' }) {
                "$it/32"
            } else {
                it
            }
        }
        RvFlowDetailScreen(flow, onBack, nav.onConnection, onAddRule = { nav.onAddRule(target) })
    }
}

@Composable
private fun FlowsRoute(api: NativeApi, nav: DiagNav, onBack: () -> Unit) {
    DiagRead(stringResource(R.string.rv_diag_flows), onBack, { api.flows() to runCatching { api.flowRecording() }.getOrNull() }) { (f, recording), _, _ ->
        var map by rememberSaveable { mutableStateOf(false) }
        var byDevice by rememberSaveable { mutableStateOf(false) }
        if (map) {
            BackHandler { map = false }
            RvFlowMapScreen(f.map, f.flows.size, byDevice, { byDevice = it }, onBack = { map = false })
        } else {
            RvFlowsScreen(f.flows, f.map, f.coverage, recording, onBack, onMap = { map = true }, onFlow = { nav.onFlow(it.id) })
        }
    }
}

/** DNS 查詢: honk is asked only when 查詢 is pressed. */
@Composable
private fun DnsQueryRoute(api: NativeApi, nav: DiagNav, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var domain by rememberSaveable { mutableStateOf("") }
    var bypass by rememberSaveable { mutableStateOf(false) }
    var results by remember { mutableStateOf(emptyList<RvDnsResult>()) }
    var failure by remember { mutableStateOf<ErrorCode?>(null) }
    var busy by remember { mutableStateOf(false) }
    val query = {
        val name = domain.trim()
        busy = true
        scope.launch {
            val answer = withContext(Dispatchers.IO) { runCatching { api.dnsQuery(name, bypass) } }
            results = answer.getOrDefault(emptyList())
            failure = answer.exceptionOrNull()?.errorCode()
            busy = false
        }
        Unit
    }
    RvDnsQueryScreen(
        domain,
        { domain = it },
        bypass,
        { bypass = it },
        results,
        failure?.let { failureNotice(R.string.rv_diag_query_failed, it, query) },
        onQuery = query.takeIf { !busy && domain.isNotBlank() },
        onBack,
        onViewCache = { nav.onPage(RvDiagPageKind.DnsCache) },
        onAddRule = { nav.onAddRule(results.firstOrNull()?.domain?.trimEnd('.')) },
    )
}

/**
 * DNS 快取: 清除全部快取 flushes honk's cache and reads it again. A cache honk cannot read (one past its snapshot's
 * size) can still be cleared: the page then shows no entries, the read's failure and its 重試.
 */
@Composable
private fun DnsCacheRoute(api: NativeApi, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    DiagRead(stringResource(R.string.rv_diag_dns_cache), onBack, { runCatching { api.dnsCache() } }) { read, reload, _ ->
        var failure by remember { mutableStateOf<ErrorCode?>(null) }
        var busy by remember { mutableStateOf(false) }
        val clear = {
            busy = true
            scope.launch {
                failure = withContext(Dispatchers.IO) { runCatching { api.flushDnsCache() } }.exceptionOrNull()?.errorCode()
                busy = false
                if (failure == null) reload()
            }
            Unit
        }
        val cache = read.getOrNull()
        val banner = failure?.let { failureNotice(R.string.rv_diag_flush_failed, it, clear, reason = it.messageRes()) }
            ?: read.exceptionOrNull()?.let { failureNotice(R.string.rv_diag_read_failed, it.errorCode(), reload) }
        RvDnsCacheScreen(cache?.entries.orEmpty(), cache?.usage?.entries, banner, onClear = clear.takeIf { !busy }, onBack)
    }
}

/**
 * DNS 記錄: 載入較舊記錄 appends honk's next page; when that fails, 重試 asks for the same page again, the pages read
 * kept, or reads the list again from the newest when honk's cursor expired. A record opens on this page and back
 * returns to the list.
 */
@Composable
private fun DnsLogRoute(api: NativeApi, nav: DiagNav, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    DiagRead(stringResource(R.string.rv_diag_dns_log), onBack, { api.dnsLog() }) { first, reload, readFailed ->
        var pages by remember(first) { mutableStateOf(listOf(first)) }
        var failure by remember(first) { mutableStateOf<ErrorCode?>(null) }
        var busy by remember { mutableStateOf(false) }
        var open by remember(first) { mutableStateOf<Int?>(null) }
        val records = pages.flatMap { it.records }
        val record = open?.let(records::getOrNull)
        if (record != null) {
            BackHandler { open = null }
            RvDnsRecordScreen(record, onBack = { open = null }, onAddRule = { nav.onAddRule(record.name.trimEnd('.')) })
            return@DiagRead
        }
        val older = pages.last().next?.let { cursor ->
            {
                if (!busy) {
                    busy = true
                    scope.launch {
                        val page = withContext(Dispatchers.IO) { runCatching { api.dnsLog(cursor) } }
                        page.onSuccess { pages = pages + it }
                        failure = page.exceptionOrNull()?.errorCode()
                        busy = false
                    }
                }
            }
        }
        val banner = readFailed ?: failure?.let { failureNotice(R.string.rv_diag_read_failed, it, if (it == ErrorCode.NotFound) reload else older ?: reload) }
        RvDnsLogScreen(records, pages.last().retained, banner, older, onRecord = { open = it }, onBack)
    }
}

/** DNS 統計 over the retained log's newest [STATS_PAGES] pages and the cache's usage. */
@Composable
private fun DnsStatsRoute(api: NativeApi, nav: DiagNav, onBack: () -> Unit) {
    // honk-gap:dns-stats: honk keeps no DNS statistics, so the counts cover the pages read.
    DiagRead(stringResource(R.string.rv_diag_dns_statistics), onBack, { api.dnsLogPages(STATS_PAGES) to runCatching { api.dnsCacheUsage() }.getOrNull() }) { (log, usage), _, _ ->
        var byDomain by rememberSaveable { mutableStateOf(true) }
        RvDnsStatsScreen(log.records, log.retained, usage, byDomain, { byDomain = it }, onBack, nav.onDnsConfig, onViewCache = { nav.onPage(RvDiagPageKind.DnsCache) })
    }
}

/** How many pages of the DNS log DNS 統計 reads: 1,000 records at honk's page of 200. */
private const val STATS_PAGES = 5

/**
 * [read] on `Dispatchers.IO` when the page opens and again on each reload: [content] gets the value, the reload, and the
 * notice with 重試 of a reload that failed for a passing reason ([diagAnswer]) over the value read before. Until the
 * first answer the page is its bare frame under [title]; a failure with nothing read, or one that does not pass, is that
 * frame with the reason and 重試. A reload keeps what the page showed until honk answers.
 */
@Composable
private fun <T> DiagRead(title: String, onBack: () -> Unit, read: () -> T, content: @Composable (T, reload: () -> Unit, failed: RvNotice?) -> Unit) {
    var round by remember { mutableIntStateOf(0) }
    val reload: () -> Unit = { round++ }
    val state by produceState<Pair<Result<T>, ErrorCode?>?>(null, round) {
        value = diagAnswer(value, withContext(Dispatchers.IO) { runCatching(read) })
    }
    val (answer, failed) = state ?: return RvDiagPage(title, onBack) {}
    answer.fold(
        onSuccess = { content(it, reload, failed?.let { code -> failureNotice(R.string.rv_diag_read_failed, code, reload) }) },
        onFailure = { e ->
            val code = e.errorCode()
            // What honk no longer keeps (410 flow_expired) cannot come back: the notice leads back instead of 重試.
            val notice = if (code == ErrorCode.NotFound) failureNotice(R.string.rv_diag_read_failed, code, onBack, R.string.ui_back) else failureNotice(R.string.rv_diag_read_failed, code, reload)
            RvDiagPage(title, onBack) { RvGutter(banner = notice) {} }
        },
    )
}

/**
 * What a diagnostic page shows after [answer] over what it [shown]: a read that failed for a passing reason
 * ([ErrorCode.passing]) keeps the value read before, with that failure's code; any other answer takes its place.
 */
internal fun <T> diagAnswer(shown: Pair<Result<T>, ErrorCode?>?, answer: Result<T>): Pair<Result<T>, ErrorCode?> {
    val code = answer.exceptionOrNull()?.errorCode()
    val kept = shown?.first?.takeIf { it.isSuccess }
    return if (kept != null && code != null && code.passing) kept to code else answer to null
}

@Composable
internal fun failureNotice(title: Int, code: ErrorCode, retry: () -> Unit, action: Int = R.string.rv_retry, reason: Int = code.readMessageRes()) =
    RvNotice(RvNoticeKind.Error, stringResource(title), stringResource(reason), stringResource(action), retry)
