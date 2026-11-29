package dev.doona.android.feature.subscriptions

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RV_NODE_LINK_PLACEHOLDER
import dev.doona.android.designsystem.rv.RV_NO_VALUE
import dev.doona.android.designsystem.rv.RvBanner
import dev.doona.android.designsystem.rv.RvCaption
import dev.doona.android.designsystem.rv.RvCard
import dev.doona.android.designsystem.rv.RvCheckRow
import dev.doona.android.designsystem.rv.RvConfirmSheet
import dev.doona.android.designsystem.rv.RvIconDisc
import dev.doona.android.designsystem.rv.RvItems
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvNoticeKind
import dev.doona.android.designsystem.rv.RvRow
import dev.doona.android.designsystem.rv.RvSegmented
import dev.doona.android.designsystem.rv.RvSpace
import dev.doona.android.designsystem.rv.RvStatRow
import dev.doona.android.designsystem.rv.RvTextField
import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.messageRes
import dev.doona.android.feature.model.RvNode
import dev.doona.android.feature.nodes.ui.LocalRvRowActions
import dev.doona.android.feature.nodes.ui.RvNodePickRow
import dev.doona.android.feature.nodes.ui.RvRowActions

/** What 訂閱's 組態內 card and 新增節點's sheet ask for. */
internal class RvInlineActions(
    val add: () -> Unit = {},
    val close: () -> Unit = {},
    val edit: (String) -> Unit = {},
    val paste: () -> Unit = {},
    val confirmAdd: () -> Unit = {},
    val openNode: (String) -> Unit = {},
    val delete: (String?) -> Unit = {},
    val confirmDelete: (String) -> Unit = {},
    val viewGroups: () -> Unit = {},
    val pick: (String) -> Unit = {},
    val retryGroups: () -> Unit = {},
    val tab: (Boolean) -> Unit = {},
    val nameChain: (String) -> Unit = {},
    val hop: (String) -> Unit = {},
)

/**
 * The card under the subscriptions (decision 2026-11-25 23:52, panel s1125f-addnode-pages), once a node is added: the
 * 組態內 source, the link disc over its node count, then its nodes (a tap, the info mark or the menu's 詳情 opens the
 * node's page, 節點's `NodeKey` route, which reads the same catalog; a long press opens the node menu, with 刪除節點).
 * Nodes are added from the page's 新增 (owner, 2026-11-26 21:58), so the card has no 新增節點 row and no card stands
 * before the first node.
 */
@Composable
internal fun RvInlineCard(nodes: List<RvNode>, actions: RvInlineActions) {
    // The page's list takes the card away with its last node; meanwhile it keeps drawing that node. A plain holder, since
    // only a new list of nodes changes it.
    val last = remember { arrayOf(nodes) }
    if (nodes.isNotEmpty()) last[0] = nodes
    val shown = last[0]
    if (shown.isEmpty()) return
    RvCard {
        RvRow({ RvIconDisc(R.drawable.rv_sym_link) }, stringResource(R.string.rv_inline_source), pluralStringResource(R.plurals.rv_nodes_nodes, shown.size, shown.size))
        // A node added or deleted comes or goes as a row, by its id; the others keep their rows.
        RvItems(shown, { it.id }) { node ->
            RvNodePickRow(node, stringResource(node.place.label), current = false, order = shown.indexOf(node), onPick = actions.openNode, onDetail = actions.openNode, pickInMenu = false)
        }
    }
}

/**
 * 新增節點's sheet (panel s1125f-addnode-sheet), the library's confirm sheet: what to paste, the clipboard's row while the
 * field is empty and the clipboard may hold a link, the link field (up to [LINK_LINES] lines that wrap, then it scrolls
 * inside; one link per line) with what it will add or why it cannot; once it can add, 加入群組, honk's groups to check
 * for the new nodes; then 新增 and 取消. 新增 waits for an add already sent. The 鏈式節點 tab asks for the chain's name and
 * its hops, picked in order from [hopNodes] ([ChainHops]).
 */
