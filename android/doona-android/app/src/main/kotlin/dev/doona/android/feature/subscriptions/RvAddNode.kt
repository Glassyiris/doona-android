package dev.doona.android.feature.subscriptions

import android.content.ClipboardManager
import androidx.annotation.StringRes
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RV_NODE_LINK_PLACEHOLDER
import dev.doona.android.designsystem.rv.RV_NO_VALUE
import dev.doona.android.designsystem.rv.RvBanner
import dev.doona.android.designsystem.rv.RvCard
import dev.doona.android.designsystem.rv.RvCardHeader
import dev.doona.android.designsystem.rv.RvCheckRow
import dev.doona.android.designsystem.rv.RvConfirmSheet
import dev.doona.android.designsystem.rv.RvFieldInputOptions
import dev.doona.android.designsystem.rv.RvFieldLabelRow
import dev.doona.android.designsystem.rv.RvIconDisc
import dev.doona.android.designsystem.rv.RvItems
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvNoticeKind
import dev.doona.android.designsystem.rv.RvRow
import dev.doona.android.designsystem.rv.RvSegmented
import dev.doona.android.designsystem.rv.RvSpace
import dev.doona.android.designsystem.rv.RvStatRow
import dev.doona.android.designsystem.rv.RvTextAction
import dev.doona.android.designsystem.rv.RvTextField
import dev.doona.android.designsystem.rv.rememberRvLast
import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.messageRes
import dev.doona.android.feature.model.RvNode
import dev.doona.android.feature.model.RvNodeSort
import dev.doona.android.feature.nodes.ui.LocalRvRowActions
import dev.doona.android.feature.nodes.ui.RvNodePickRow
import dev.doona.android.feature.nodes.ui.RvNodeRow
import dev.doona.android.feature.nodes.ui.RvRowActions
import dev.doona.android.feature.readMessageRes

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
    val openSettings: () -> Unit = {},
    val dismissScan: () -> Unit = {},
    val clipboardChanged: () -> Unit = {},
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
    // The page's list takes the card away with its last node; meanwhile it keeps drawing that node.
    val shown = rememberRvLast(nodes, nodes.isNotEmpty())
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
 * 新增節點's sheet (owner's pick, sample d of 2026-12-07), the library's confirm sheet: one line of help and the 連結 or
 * 鏈式節點 switch pinned in its head, then a banner when 掃描 gave nothing or honk could not add. The link tab's field has
 * its label's line to itself, with 掃描 ([onScan]; none without a camera) and 貼上 at its end (貼上 while the clipboard
 * may hold text, adding it on lines of its own); it grows with its links, one a line, and says under it how many it will
 * add or why it cannot. Once it can add, 加入群組, honk's groups to check for the new nodes; then 新增 and 取消. 新增 waits
 * for an add already sent. The 鏈式節點 tab asks for the chain's name and its hops, picked in order from [hopNodes]
 * ([ChainHops]).
 */
@Composable
internal fun RvAddNodeSheet(sheet: RvAddNodeSheet?, actions: RvInlineActions, readFailure: RvNotice? = null, hopNodes: List<RvNode> = emptyList(), onScan: (() -> Unit)? = null) {
    // The sheet keeps drawing its last form while it falls, the chain's or the link's; visible reads [sheet] itself.
    val form = rememberRvLast(sheet)
    val title = stringResource(R.string.rv_addnode)
    val check = form?.check ?: RvAddNodeCheck.None
    val chain = form?.chain == true
    // 新增 on a chain with no name asks for it in the name's field, brought back into view.
    var nameAsked by remember(sheet != null) { mutableStateOf(false) }
    val nameFocus = remember { FocusRequester() }
    val unnamed = chain && form.name.isBlank()
    val groupsError = form?.groupsError?.let { code -> RvNotice(RvNoticeKind.Error, stringResource(R.string.rv_group_read_failed), stringResource(code.readMessageRes()), stringResource(R.string.rv_retry), actions.retryGroups) }
    RvConfirmSheet(
        visible = sheet != null,
        title = title,
        body = stringResource(if (chain) R.string.rv_addnode_chain_help else R.string.rv_addnode_help),
        confirm = stringResource(R.string.rv_add_import),
        dismiss = stringResource(R.string.rv_cancel),
        onConfirm = {
            if (unnamed) {
                nameAsked = true
                nameFocus.requestFocus()
            } else {
                actions.confirmAdd()
            }
        },
        onDismiss = actions.close,
        confirmEnabled = (if (chain) unnamed || form.chainReady else check.addable) && form?.adding != true,
        control = { RvSegmented(listOf(stringResource(R.string.rv_sub_link), stringResource(R.string.rv_node_chain)), if (chain) 1 else 0, { actions.tab(it == 1) }) },
        pinBody = true,
        actionFirst = !chain,
        pinActions = chain,
        hint = if (chain) chainHint(form) else null,
        extra = { AddNodeSheetBody(form, check, actions, readFailure, groupsError, hopNodes, nameAsked, nameFocus, onScan) },
    )
}

