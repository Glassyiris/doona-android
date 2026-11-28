package dev.doona.android.feature.diagnostics

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.doona.android.R
import dev.doona.android.designsystem.rv.LocalFrameInsets
import dev.doona.android.designsystem.rv.RV_NO_VALUE
import dev.doona.android.designsystem.rv.RvAddRow
import dev.doona.android.designsystem.rv.RvCaption
import dev.doona.android.designsystem.rv.RvCard
import dev.doona.android.designsystem.rv.RvChipPick
import dev.doona.android.designsystem.rv.RvEmptyCaption
import dev.doona.android.designsystem.rv.RvFieldStack
import dev.doona.android.designsystem.rv.RvFilterChipRow
import dev.doona.android.designsystem.rv.RvGutter
import dev.doona.android.designsystem.rv.RvIconDisc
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
import dev.doona.android.designsystem.rv.RvStatRow
import dev.doona.android.designsystem.rv.RvSwitchRow
import dev.doona.android.designsystem.rv.RvTextField
import dev.doona.android.designsystem.rv.SEPARATOR
import dev.doona.android.designsystem.rv.rememberRvFormat
import dev.doona.android.feature.model.text
import java.text.NumberFormat
import java.util.Locale

/**
 * DNS 查詢 (doona web's DNS › 查詢, `POST /dns/query`): the name to ask, then the request's settings as settings rows
 * (類型, 上游 with 自動 leaving the pick to `dns.routing`, 略過快取), and 查詢 at the bottom. Each result follows under
 * its name and type: whether the cache answered, the status, the upstream, the route's source and rule, and the time;
 * then 回答記錄, each answer's data over its owner (when it is not the name asked, as down a CNAME chain), type and TTL.
 * An answer opens the quick rule for its address; 新增規則 starts one from the name; 檢視快取 opens DNS 快取 on it.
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
) {
    RvDiagPage(
        stringResource(R.string.rv_diag_dns_query),
        onBack,
        bottomAction = { RvPrimaryButton(stringResource(R.string.rv_diag_query), { onQuery?.invoke() }, enabled = onQuery != null) },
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
        results.forEach { Result(it) }
        if (results.isNotEmpty()) {
            RvGutter {
                RvCard { RvAddRow(stringResource(R.string.rv_policy_new_rule), onAddRule) }
                RvCard { RvDiagNavRow(R.drawable.rv_sym_memory, stringResource(R.string.rv_diag_view_cache), onClick = onViewCache) }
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
            RvStatRow(stringResource(R.string.rv_diag_elapsed), ms(result.elapsedMs))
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
 * matches 刪除符合項目 deletes); the caption counts the runtime cache and says it lives only in memory; the chips pick a
 * type and whether expired entries show. Each entry is its name, its type, when it expires and until when honk may
 * still serve it stale, with its status at the end; a tap offers 新增規則 and 刪除. 清除全部快取 ends the page.
 */
@Composable
internal fun RvDnsCacheScreen(entries: List<RvDnsCacheEntry>, total: Long?, banner: RvNotice?, onClear: (() -> Unit)?, onBack: () -> Unit) {
    val format = rememberRvFormat()
    val count = total?.let(::rvCount) ?: RV_NO_VALUE
    RvDiagPage(
        stringResource(R.string.rv_diag_dns_cache),
        onBack,
        caption = stringResource(R.string.rv_diag_cache_caption, count),
        control = { RvFilterChipRow(RvChipPick(stringResource(R.string.rv_diag_all_types)), RvChipPick(stringResource(R.string.rv_diag_without_expired))) },
        field = { glass, modifier -> RvDiagSearch(stringResource(R.string.rv_diag_match_names), glass, modifier) },
    ) {
        RvGutter(banner = banner) {
            RvCard {
                entries.forEach { e ->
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
            RvCard { RvRow({ RvIconDisc(R.drawable.rv_sym_delete) }, stringResource(R.string.rv_diag_clear_all_cache), null, onClick = onClear) }
        }
    }
}

/**
 * DNS 記錄 (doona web's DNS › 解析記錄, `GET /dns/log`): the bar's capsule filters names; the caption counts what honk
 * retains and what is loaded; the chips pick a type and a device. Each record is the name asked over its type and its
 * result (the answers, or the failing status in the error hue), its time over where the answer came from (快取命中, or
 * the upstream and its time); a tap opens the record. 載入較舊記錄 loads the next page, 匯出 CSV writes what is loaded.
 */
@Composable
internal fun RvDnsLogScreen(records: List<RvDnsLogRecord>, retained: Int, banner: RvNotice?, onOlder: (() -> Unit)?, onRecord: (Int) -> Unit, onBack: () -> Unit) {
    val format = rememberRvFormat()
    RvDiagPage(
        stringResource(R.string.rv_diag_dns_log),
        onBack,
        caption = stringResource(R.string.rv_diag_dns_log_caption, retained, records.size),
        control = { RvFilterChipRow(RvChipPick(stringResource(R.string.rv_diag_all_types)), RvChipPick(stringResource(R.string.rv_diag_all_devices))) },
        field = { glass, modifier -> RvDiagSearch(stringResource(R.string.rv_diag_domain_contains), glass, modifier) },
    ) {
        RvGutter(banner = banner) {
            RvCard {
                records.forEachIndexed { i, r ->
                    val failed = r.status != OK
                    // The row names what the question asked for; a CNAME on the way is on the record's page.
                    val result = if (failed) r.status else r.answers.filter { it.type == r.type }.joinToString(LIST) { it.data }
                    RvRow(
                        null,
                        r.name,
                        r.type + SEPARATOR + result,
                        onClick = { onRecord(i) },
                        titleEnd = { RvEndValue(format.clock(r.atEpochMs)) },
                        subtitleEnd = { RvEndSub(if (r.cached) cacheText(true) else listOfNotNull(r.upstream, ms(r.elapsedMs)).joinToString(SEPARATOR)) },
                        titleKeepWords = false,
                        subtitleError = failed,
                    )
                }
                RvSeeAll(stringResource(R.string.rv_diag_load_older_records), shown = onOlder != null) { onOlder?.invoke() }
            }
            RvCard { RvDiagNavRow(R.drawable.rv_sym_download, stringResource(R.string.rv_diag_export_csv), onClick = null) }
        }
    }
}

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
                RvStatRow(stringResource(R.string.rv_diag_elapsed), ms(record.elapsedMs))
                RvStatRow(stringResource(R.string.rv_diag_time), clock)
            }
        }
        Answers(record.answers, record.name, record.status) { RvCard { RvAddRow(stringResource(R.string.rv_policy_new_rule), onAddRule) } }
    }
}

@Composable
private fun cacheText(cached: Boolean): String = if (cached) stringResource(R.string.rv_diag_cache_hit) else stringResource(R.string.rv_diag_cache_miss)

private fun ms(n: Int): String = rvCount(n.toLong()) + " ms"

private const val OK = "NOERROR"
private const val LIST = ", "

/** The types DNS 查詢 asks honk for. */
internal val RV_DNS_TYPES = listOf("A", "AAAA")
