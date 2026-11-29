package dev.doona.android.feature.nodes.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntSize
import dev.doona.android.R
import dev.doona.android.designsystem.rv.LocalRvUpdating
import dev.doona.android.designsystem.rv.RV_NO_VALUE
import dev.doona.android.designsystem.rv.Rv
import dev.doona.android.designsystem.rv.RvAlpha
import dev.doona.android.designsystem.rv.RvCard
import dev.doona.android.designsystem.rv.RvConfirmSheet
import dev.doona.android.designsystem.rv.RvEndMark
import dev.doona.android.designsystem.rv.RvFoldRow
import dev.doona.android.designsystem.rv.RvGutter
import dev.doona.android.designsystem.rv.RvLatencyChange
import dev.doona.android.designsystem.rv.RvMenuAnchor
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.designsystem.rv.RvNodesSize
import dev.doona.android.designsystem.rv.RvRow
import dev.doona.android.designsystem.rv.RvRowEnd
import dev.doona.android.designsystem.rv.RvSkeletonCard
import dev.doona.android.designsystem.rv.RvSkeletonEnd
import dev.doona.android.designsystem.rv.RvSkeletonRow
import dev.doona.android.designsystem.rv.RvSkeletonText
import dev.doona.android.designsystem.rv.RvSpace
import dev.doona.android.designsystem.rv.rememberRvFormat
import dev.doona.android.designsystem.rv.rvMoves
import dev.doona.android.designsystem.rv.rvSharedFlag
import dev.doona.android.designsystem.rv.rvSkeletonRowsToFill
import dev.doona.android.feature.model.RV_INLINE
import dev.doona.android.feature.model.RvNode
import dev.doona.android.feature.model.RvSubscription
import dev.doona.android.feature.nodes.RvScoreMarks
import kotlinx.coroutines.flow.first

/**
 * One subscription, or with no [sub] the nodes added by hand (組態內): its 訂閱 row, then its nodes. The row opens and closes the group (always open while searching); the
 * group folds away when none of its nodes match. The pieces of the node picker and of a policy group's page, which lists
 * its nodes the same way: the group starts open unless [initiallyOpen] is false. A page that marks its rows its own way
 * (a name's emoji drawn as our icons, the network a node is chosen on) draws them with [row] in place of [RvNodePickRow].
 * A null [sub] is the section of the nodes of no subscription, 組態內, headed by [RvInlineFold]. Besides [currentId], the
 * nodes in [alsoCurrent] are checked too (the main group's UDP node while its networks are apart).
 */