@Composable
private fun AddNodeSheetBody(
    form: RvAddNodeSheet?,
    check: RvAddNodeCheck,
    actions: RvInlineActions,
    readFailure: RvNotice?,
    groupsError: RvNotice?,
    hopNodes: List<RvNode>,
    nameAsked: Boolean,
    nameFocus: FocusRequester,
    onScan: (() -> Unit)?,
) {
    val chain = form?.chain == true
    WatchClipboard(actions.clipboardChanged)
    TopBanner(form, actions)
    if (form != null && form.chain) ChainHops(form, hopNodes, actions, nameAsked, nameFocus) else LinkField(form, actions, onScan)
    SheetBanner(readFailure)
    SheetBanner(groupsError)
    if (form != null && form.groups.isNotEmpty() && if (chain) form.chainReady else check.addable) GroupPicks(form, actions.pick)
    if (!chain) form?.takeIf { it.text.isNotBlank() }?.let { LinkPreview(it.preview) }
}

/**
 * Calls [onChange] when the clipboard changes while the sheet is up, which resumes nothing, and when the sheet's window
 * gets the focus back: Android tells only a focused app of a change.
 */
@Composable
private fun WatchClipboard(onChange: () -> Unit) {
    // The application's manager, as [AndroidClipboardLinks] reads it.
    val context = LocalContext.current.applicationContext
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focused) { if (focused) onChange() }
    DisposableEffect(context, onChange) {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        val listener = ClipboardManager.OnPrimaryClipChangedListener { onChange() }
        clipboard.addPrimaryClipChangedListener(listener)
        onDispose { clipboard.removePrimaryClipChangedListener(listener) }
    }
}

/** What honk would make of the links, at the sheet's end once something is in the field. */
@Composable
private fun LinkPreview(preview: RvLinkPreview?) {
    // honk's codes are fixed words; one doona has no text for shows as it is.
    val reason = preview?.code?.let { code -> previewReason(code)?.let { stringResource(it) } ?: code }
    val field = preview?.field
    val detail = when {
        reason != null && field != null -> "$reason ($field)"
        reason != null -> reason
        else -> field.orEmpty()
    }
    val error = preview?.line?.let { stringResource(R.string.rv_addnode_preview_line, it, detail) }
    RvCard(Modifier.padding(top = RvSpace.cardGap)) {
        RvStatRow(stringResource(R.string.rv_addnode_preview_name), preview?.name ?: RV_NO_VALUE, valueKeepWords = false)
        RvStatRow(stringResource(R.string.rv_addnode_preview_count), preview?.importable?.toString() ?: RV_NO_VALUE)
        RvStatRow(stringResource(R.string.rv_addnode_preview_skipped), preview?.skipped?.toString() ?: RV_NO_VALUE)
        RvStatRow(stringResource(R.string.rv_addnode_preview_error), error ?: RV_NO_VALUE, valueKeepWords = false)
    }
}

