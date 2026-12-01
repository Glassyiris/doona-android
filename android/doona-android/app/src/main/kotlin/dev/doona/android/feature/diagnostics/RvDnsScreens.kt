package dev.doona.android.feature.diagnostics

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.doona.android.R
import dev.doona.android.designsystem.rv.LocalFrameInsets
import dev.doona.android.designsystem.rv.RV_NO_VALUE
import dev.doona.android.designsystem.rv.RvAddRow
import dev.doona.android.designsystem.rv.RvBusy
import dev.doona.android.designsystem.rv.RvCaption
import dev.doona.android.designsystem.rv.RvCard
import dev.doona.android.designsystem.rv.RvEmptyCaption
import dev.doona.android.designsystem.rv.RvFadeThrough
import dev.doona.android.designsystem.rv.RvFieldStack
import dev.doona.android.designsystem.rv.RvGutter
import dev.doona.android.designsystem.rv.RvIconDisc
import dev.doona.android.designsystem.rv.RvItems
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvPageHeader
import dev.doona.android.designsystem.rv.RvPrimaryButton
import dev.doona.android.designsystem.rv.RvRow
import dev.doona.android.designsystem.rv.RvScrollPage
import dev.doona.android.designsystem.rv.RvSearchPill
import dev.doona.android.designsystem.rv.RvSeeAll
import dev.doona.android.designsystem.rv.RvSettingsCard
import dev.doona.android.designsystem.rv.RvSettingsNavRow
import dev.doona.android.designsystem.rv.RvSettingsRow
import dev.doona.android.designsystem.rv.RvSize
import dev.doona.android.designsystem.rv.RvStatRow
import dev.doona.android.designsystem.rv.RvSwitchRow
import dev.doona.android.designsystem.rv.RvTextField
import dev.doona.android.designsystem.rv.SEPARATOR
import dev.doona.android.designsystem.rv.rememberRvFormat
import dev.doona.android.feature.nodes.rememberRowsComposed
import dev.doona.android.feature.model.text

/**
 * DNS 查詢 (doona web's DNS › 查詢, `POST /dns/query`): the name to ask, then the request's settings as settings rows
 * (類型, 上游 with 自動 leaving the pick to `dns.routing`, 略過快取), and 查詢 at the bottom. Each result follows under
 * its name and type: whether the cache answered, the status, the upstream, the route's source and rule, and the time;
 * then 回答記錄, each answer's data over its owner (when it is not the name asked, as down a CNAME chain), type and TTL.
 * 新增規則 starts a rule from the name; 檢視快取 opens DNS 快取.
 * [onQuery] is null with no name to ask; while a query runs ([querying]) 查詢 shows it is busy and takes no second tap.
 */