@Composable
internal fun RvAddNodeSheet(sheet: RvAddNodeSheet?, actions: RvInlineActions, readFailure: RvNotice? = null, hopNodes: List<RvNode> = emptyList()) {
    // The sheet keeps drawing its last form while it falls, the chain's or the link's; visible reads [sheet] itself. A
    // plain holder, since only a new form changes it.
    val last = remember { arrayOfNulls<RvAddNodeSheet>(1) }
    if (sheet != null) last[0] = sheet
    val form = sheet ?: last[0]
    val title = stringResource(R.string.rv_addnode)
    val check = form?.check ?: RvAddNodeCheck.None
    val chain = form?.chain == true
    val groupsError = form?.groupsError?.let { code -> RvNotice(RvNoticeKind.Error, stringResource(R.string.rv_group_read_failed), stringResource(code.messageRes()), stringResource(R.string.rv_retry), actions.retryGroups) }
    RvConfirmSheet(
        visible = sheet != null,
        title = title,
        body = stringResource(if (chain) R.string.rv_addnode_chain_help else R.string.rv_addnode_help),
        confirm = stringResource(R.string.rv_add_import),
        dismiss = stringResource(R.string.rv_cancel),
        onConfirm = actions.confirmAdd,
        onDismiss = actions.close,
        confirmEnabled = (if (chain) form.chainReady else check.addable) && form?.adding != true,
        extra = {
            RvSegmented(listOf(stringResource(R.string.rv_sub_link), stringResource(R.string.rv_node_chain)), if (chain) 1 else 0, { actions.tab(it == 1) })
            if (chain) {
                ChainHops(form, hopNodes, actions)
                SheetBanner(readFailure)
                if (form.chainReady && form.groups.isNotEmpty()) GroupPicks(form, actions.pick)
                return@RvConfirmSheet
            }
            // As 新增訂閱's form: the clipboard's row, then the field a little below it.
            if (form?.clipboard == true && form.text.isEmpty()) {
                RvCard { RvRow({ RvIconDisc(R.drawable.rv_sym_content_paste) }, stringResource(R.string.rv_add_clipboard), null, onClick = actions.paste) }
            }
            // An error can come after the user scrolled down to 加入群組 and tapped 新增 (honk refused the add): the
            // field and its message are brought into view whenever one appears.
            val message = error(check)
            val reveal = remember { BringIntoViewRequester() }
            LaunchedEffect(message) { if (message != null) reveal.bringIntoView() }
            Column(Modifier.padding(top = RvSpace.tight)) {
                RvTextField(
                    form?.text.orEmpty(),
                    actions.edit,
                    stringResource(R.string.rv_addnode_link),
                    Modifier.bringIntoViewRequester(reveal),
                    placeholder = RV_NODE_LINK_PLACEHOLDER,
                    supporting = supporting(check),
                    error = message,
                    enabled = form?.adding != true,
                    keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    lines = LINK_LINES,
                )
            }
            // honk-gap:node-link-preview
            RvCard {
                RvStatRow(stringResource(R.string.rv_addnode_preview_name), RV_NO_VALUE)
                RvStatRow(stringResource(R.string.rv_addnode_preview_count), RV_NO_VALUE)
                RvStatRow(stringResource(R.string.rv_addnode_preview_skipped), RV_NO_VALUE)
                RvStatRow(stringResource(R.string.rv_addnode_preview_error), RV_NO_VALUE)
            }
            SheetBanner(readFailure)
            SheetBanner(groupsError)
            if (check.addable && form != null && form.groups.isNotEmpty()) GroupPicks(form, actions.pick)
        },
    )
}

/**
 * A banner in the sheet on the sheet's own edges: it comes and goes as a page's banner does ([RvBannerSlot]'s row), so
 * what follows moves instead of jumping.
 */
@Composable
private fun SheetBanner(notice: RvNotice?) {
    RvItems(listOfNotNull(notice), { SHEET_BANNER }) { RvBanner(it) }
}

/** [SheetBanner]'s one row. */
private val SHEET_BANNER = Any()

/**
 * 加入群組: a check row for each of honk's groups, by its name. A group that takes every node is checked and held, saying
 * so; one no writable file holds is held, saying why.
 */