/** Why honk cannot read a line, for the `code` its preview gives it; null for another code. */
@StringRes
internal fun previewReason(code: String): Int? = when (code) {
    "config-parse" -> R.string.rv_addnode_preview_link
    "unknown-protocol" -> R.string.rv_addnode_preview_scheme
    "invalid-config-value" -> R.string.error_invalid_argument
    "removed-vless-mode" -> R.string.rv_addnode_preview_vless_mode
    "unsupported-vless-parameter" -> R.string.rv_addnode_preview_vless_unsupported
    "duplicate-vless-parameter" -> R.string.rv_addnode_preview_vless_duplicate
    "unsupported-wireguard-peers" -> R.string.rv_addnode_preview_wireguard_peers
    else -> null
}

/**
 * The banner under the switch: why the last 掃描 gave nothing, else honk's error that stopped the add, with 重試. An add's
 * error can come after the user scrolled down to 加入群組 and tapped 新增, so the banner is brought into view when it
 * appears.
 */
@Composable
private fun TopBanner(form: RvAddNodeSheet?, actions: RvInlineActions) {
    val failed = (form?.check as? RvAddNodeCheck.Failed)?.let { RvNotice(RvNoticeKind.Error, stringResource(it.code.messageRes()), null, stringResource(R.string.rv_retry), actions.confirmAdd) }
    val notice = form?.scanProblem?.let { scanNotice(it, actions.openSettings, actions.dismissScan) } ?: failed
    val reveal = remember { BringIntoViewRequester() }
    LaunchedEffect(notice?.title) { if (notice != null) reveal.bringIntoView() }
    Column(Modifier.bringIntoViewRequester(reveal)) {
        RvItems(listOfNotNull(notice), { SHEET_BANNER }) { Box(Modifier.padding(bottom = RvSpace.cardGap)) { RvBanner(it) } }
    }
}

/** The link tab's field under its label's line, with 掃描 and 貼上 at that line's end. */
@Composable
private fun LinkField(form: RvAddNodeSheet?, actions: RvInlineActions, onScan: (() -> Unit)?) {
    val idle = form?.adding != true
    val label = stringResource(R.string.rv_addnode_link)
    val message = error(form?.check ?: RvAddNodeCheck.None)
    // honk can refuse every line after the user scrolled down and tapped 新增: the field and why are brought into view.
    val reveal = remember { BringIntoViewRequester() }
    LaunchedEffect(message) { if (message != null) reveal.bringIntoView() }
    RvFieldLabelRow(label) {
        onScan?.let { RvTextAction(R.drawable.rv_sym_qr_code_scanner, stringResource(R.string.rv_addnode_scan), it, enabled = idle) }
        RvTextAction(R.drawable.rv_sym_content_paste, stringResource(R.string.rv_addnode_paste), actions.paste, enabled = idle && form?.clipboard == true)
    }
    Spacer(Modifier.height(RvSpace.noteGap))
    RvTextField(
        value = form?.text.orEmpty(),
        onValueChange = actions.edit,
        label = null,
        modifier = Modifier.bringIntoViewRequester(reveal),
        name = label,
        placeholder = RV_NODE_LINK_PLACEHOLDER,
        supporting = supporting(form?.check ?: RvAddNodeCheck.None),
        error = message,
        input = RvFieldInputOptions(
            enabled = idle,
            keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri),
            lines = LINK_LINES,
            sensitive = true,
        ),
    )
}

/**
 * A banner in the sheet on the sheet's own edges, a card's gap under what precedes it: it comes and goes as a page's banner does ([RvBannerSlot]'s row), so
 * what follows moves instead of jumping.
 */
@Composable
private fun SheetBanner(notice: RvNotice?) {
    RvItems(listOfNotNull(notice), { SHEET_BANNER }) { Box(Modifier.padding(top = RvSpace.cardGap)) { RvBanner(it) } }
}

/** [SheetBanner]'s one row. */
private val SHEET_BANNER = Any()

/**
 * 加入群組: a check row for each of honk's groups, by its name. A group that takes every node is checked and held, saying
 * so; one no writable file holds is held, saying why.
 */
