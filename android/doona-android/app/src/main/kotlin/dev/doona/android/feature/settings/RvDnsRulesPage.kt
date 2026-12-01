package dev.doona.android.feature.settings

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import dev.doona.android.R
import dev.doona.android.designsystem.rv.LocalFrameInsets
import dev.doona.android.designsystem.rv.RV_ROW_TITLE_LINES
import dev.doona.android.designsystem.rv.RvBannerSlot
import dev.doona.android.designsystem.rv.RvCaption
import dev.doona.android.designsystem.rv.RvCard
import dev.doona.android.designsystem.rv.RvConfirmSheet
import dev.doona.android.designsystem.rv.RvEditPart
import dev.doona.android.designsystem.rv.RvGlassButton
import dev.doona.android.designsystem.rv.RvGutter
import dev.doona.android.designsystem.rv.RvItems
import dev.doona.android.designsystem.rv.RvListEdit
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvPageHeader
import dev.doona.android.designsystem.rv.RvPrimaryButton
import dev.doona.android.designsystem.rv.RvRowRemove
import dev.doona.android.designsystem.rv.RvScrollPage
import dev.doona.android.designsystem.rv.RvSectionTitle
import dev.doona.android.designsystem.rv.RvSettingsAddRow
import dev.doona.android.designsystem.rv.RvSettingsNavRow
import dev.doona.android.designsystem.rv.RvSkeletonCard
import dev.doona.android.designsystem.rv.RvSkeletonFade
import dev.doona.android.designsystem.rv.RvSkeletonRow
import dev.doona.android.designsystem.rv.RvSpace
import dev.doona.android.designsystem.rv.RvWhole
import dev.doona.android.designsystem.rv.SEPARATOR

/** The two DNS lists of honk's `dns.routing` (schema 4 §8): `request` (查詢) and `response` (回應). */
internal enum class RvDnsList { Query, Response }

/**
 * A DNS statement's action: `reject`, `asis` (to the server the query was addressed to) and an upstream for a query;
 * `accept`, `reject` and an upstream (asked again) for a response.
 */
internal enum class RvDnsAction { Reject, AsIs, Accept, Upstream }

/**
 * A statement of a DNS list as the list shows it: its match in honk text ([source], null for the list's fallback, the
 * last row), what it does and the server it names.
 */
@Immutable
internal data class RvDnsRow(val source: String?, val action: RvDnsAction, val upstream: String? = null)

/** The two DNS lists of the config, query and response, each in file order and ending with its fallback. */
@Immutable
internal data class RvDnsLists(val query: List<RvDnsRow>, val response: List<RvDnsRow>)

/**
 * DNS 規則 (config plan row 17; no prototype, sample only): the config's DNS query and response statements, each list
 * as its own section in file order, how they are tried under the title. A row is the statement's match in honk text
 * (what the user finds in dns.dae), over its action and the server it names, after its action's glyph. The last row
 * is the list's fallback (其餘查詢, 其餘回應), which stays. A tap opens the statement's page (the DNS rule page). With
 * [edit] each statement ends with the remove control (the fallback keeps its place empty) and 新增規則 ends each card.
 * A [banner] (a removal the phone could not stage, a failed read) heads the sections. Before the first read ([lists]
 * null) each section's card is a skeleton of nav rows under its title, and the statements fade in over it.
 */
@Composable
internal fun RvDnsRulesPage(
    lists: RvDnsLists?,
    onBack: () -> Unit,
    onOpen: (RvDnsList, Int) -> Unit = { _, _ -> },
    onAdd: (RvDnsList) -> Unit = {},
    edit: RvListEdit? = null,
    banner: RvNotice? = null,
) {
    val insets = LocalFrameInsets.current ?: WindowInsets.systemBars
    val title = stringResource(R.string.rv_dns_rules_title)
    var deleting by rememberSaveable { mutableStateOf<Pair<RvDnsList, Int>?>(null) }
    RvScrollPage(
        title,
        insets,
        onBack = onBack,
    ) { titleBlock ->
        RvPageHeader(title, titleBlock, insets, caption = { RvCaption(stringResource(R.string.rv_policy_rules_order)) })
        RvBannerSlot(banner, RvSpace.none)
        DnsSection(RvDnsList.Query, lists?.query, first = banner == null, edit, onOpen, { onAdd(RvDnsList.Query) }) { deleting = RvDnsList.Query to it }
        DnsSection(RvDnsList.Response, lists?.response, first = false, edit, onOpen, { onAdd(RvDnsList.Response) }) { deleting = RvDnsList.Response to it }
    }
    val target = deleting?.let { (list, i) -> (if (list == RvDnsList.Query) lists?.query else lists?.response)?.getOrNull(i) }
    RvConfirmSheet(
        visible = target != null,
        title = stringResource(R.string.rv_rule_delete_title),
        body = stringResource(R.string.rv_rule_delete_body, target?.source.orEmpty()),
        confirm = stringResource(R.string.rv_rule_delete_confirm),
        dismiss = stringResource(R.string.rv_cancel),
        onConfirm = {
            deleting?.let { (list, i) -> edit?.onRemove("${list.name}:$i") }
            deleting = null
        },
        onDismiss = { deleting = null },
        bodyKeepWords = false,
    )
}