@Composable
internal fun RvNodeSection(
    sub: RvSubscription?,
    members: List<RvNode>,
    matching: Set<String>,
    labels: Map<String, String>,
    currentId: String,
    searching: Boolean,
    onPick: (String) -> Unit,
    onDetail: (String) -> Unit,
    rows: RvRowsComposed,
    nowEpochMs: Long,
    modifier: Modifier,
    initiallyOpen: Boolean = true,
    row: (@Composable (node: RvNode, label: String, current: Boolean, order: Int) -> Unit)? = null,
    alsoCurrent: Set<String> = emptySet(),
    score: RvScoreMarks? = null,
) {
    // Read here, so that as more rows are composed this group composes again, not the picker.
    val limit = rows.composed() - rows.first
    if (limit <= 0) return
    val motion = Rv.motion
    var open by rememberSaveable(sub?.id ?: RV_INLINE) { mutableStateOf(initiallyOpen) }
    val fold = motion.tween<Float>(RvMotion.MOVE_MS)
    val size = motion.tween<IntSize>(RvMotion.MOVE_MS)
    // A new test or order moves the rows that stay to their new places; a fold above a row moves it smoothly already.
    val ids = members.map { it.id }
    val before = remember { arrayOf(ids) }
    val reordered = ids.filter { it in before[0] } != before[0].filter { it in ids }
    before[0] = ids
    AnimatedVisibility(members.any { it.id in matching }, modifier, enter = fadeIn(fold) + expandVertically(size), exit = fadeOut(fold) + shrinkVertically(size)) {
        Column(Modifier.padding(horizontal = RvSpace.gutter)) {
            RvCard {
                if (sub != null) {
                    RvSubscriptionFold(sub, open || searching, enabled = !searching, nowEpochMs) { open = !open }
                } else {
                    RvInlineFold(members.size, open || searching, enabled = !searching) { open = !open }
                }
                AnimatedVisibility(open || searching, enter = expandVertically(size), exit = shrinkVertically(size)) {
                    Column {
                        members.forEachIndexed { order, node ->
                            // The group's 訂閱 row is its first row.
                            if (1 + order >= limit) return@forEachIndexed
                            key(node.id) {
                                AnimatedVisibility(node.id in matching, Modifier.rvMoves(reordered), enter = fadeIn(fold) + expandVertically(size), exit = fadeOut(fold) + shrinkVertically(size)) {
                                    val label = labels.getValue(node.id)
                                    val current = node.id == currentId || node.id in alsoCurrent
                                    if (row != null) row(node, label, current, order) else RvNodePickRow(node, label, current, order, onPick, onDetail, lead = score?.mark(node.id))
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(RvSpace.cardGap))
        }
    }
}

/**
 * The 組態內 section's head row: the link disc, 組態內 over how many nodes it holds, and the chevron; no menu, as there is
 * no feed to update or delete.
 */
@Composable
internal fun RvInlineFold(count: Int, open: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    RvFoldRow(R.drawable.rv_sym_link, stringResource(R.string.rv_nodes_inline), pluralStringResource(R.plurals.rv_nodes_nodes, count, count), "", open, enabled, onToggle)
}

/**
 * 活動's 訂閱 row for [sub] (use, quota, end date, what is left), with a chevron that turns down while [open]; a long
 * press opens its menu (更新, 刪除, which asks first in [RvConfirmSheet]), and an update in progress shows a busy bar
 * where what is left would be.
 */
@Composable
internal fun RvSubscriptionFold(sub: RvSubscription, open: Boolean, enabled: Boolean, nowEpochMs: Long, onToggle: () -> Unit) {
    val format = rememberRvFormat()
    val total = format.bytes(sub.totalBytes)
    val used = if (sub.usedBytes == null && sub.totalBytes == null) RV_NO_VALUE else stringResource(R.string.rv_subs_used, format.usedOf(sub.usedBytes, total), total.unbroken())
    val updating = sub.id in LocalRvUpdating.current
    var deleting by remember { mutableStateOf(false) }
    RvMenuAnchor(rvSubscriptionMenu(sub) { deleting = true }) { menu, actions ->
        RvFoldRow(
            R.drawable.rv_sym_rss_feed,
            sub.name,
            stringResource(R.string.rv_subscription_usage, used, sub.expiresAtEpochMs?.let { format.expiry(it, nowEpochMs) } ?: RV_NO_VALUE),
            format.bytes(sub.leftBytes).toString(),
            open,
            enabled,
            onToggle,
            actions,
            menu,
            busy = updating,
        )
    }
    val delete = LocalRvRowActions.current.deleteSubscription
    RvConfirmSheet(
        visible = deleting,
        title = stringResource(R.string.rv_sub_delete_title, sub.name),
        body = pluralStringResource(R.plurals.rv_sub_delete_body, sub.nodes, sub.nodes),
        confirm = stringResource(R.string.rv_menu_delete),
        dismiss = stringResource(R.string.rv_cancel),
        onConfirm = {
            deleting = false
            delete?.invoke(sub.id)
        },
        onDismiss = { deleting = false },
        titleKeepWords = false,
    )
}

/**
 * The node lists before the catalog is read (the pickers' and the main node's page's `loading`), as after process death:
 * a section's card, its 訂閱 row's skeleton over its nodes' rows' (latency over change, the info mark's room) to the
 * window's foot, so the list's place shows that nodes are coming, never the empty state.
 */
@Composable
internal fun RvNodeSectionSkeleton() {
    RvGutter {
        RvSkeletonCard {
            RvSkeletonRow(0, RvSkeletonText.Mixed, RvSkeletonEnd.Value, chevron = true, titleKeepWords = false)
            repeat(rvSkeletonRowsToFill()) { RvSkeletonRow(it + 1, RvSkeletonText.Mixed, RvSkeletonEnd.LatencyLines, titleKeepWords = false, infoMark = true) }
        }
    }
}

/**
 * 節點's row with an info mark at its end: a tap picks the node, the mark opens its page, and a long press opens its
 * menu (設為主節點, 測試延遲, 詳情, 複製分享連結), or its page where the sample offers no menus. A page may show the node
 * under another [title] (a name without its emoji), put [lead] before the line under it (the network a node is chosen on,
 * its Score mark) and draw its leading disc itself with [mark], told whether the node is chosen. With [pickInMenu] false
 * the menu leaves 設為主節點 out: a page where a tap opens the node rather than picking it (訂閱's 組態內 card).
 */
@Composable
internal fun RvNodePickRow(
    node: RvNode,
    label: String,
    current: Boolean,
    order: Int,
    onPick: (String) -> Unit,
    onDetail: (String) -> Unit,
    title: String = rvNodeTitle(node),
    lead: String? = null,
    mark: (@Composable (current: Boolean) -> Unit)? = null,
    pickInMenu: Boolean = true,
) {
    val inUse = stringResource(R.string.rv_nodes_in_use)
    // A node no member of the main group carries cannot be picked: its row is faded and is no button. Its long press,
    // its menu's TalkBack actions and its info mark stay.
    val canPick = !pickInMenu || LocalRvRowActions.current.canPick(node.id)
    // Each row is a layer of its own: a row composed after the others records itself, not the whole card again.
    RvMenuAnchor(rvNodeMenu(node, current, onPick.takeIf { pickInMenu }, onDetail), Modifier.graphicsLayer {}) { menu, actions ->
        val longPress = menu ?: { onDetail(node.id) }
        val fade = if (canPick) Modifier else Modifier.graphicsLayer { alpha = RvAlpha.DISABLED }.pointerInput(node.id) { detectTapGestures(onLongPress = { longPress() }) }
        RvRow(
            { if (mark != null) mark(current) else RvNodeDisc(node, RvNodesSize.rowFlag, Modifier.rvSharedFlag(node.id), current = current) },
            title,
            rvNodeLine(lead, node.protocol, label),
            fade.then(if (current) Modifier.semantics { stateDescription = inUse } else Modifier).then(actions),
            onClick = { onPick(node.id) }.takeIf { canPick },
            onLongClick = longPress,
            titleKeepWords = false,
        ) { RvNodeTrailing(node, order, onDetail) }
    }
}

/** The row's latency and change, then the info mark that opens the node's page, on the latency's line ([RvRowEnd]). */
@Composable
internal fun RvNodeTrailing(node: RvNode, order: Int, onDetail: (String) -> Unit) {
    val details = stringResource(R.string.rv_nodes_details_of, rvNodeTitle(node))
    RvRowEnd({ RvLatencyChange(node.latencyMs, node.changeMs, node.timedOut, order, node.id) }) {
        RvEndMark(R.drawable.rv_sym_info, details) { onDetail(node.id) }
    }
}

/** Whether [query] (trimmed) is in the node's name, short code, protocol or place [label], ignoring case. */
internal fun RvNode.matches(query: String, label: String): Boolean =
    query.isEmpty() || listOf(name, short, protocol, label).any { it.contains(query, ignoreCase = true) }

/** The picker's rows a group starts at ([first], its 訂閱 row) and how many of them are [composed] so far. */
internal class RvRowsComposed(val first: Int, val composed: () -> Int)