@Composable
private fun GroupPicks(sheet: RvAddNodeSheet, pick: (String) -> Unit) {
    Column(Modifier.padding(top = RvSpace.gutter)) {
        // On the line 節點連結 starts on, the card's text (owner, q-group-heading 2026-11-26).
        Box(Modifier.padding(horizontal = RvSpace.rowPadding)) { RvCaption(stringResource(R.string.rv_addnode_groups)) }
        Spacer(Modifier.height(RvSpace.tight))
        RvCard {
            sheet.groups.forEach { group ->
                val line = when {
                    group.every -> stringResource(R.string.rv_addnode_group_every)
                    !group.writable -> stringResource(R.string.rv_addnode_group_readonly)
                    else -> null
                }
                RvCheckRow(
                    { RvIconDisc(R.drawable.rv_sym_account_tree) },
                    group.name,
                    line,
                    group.every || group.chosen,
                    { pick(group.name) },
                    enabled = group.enabled && !sheet.adding,
                    titleKeepWords = false,
                )
            }
        }
    }
}

/**
 * 鏈式節點's form: the chain's name, then [hopNodes] as the node picker's rows; a tap makes a node the next hop (its line
 * says which, entry first) or no longer one. Past the last hop honk takes, the other rows take no tap.
 */
@Composable
private fun ChainHops(sheet: RvAddNodeSheet, hopNodes: List<RvNode>, actions: RvInlineActions) {
    Column(Modifier.padding(top = RvSpace.tight)) {
        RvTextField(
            sheet.name,
            actions.nameChain,
            stringResource(R.string.rv_sub_name),
            error = when {
                sheet.nameTaken -> stringResource(R.string.rv_node_name_taken)
                !sheet.nameFits -> stringResource(R.string.rv_sub_name_invalid)
                else -> error(sheet.check)
            },
            enabled = !sheet.adding,
        )
    }
    if (hopNodes.isEmpty()) return
    // The picker's rows with no menu; once every hop is chosen only a chosen one takes a tap.
    val full = sheet.hops.size >= CHAIN_HOPS.last
    CompositionLocalProvider(LocalRvRowActions provides RvRowActions(carried = if (full) sheet.hops.toSet() else null)) {
        RvCard(Modifier.padding(top = RvSpace.gutter)) {
            hopNodes.forEachIndexed { order, node ->
                val at = sheet.hops.indexOf(node.id)
                RvNodePickRow(
                    node,
                    stringResource(node.place.label),
                    current = at >= 0,
                    order = order,
                    onPick = actions.hop,
                    onDetail = actions.hop,
                    lead = if (at >= 0) stringResource(R.string.rv_node_hop, at + 1) else null,
                )
            }
        }
    }
}

/** What the field says under it while the paste can be added: the one node's name, or the count and the lines skipped. */
@Composable
private fun supporting(check: RvAddNodeCheck): String? = when (check) {
    is RvAddNodeCheck.One -> stringResource(R.string.rv_addnode_as, check.name)
    is RvAddNodeCheck.Many -> sentences(listOf(pluralStringResource(R.plurals.rv_addnode_count, check.count, check.count)) + skippedLines(check.skipped))
    else -> null
}

/** Why nothing can be added: no line is a share link (doona web's `nodes.linkInvalid`), the lines honk refused, or its error. */
@Composable
private fun error(check: RvAddNodeCheck): String? = when (check) {
    is RvAddNodeCheck.Refused ->
        if (check.skipped.duplicate.isEmpty() && check.skipped.other.isEmpty() && check.skipped.unread == 0) stringResource(R.string.rv_addnode_invalid) else sentences(skippedLines(check.skipped))

    is RvAddNodeCheck.Failed -> stringResource(check.code.messageRes())

    else -> null
}

@Composable
private fun skippedLines(skipped: RvSkipped): List<String> = listOfNotNull(
    lines(R.plurals.rv_addnode_skip_link, skipped.notLink),
    lines(R.plurals.rv_addnode_skip_duplicate, skipped.duplicate),
    lines(R.plurals.rv_addnode_skip_other, skipped.other),
    if (skipped.unread == 0) null else pluralStringResource(R.plurals.rv_addnode_skip_unread, skipped.unread, skipped.unread, ADD_NODE_LINES),
)