/**
 * One DNS list under its title: its statements, the fallback last; in an editable list the remove controls and 新增規則.
 * Until the list is read ([rows] null) the card is a skeleton of nav rows.
 */
@Composable
private fun DnsSection(
    list: RvDnsList,
    rows: List<RvDnsRow>?,
    first: Boolean,
    editing: RvListEdit?,
    onOpen: (RvDnsList, Int) -> Unit,
    onAdd: () -> Unit,
    onRemove: (Int) -> Unit,
) {
    val heading = if (list == RvDnsList.Query) R.string.rv_config_dns_queries else R.string.rv_config_dns_answers
    val section = stringResource(heading)
    RvSectionTitle(section, Modifier.padding(horizontal = RvSpace.gutter), first = first)
    RvGutter {
        RvSkeletonFade(rows == null, { RvSkeletonCard(description = section) { repeat(SKELETON_ROWS) { RvSkeletonRow(it, chevron = true) } } }) {
            if (rows != null) Statements(list, rows, editing, onOpen, onAdd, onRemove)
        }
    }
}

/** A read DNS list's card. */
@Composable
private fun Statements(list: RvDnsList, rows: List<RvDnsRow>, editing: RvListEdit?, onOpen: (RvDnsList, Int) -> Unit, onAdd: () -> Unit, onRemove: (Int) -> Unit) {
    RvCard {
        rows.forEachIndexed { i, row ->
            val title = row.source ?: stringResource(if (list == RvDnsList.Query) R.string.rv_dns_rest_query else R.string.rv_dns_rest_response)
            val remove = editing?.let { RvRowRemove(if (row.source == null) null else ({ onRemove(i) })) }
            RvSettingsNavRow(
                title,
                row.action.glyph,
                { onOpen(list, i) },
                subtitle = dnsRowLine(list, row),
                code = row.source != null,
                // Honk text is what the user looks for in dns.dae: never cut, as on the skipped list.
                titleLines = if (row.source != null) Int.MAX_VALUE else RV_ROW_TITLE_LINES,
                titleKeepWords = false,
                titleWhole = RvWhole.HonkText.takeIf { row.source != null },
                remove = remove,
                removeLabel = stringResource(R.string.rv_list_remove, title),
            )
        }
        // Entering 編輯 it grows in under the rows, and leaving it folds away, as a row does.
        RvItems(listOfNotNull(RvEditPart.ADD.takeIf { editing != null }), { it }) { RvSettingsAddRow(stringResource(R.string.rv_policy_new_rule), onAdd, disc = true) }
    }
}

/** A row's line: its action and the server it names. */
@Composable
private fun dnsRowLine(list: RvDnsList, row: RvDnsRow): String = listOfNotNull(
    stringResource(rvDnsActionLabel(list, row.action)),
    row.upstream,
).joinToString(SEPARATOR)

/** An action's glyph: 拒絕's block, a server's DNS mark, 原伺服器's onward arrow, 接受's check. */
@get:DrawableRes
private val RvDnsAction.glyph: Int
    get() = when (this) {
        RvDnsAction.Reject -> R.drawable.rv_sym_block
        RvDnsAction.Upstream -> R.drawable.rv_sym_dns
        RvDnsAction.AsIs -> R.drawable.rv_sym_arrow_right_alt
        RvDnsAction.Accept -> R.drawable.rv_sym_check
    }

@StringRes
internal fun rvDnsActionLabel(list: RvDnsList, action: RvDnsAction): Int = when (action) {
    RvDnsAction.Reject -> R.string.rv_policy_reject
    RvDnsAction.AsIs -> R.string.rv_dns_action_original
    RvDnsAction.Accept -> R.string.rv_dns_action_accept
    RvDnsAction.Upstream -> if (list == RvDnsList.Query) R.string.rv_dns_action_server else R.string.rv_dns_action_requery
}

/** Rows in each list's skeleton, as on DNS 伺服器. */
private const val SKELETON_ROWS = 2