@Composable
internal fun RvDnsQueryScreen(
    domain: String,
    onDomain: (String) -> Unit,
    bypass: Boolean,
    onBypass: (Boolean) -> Unit,
    results: List<RvDnsResult>,
    banner: RvNotice?,
    onQuery: (() -> Unit)?,
    onBack: () -> Unit,
    onViewCache: () -> Unit,
    onAddRule: () -> Unit,
    querying: Boolean = false,
) {
    RvDiagPage(
        stringResource(R.string.rv_diag_dns_query),
        onBack,
        bottomAction = { RvPrimaryButton(stringResource(R.string.rv_diag_query), { onQuery?.invoke() }, enabled = onQuery != null || querying, busy = querying) },
    ) {
        RvGutter(banner = banner) {
            RvFieldStack { RvTextField(domain, onDomain, label = stringResource(R.string.rv_rule_edit_domain)) }
            RvSettingsCard {
                // The type and the upstream have no picker yet: doona asks honk for A and AAAA through dns.routing.
                RvSettingsRow(stringResource(R.string.rv_diag_type), icon = R.drawable.rv_sym_dns, subtitle = RV_DNS_TYPES.joinToString(SEPARATOR)) {}
                RvSettingsRow(stringResource(R.string.rv_diag_upstream), icon = R.drawable.rv_sym_link, subtitle = stringResource(R.string.rv_diag_automatic)) {}
                RvSwitchRow(R.drawable.rv_sym_sync_alt, stringResource(R.string.rv_diag_bypass_cache), bypass, onChange = onBypass)
            }
        }
        // The first answer opens under the fields as one block; another answer fades through it in place.
        RvItems(listOfNotNull(results.takeIf { it.isNotEmpty() }), key = { RESULTS }) { shown ->
            RvFadeThrough(shown, "dns results", alignment = Alignment.TopCenter) { answer ->
                Column(Modifier.fillMaxWidth()) {
                    answer.forEach { Result(it) }
                    RvGutter {
                        RvCard { RvAddRow(stringResource(R.string.rv_policy_new_rule), onAddRule) }
                        RvCard { RvDiagNavRow(R.drawable.rv_sym_memory, stringResource(R.string.rv_diag_view_cache), onClick = onViewCache) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Result(result: RvDnsResult) {
    RvDiagSection(result.domain + " " + result.type)
    RvGutter {
        RvCard {
            RvStatRow(stringResource(R.string.rv_diag_cache), cacheText(result.cached))
            RvStatRow(stringResource(R.string.rv_diag_state), result.status)
            RvStatRow(stringResource(R.string.rv_diag_upstream), result.upstream ?: RV_NO_VALUE, valueKeepWords = false)
            RvStatRow(stringResource(R.string.rv_diag_route_source), result.routeSource.text())
            RvStatRow(stringResource(R.string.rv_diag_route_rule), result.routeRule ?: RV_NO_VALUE, valueKeepWords = false)
            RvStatRow(stringResource(R.string.rv_diag_elapsed), rvMs(result.elapsedMs))
        }
    }
    Answers(result.answers, result.domain, result.status) {}
}

/** 回答記錄: each answer as a row, or with none the library's empty caption with the [status] honk answered; then [after]. */
@Composable
private fun Answers(answers: List<RvDnsAnswer>, asked: String, status: String, after: @Composable ColumnScope.() -> Unit) {
    RvDiagSection(stringResource(R.string.rv_diag_answers))
    RvGutter {
        if (answers.isEmpty()) {
            RvEmptyCaption(stringResource(R.string.rv_diag_no_answers), status)
        } else {
            RvCard {
                answers.forEach { a ->
                    val owner = a.owner?.takeUnless { it.equals(asked, ignoreCase = true) }
                    val line = listOfNotNull(owner, a.type, stringResource(R.string.rv_diag_ttl, a.ttl)).joinToString(SEPARATOR)
                    RvRow(null, a.data, line, titleKeepWords = false, subtitleKeepWords = false)
                }
            }
        }
        after()
    }
}

/**
 * DNS 快取 (doona web's DNS › 快取, `GET /dns/cache`): the bar's capsule matches names (the web's 比對內容, whose
 * matches 刪除符合項目 deletes); the caption counts the runtime cache and says it lives only in memory; the faded chips
 * stand for a type and whether expired entries show. Each entry is its name, its type, when it expires and until when honk may
 * still serve it stale, with its status at the end. 清除全部快取 ends the page; while
 * [clearing] its row stays and a busy bar fades in at its end, and the entries read after it fade through the old.
 */
@Composable
internal fun RvDnsCacheScreen(entries: List<RvDnsCacheEntry>, total: Long?, banner: RvNotice?, clearing: Boolean, onClear: () -> Unit, onBack: () -> Unit) {
    val format = rememberRvFormat()
    val count = total?.let(::rvCount) ?: RV_NO_VALUE
    val composed = rememberRowsComposed(entries.size)
    RvDiagPage(
        stringResource(R.string.rv_diag_dns_cache),
        onBack,
        caption = pluralStringResource(R.plurals.rv_diag_cache_caption, total?.toInt() ?: 0, count),
        control = { RvDiagChips(stringResource(R.string.rv_diag_all_types), stringResource(R.string.rv_diag_without_expired)) },
        field = { glass, modifier -> RvDiagSearch(stringResource(R.string.rv_diag_match_names), glass, modifier) },
    ) {
        RvGutter(banner = banner) {
            RvFadeThrough(entries, "dns cache", alignment = Alignment.TopCenter) { shown ->
                RvCard {
                    shown.take(composed()).forEach { e ->
                        val expires = stringResource(R.string.rv_diag_expires, format.time(e.expiresAtEpochMs))
                        val stale = e.staleUntilEpochMs?.let { stringResource(R.string.rv_diag_stale_until, format.time(it)) }
                        RvRow(
                            null,
                            e.domain,
                            listOfNotNull(e.type, expires, stale).joinToString(SEPARATOR),
                            titleEnd = { RvEndValue(e.status) },
                            titleKeepWords = false,
                        )
                    }
                }
            }
            RvCard {
                RvRow(
                    { RvIconDisc(R.drawable.rv_sym_delete) },
                    stringResource(R.string.rv_diag_clear_all_cache),
                    null,
                    onClick = { if (!clearing) onClear() },
                    trailing = { RvFadeThrough(clearing, "busy", alignment = Alignment.CenterEnd) { if (it) RvBusy(Modifier.width(RvSize.busy)) } },
                )
            }
        }
    }
}

/**
 * DNS 記錄 (doona web's DNS › 解析記錄, `GET /dns/log`): the bar's capsule filters names; the caption counts what honk
 * retains and what is loaded; the faded chips stand for a type and a device. Each record is the name asked over its type and its
 * result (the answers, or the failing status in the error hue), its time over where the answer came from (快取命中, or
 * the upstream and its time); a tap opens the record, by its place in all [pages]. 載入較舊記錄 loads the next page,
 * which opens under the ones loaded as one block; 匯出 CSV writes what is loaded.
 */
@Composable
internal fun RvDnsLogScreen(pages: List<List<RvDnsLogRecord>>, retained: Int, banner: RvNotice?, onOlder: (() -> Unit)?, onRecord: (Int) -> Unit, onBack: () -> Unit) {
    val format = rememberRvFormat()
    val loaded = pages.sumOf { it.size }
    // The first page's rows that fill the window in the page's first frame, the rest one a frame after, as the node
    // picker's; a page 載入較舊記錄 adds opens as one block.
    val composed = rememberRowsComposed(pages.firstOrNull()?.size ?: 0)
    RvDiagPage(
        stringResource(R.string.rv_diag_dns_log),
        onBack,
        caption = stringResource(R.string.rv_diag_dns_log_caption, retained, loaded),
        control = { RvDiagChips(stringResource(R.string.rv_diag_all_types), stringResource(R.string.rv_diag_all_devices)) },
        field = { glass, modifier -> RvDiagSearch(stringResource(R.string.rv_diag_domain_contains), glass, modifier) },
    ) {
        RvGutter(banner = banner) {
            RvCard {
                // Each page is one block: a page loaded later opens as a whole, not row by row.
                // A page leaving (the list read again) is drawn from its own records, not from the pages now held.
                val starts = pages.runningFold(0) { at, page -> at + page.size }
                RvItems(pages.mapIndexed { p, page -> DnsLogBlock(p, starts[p], page) }, key = { it.index }) { block ->
                    Column(Modifier.fillMaxWidth()) {
                        (if (block.index == 0) block.records.take(composed()) else block.records).forEachIndexed { i, r ->
                            val failed = r.status != DNS_OK
                            // The row names what the question asked for; a CNAME on the way is on the record's page.
                            val result = if (failed) r.status else r.answers.filter { it.type == r.type }.joinToString(SEPARATOR) { it.data }
                            RvRow(
                                null,
                                r.name,
                                stringResource(R.string.rv_diag_dns_log_line, r.type, result),
                                onClick = { onRecord(block.start + i) },
                                titleEnd = { RvEndValue(format.clock(r.atEpochMs)) },
                                subtitleEnd = { RvEndSub(if (r.cached) cacheText(true) else listOfNotNull(r.upstream, rvMs(r.elapsedMs)).joinToString(SEPARATOR)) },
                                titleKeepWords = false,
                                subtitleError = failed,
                            )
                        }
                    }
                }
                RvSeeAll(stringResource(R.string.rv_diag_load_older_records), shown = onOlder != null) { onOlder?.invoke() }
            }
            RvCard { RvDiagNavRow(R.drawable.rv_sym_download, stringResource(R.string.rv_diag_export_csv), onClick = null) }
        }
    }
}

/** DNS 記錄's page [index] of those loaded: its [records], the first of them at [start] in all of them. */
private data class DnsLogBlock(val index: Int, val start: Int, val records: List<RvDnsLogRecord>)

/**
 * A DNS record (doona web's 解析記錄 drawer): the name, its type and time; the facts (類型, 裝置, 狀態, 快取, 上游,
 * 路由來源, 路由規則, 耗時, 時間), 回答記錄, and 新增規則 from the record.
 */
@Composable
internal fun RvDnsRecordScreen(record: RvDnsLogRecord, onBack: () -> Unit, onAddRule: () -> Unit) {
    val insets = LocalFrameInsets.current ?: WindowInsets.systemBars
    val clock = rememberRvFormat().clock(record.atEpochMs)
    RvScrollPage(record.name, insets, onBack = onBack) { titleBlock ->
        RvPageHeader(record.name, titleBlock, insets, caption = { RvCaption(record.type + SEPARATOR + clock) })
        RvGutter {
            RvCard {
                RvStatRow(stringResource(R.string.rv_diag_type), record.type)
                RvStatRow(stringResource(R.string.rv_report_device), record.src ?: stringResource(R.string.rv_diag_the_resolver_itself), valueKeepWords = false)
                RvStatRow(stringResource(R.string.rv_diag_state), record.status)
                RvStatRow(stringResource(R.string.rv_diag_cache), cacheText(record.cached))
                RvStatRow(stringResource(R.string.rv_diag_upstream), record.upstream ?: RV_NO_VALUE, valueKeepWords = false)
                RvStatRow(stringResource(R.string.rv_diag_route_source), record.routeSource.text())
                RvStatRow(stringResource(R.string.rv_diag_route_rule), record.routeRule ?: RV_NO_VALUE, valueKeepWords = false)
                RvStatRow(stringResource(R.string.rv_diag_elapsed), rvMs(record.elapsedMs))
                RvStatRow(stringResource(R.string.rv_diag_time), clock)
            }
        }
        Answers(record.answers, record.name, record.status) { RvCard { RvAddRow(stringResource(R.string.rv_policy_new_rule), onAddRule) } }
    }
}

@Composable
private fun cacheText(cached: Boolean): String = if (cached) stringResource(R.string.rv_diag_cache_hit) else stringResource(R.string.rv_diag_cache_miss)

/** The status of a lookup that honk answered. */
internal const val DNS_OK = "NOERROR"

/** The key of DNS 查詢's answers as one block. */
private const val RESULTS = "results"

/** The types DNS 查詢 asks honk for. */
internal val RV_DNS_TYPES = listOf("A", "AAAA")