@Composable
private fun lines(id: Int, lines: List<Int>): String? = if (lines.isEmpty()) null else pluralStringResource(id, lines.size, lines.size, listed(lines.map(Int::toString)))

/** [parts] as a list in a sentence: `日本、新加坡 與 AI`, `Japan, Singapore and AI`. */
@Composable
private fun listed(parts: List<String>): String {
    val sep = stringResource(R.string.rv_list_sep)
    return if (parts.size < 2) parts.joinToString() else stringResource(R.string.rv_list_last, parts.dropLast(1).joinToString(sep), parts.last())
}

/** Sentences one after another: Chinese sentences end in a full-width stop, which carries its own space; others take a space. */
@Composable
private fun sentences(parts: List<String>): String = parts.joinToString(if (LocalConfiguration.current.locales[0].language == "zh") "" else " ")

/**
 * After an add: how many nodes it added and which groups took them, by honk's names, with 查看策略群組; Info when every
 * line was added, an error that also counts the lines it did not add when some were not, as an action that partly failed
 * (the sheet said why before 新增; the reason keeps to the groups, so it stays within the banner's lines at 2.0×). When
 * the groups chosen in 加入群組 could not take the nodes, an error whose reason is why.
 */
@Composable
internal fun rvAddedBanner(added: RvAddedNodes, onViewGroups: () -> Unit): RvNotice {
    val skipped = added.skipped.count + added.skipped.unread
    val reason = listOfNotNull(
        added.failed?.let { stringResource(it.messageRes()) },
        if (added.unconfirmed.isNotEmpty()) stringResource(R.string.rv_membership_unknown) else added.groups.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.rv_addnode_joined, listed(it)) },
    ).joinToString("\n").ifEmpty { null }
    return RvNotice(
        if (skipped == 0 && added.failed == null && added.unconfirmed.isEmpty()) RvNoticeKind.Info else RvNoticeKind.Error,
        if (skipped == 0) {
            pluralStringResource(R.plurals.rv_addnode_added, added.count, added.count)
        } else {
            pluralStringResource(R.plurals.rv_addnode_added_partial, added.count, added.count, skipped)
        },
        reason,
        stringResource(if (added.unconfirmed.isEmpty()) R.string.rv_addnode_view_groups else R.string.rv_retry),
        onViewGroups,
        reasonKeepWords = false,
    )
}

/**
 * The banner of a node honk would not delete, an error: why (its error's text), and 重試 deletes it again; a node still
 * in use names who uses it when it can, and 檢視策略群組 opens the groups instead, as deleting again cannot help.
 */
@Composable
internal fun rvNodeDeleteFailedBanner(failed: RvNodeDeleteFailed, onRetry: () -> Unit, onViewGroups: () -> Unit): RvNotice {
    val inUse = failed.code == ErrorCode.InUse
    return RvNotice(
        RvNoticeKind.Error,
        stringResource(R.string.rv_sub_delete_failed_title, failed.name),
        if (failed.users.isEmpty()) stringResource(failed.code.messageRes()) else stringResource(R.string.rv_reason_in_use_by, failed.users.joinToString(" / ")),
        stringResource(if (inUse) R.string.rv_addnode_view_groups else R.string.rv_retry),
        if (inUse) onViewGroups else onRetry,
        titleKeepWords = false,
    )
}

/** 刪除節點's question, the confirm sheet a subscription's delete asks in. */
@Composable
internal fun RvNodeDeleteSheet(node: RvNode?, actions: RvInlineActions) = RvConfirmSheet(
    visible = node != null,
    title = stringResource(R.string.rv_sub_delete_title, node?.name.orEmpty()),
    body = stringResource(R.string.rv_node_delete_body),
    confirm = stringResource(R.string.rv_menu_delete),
    dismiss = stringResource(R.string.rv_cancel),
    onConfirm = { node?.let { actions.confirmDelete(it.id) } },
    onDismiss = { actions.delete(null) },
    titleKeepWords = false,
)

/** The link field's lines before it scrolls. */
private const val LINK_LINES = 4