@Composable
private fun GroupPicks(sheet: RvAddNodeSheet, pick: (String) -> Unit) {
    RvCard(Modifier.padding(top = RvSpace.cardGap)) {
        RvCardHeader(stringResource(R.string.rv_addnode_groups))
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

/** What a named chain still lacks, as 新增's hint: its hops; a missing name is the name field's own placeholder. */
@Composable
private fun chainHint(form: RvAddNodeSheet): String? =
    if (form.name.isNotBlank() && form.hops.size !in CHAIN_HOPS) stringResource(R.string.rv_addnode_chain_help) else null

/**
 * 鏈式節點's form: the chain's name, then [hopNodes] as 節點's rows; a tap makes a node the next hop (its line says which,
 * entry first) or no longer one. Past the last hop honk takes, the other rows take no tap.
 */
@Composable
private fun ChainHops(sheet: RvAddNodeSheet, hopNodes: List<RvNode>, actions: RvInlineActions, nameAsked: Boolean, nameFocus: FocusRequester) {
    val needsName = stringResource(R.string.rv_addnode_chain_needs_name)
    val missing = nameAsked && sheet.name.isBlank()
    RvTextField(
        value = sheet.name,
        onValueChange = actions.nameChain,
        label = stringResource(R.string.rv_sub_name),
        modifier = Modifier.focusRequester(nameFocus),
        placeholder = needsName.takeUnless { missing },
        error = when {
            sheet.nameTaken -> stringResource(R.string.rv_node_name_taken)
            !sheet.nameFits -> stringResource(R.string.rv_sub_name_invalid)
            missing -> needsName
            else -> error(sheet.check)
        },
        input = RvFieldInputOptions(enabled = !sheet.adding),
    )
    if (hopNodes.isEmpty()) return
    // 節點's rows with no menu; once every hop is chosen only a chosen one takes a tap.
    val full = sheet.hops.size >= CHAIN_HOPS.last
    CompositionLocalProvider(LocalRvRowActions provides RvRowActions(carried = if (full) sheet.hops.toSet() else null)) {
        RvCard(Modifier.padding(top = RvSpace.cardGap)) {
            hopNodes.forEachIndexed { order, node ->
                val at = sheet.hops.indexOf(node.id)
                RvNodeRow(
                    node,
                    current = at >= 0,
                    sort = RvNodeSort.Latency,
                    lead = if (at >= 0) stringResource(R.string.rv_node_hop, at + 1) else null,
                    order = order,
                    onDetail = null,
                    onPick = actions.hop,
                )
            }
        }
    }
}

/**
 * What the field says under it while the paste can be added: how many nodes, with how many lines it cannot read; then a
 * line saying which names are duplicated and how many lines are past the cap.
 */
@Composable
private fun supporting(check: RvAddNodeCheck): String? {
    val (nodes, skipped) = addNodeTally(check) ?: return null
    val counted = pluralStringResource(R.plurals.rv_nodes_nodes, nodes, nodes)
    val unreadable = skipped.notLink.size
    val count = if (unreadable == 0) counted else pluralStringResource(R.plurals.rv_addnode_count_unreadable, unreadable, counted, unreadable)
    val rest = skippedLines(skipped.copy(notLink = emptyList()))
    return if (rest.isEmpty()) count else count + "\n" + sentences(rest)
}

/** Why nothing can be added: no line is a share link (doona web's `nodes.linkInvalid`), or the lines honk refused. */
@Composable
private fun error(check: RvAddNodeCheck): String? = when (check) {
    is RvAddNodeCheck.Refused ->
        if (check.skipped.duplicate.isEmpty() && check.skipped.other.isEmpty() && check.skipped.unread == 0) stringResource(R.string.rv_addnode_invalid) else sentences(skippedLines(check.skipped))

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
        if (failed.users.isEmpty()) stringResource(failed.code.messageRes()) else stringResource(R.string.rv_reason_in_use_by, listed(failed.users)),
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

/** The link field grows to this many lines before it scrolls: a whole batch at once would be too tall to lay out. */
private const val LINK_LINES = 100
