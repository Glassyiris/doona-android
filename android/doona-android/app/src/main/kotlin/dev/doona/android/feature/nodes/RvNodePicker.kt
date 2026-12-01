package dev.doona.android.feature.nodes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.core.os.trace
import dev.doona.android.R
import dev.doona.android.designsystem.rv.LocalFrameInsets
import dev.doona.android.designsystem.rv.LocalRvShown
import dev.doona.android.designsystem.rv.Rv
import dev.doona.android.designsystem.rv.RvBackDisc
import dev.doona.android.designsystem.rv.RvBannerSlot
import dev.doona.android.designsystem.rv.RvBar
import dev.doona.android.designsystem.rv.RvCaption
import dev.doona.android.designsystem.rv.RvChrome
import dev.doona.android.designsystem.rv.RvEmptyCaption
import dev.doona.android.designsystem.rv.RvFilterChipRow
import dev.doona.android.designsystem.rv.RvFold
import dev.doona.android.designsystem.rv.RvFrames
import dev.doona.android.designsystem.rv.RvGutter
import dev.doona.android.designsystem.rv.RvLongPressTiming
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvPageHeader
import dev.doona.android.designsystem.rv.RvSearchField
import dev.doona.android.designsystem.rv.RvSize
import dev.doona.android.designsystem.rv.RvSkeletonFade
import dev.doona.android.designsystem.rv.RvSpace
import dev.doona.android.designsystem.rv.rememberRvGlass
import dev.doona.android.designsystem.rv.rvGlassSource
import dev.doona.android.designsystem.rv.rvPageArrived
import dev.doona.android.designsystem.rv.rvShade
import dev.doona.android.designsystem.rv.rvSharedSearch
import dev.doona.android.feature.model.RV_INLINE
import dev.doona.android.feature.model.RvNode
import dev.doona.android.feature.model.RvNodeSort
import dev.doona.android.feature.model.RvSubscription
import dev.doona.android.feature.model.rvSectionOrder
import dev.doona.android.feature.nodes.ui.RvApplyCard
import dev.doona.android.feature.nodes.ui.RvApplyTo
import dev.doona.android.feature.nodes.ui.RvNodeSection
import dev.doona.android.feature.nodes.ui.RvNodeSectionSkeleton
import dev.doona.android.feature.nodes.ui.RvRowsComposed
import dev.doona.android.feature.nodes.ui.inPicked
import dev.doona.android.feature.nodes.ui.matches
import dev.doona.android.feature.nodes.ui.rememberRvNodeTitles
import dev.doona.android.feature.nodes.ui.rvNodeChips
import dev.doona.android.feature.nodes.ui.rvPicked
import kotlinx.coroutines.flow.first

/** The picker's root, for tests. */
internal const val RV_PICKER = "rv-picker"

/**
 * The node picker 活動's pull-down opens (ARCH D30), built from the 節點 page's parts: the bar holds the back disc and the
 * search pill as a field; under the large title and its caption ([RvPageHeader]), one card per subscription, its 訂閱 row
 * (usage and end date, which opens and closes the group) over its nodes in 節點's rows, the [currentId] node's flag
 * checked. A tap on a node picks it ([onPick]: the caller switches and closes); a long press or the row's info mark
 * opens its page ([onDetail]). Typing filters by name, code, protocol or place; rows and groups that stop matching fold
 * away and come back. [stretch] moves the list down by that many pixels while a pull at its top would close the picker. As
 * the [searchPage] (brief rv-gestures G7) its field is the search pill's, and the keyboard comes up once the page has
 * arrived. The large title is [title], 節點 unless the caller opened the picker from a card that names it (規則's 主節點).
 * A [banner] (a failed action: a node switch) stands under the title and its caption, in [RvBannerSlot], and drops with
 * them. A group's picker passes its own [caption]; null leaves the line out. A
 * subscription's end date reads as of [nowEpochMs].
 * Under the caption, 節點's 訂閱 and 排序 chips ([rvNodeChips], decision 2026-11-25 19:25) pick one subscription's
 * section (or 組態內's) and order every section's rows; the nodes of no subscription close the list under 組態內, in
 * every order. While the main group's networks are apart ([apply] not null) 套用到 stands over the list (14:37) and a
 * pick goes to its network; the node of each network is checked ([currentId], [alsoCurrent]). The main group's member
 * groups ([memberGroups], the group page's card) stand over the sections, as on the group's page.
 */
@Composable
internal fun RvNodePicker(
    nodes: List<RvNode>,
    subscriptions: List<RvSubscription>,
    currentId: String,
    nowEpochMs: Long,
    onPick: (String) -> Unit,
    onDetail: (String) -> Unit,
    onClose: () -> Unit,
    stretch: () -> Float = { 0f },
    searchPage: Boolean = false,
    title: String = stringResource(R.string.rv_nodes_title),
    banner: RvNotice? = null,
    caption: String? = stringResource(R.string.rv_main_node_hint),
    alsoCurrent: Set<String> = emptySet(),
    score: RvScoreMarks? = null,
    apply: RvApplyTo? = null,
    onApply: (RvApplyTo) -> Unit = {},
    onAdd: () -> Unit = {},
    loading: Boolean = false,
    memberGroups: (@Composable () -> Unit)? = null,
    onAddNode: (() -> Unit)?,
) {
    val insets = LocalFrameInsets.current ?: WindowInsets.systemBars
    val focus = remember { FocusRequester() }
    val arrived = rvPageArrived()
    // A node picked becomes the main one: the pick is confirmed under the finger.
    val haptic = LocalHapticFeedback.current
    val pick: (String) -> Unit = {
        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
        onPick(it)
    }
    // The search page (G7): the keyboard comes up once the page has arrived, and the list's end follows it as it rises.
    LaunchedEffect(searchPage) {
        if (!searchPage) return@LaunchedEffect
        RvFrames.begin(SEARCH_GESTURE)
        snapshotFlow { arrived() }.first { it }
        RvFrames.end(SEARCH_GESTURE)
        // One frame later the field is placed and can take the focus.
        withFrameNanos {}
        trace(TRACE_FOCUS) { focus.requestFocus() }
    }
    val bottom = if (searchPage) insets.union(WindowInsets.ime) else insets
    val scroll = rememberScrollState()
    val glass = rememberRvGlass()
    var query by rememberSaveable { mutableStateOf("") }
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    val picked = rvPicked(chosen, nodes)
    var order by rememberSaveable { mutableStateOf(RvNodeSort.Latency) }
    val labels = nodes.associate { it.id to stringResource(it.place.label) }
    val titles = rememberRvNodeTitles()
    val scoped = nodes.filter { inPicked(it, picked) }
    val matching = scoped.filter { it.matches(query.trim(), labels.getValue(it.id)) }.mapTo(mutableSetOf()) { it.id }
    // Every subscription that gave nodes, then 組態內 (a null subscription) when it has nodes: one the 訂閱 chip leaves
    // out folds away, as one no search matches does.
    val given = nodes.mapTo(HashSet()) { it.subscriptionId }
    val sections: List<RvSubscription?> = subscriptions.filter { it.id in given } + if (RV_INLINE in given) listOf(null) else emptyList()
    val composed = rememberRowsComposed(sections.size + nodes.size)
    val empty = !loading && nodes.isEmpty()
    RvLongPressTiming {
        Box(Modifier.fillMaxSize().testTag(RV_PICKER)) {
            // A pull down at the top, which closes the picker, moves the list under the bar with the finger.
            Column(Modifier.fillMaxSize().rvGlassSource(glass).background(Rv.colors.page).verticalScroll(scroll).graphicsLayer { translationY = stretch() }) {
                Column {
                    val (subChip, orderChip) = rvNodeChips(subscriptions, nodes, picked, order, { chosen = it }, { order = it })
                    // With no node the chips have nothing to pick or order; the empty state takes the list's place. Before the
                    // catalog is read the chips stand (their labels are known) over the list's skeleton.
                    val chips: (@Composable () -> Unit)? = if (empty || (loading && banner != null)) null else ({ RvFilterChipRow(subChip, orderChip) })
                    RvPageHeader(title, Modifier, insets, caption = caption?.let { line -> { RvCaption(line) } }, control = chips)
                    RvBannerSlot(banner)
                }
                // The list's skeleton fades into the list in its place, under the same field and scroll.
                if (!loading || banner == null) {
                    RvSkeletonFade(loading, { Column { RvNodeSectionSkeleton() } }) {
                        Column(Modifier.fillMaxWidth()) {
                            Column { ListStart(empty, apply, onApply, onAdd, onAddNode, noMatch = query.isNotBlank() && matching.isEmpty(), memberGroups) }
                            var first = 0
                            sections.forEach { sub ->
                                val members = rvSectionOrder(nodes.filter { it.subscriptionId == (sub?.id ?: RV_INLINE) }, order, titles)
                                // Keyed by section, so each keeps its open state while the 訂閱 chip changes which are listed.
                                key(sub?.id ?: RV_INLINE) {
                                    RvNodeSection(sub, members, matching, labels, currentId, searching = query.isNotBlank(), pick, onDetail, RvRowsComposed(first, composed), nowEpochMs, Modifier, alsoCurrent = alsoCurrent, score = score)
                                }
                                if (members.any { it.id in matching }) first += 1 + members.size
                            }
                        }
                    }
                }
                Spacer(Modifier.windowInsetsBottomHeight(bottom))
            }
            RvBar(glass, insets, rvShade(scroll)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    RvBackDisc(onClose)
                    Spacer(Modifier.width(RvChrome.controlGap - RvChrome.touchPad))
                    val field = Modifier.weight(1f).padding(end = RvSpace.gutter - RvChrome.touchPad)
                    RvSearchField(glass, query, { query = it }, if (searchPage) field.rvSharedSearch() else field, focus, onClose = onClose.takeIf { searchPage })
                }
            }
        }
    }
}

/**
 * What stands over the picker's sections once the catalog is read: with no node ([empty]) the empty state and its
 * 新增訂閱 ([onAdd]); else 套用到 while the main group's networks are apart ([apply]), then the main group's member groups
 * ([memberGroups]). A search that matches no node ([noMatch]) says so under the chips, where the list would start.
 */
@Composable
private fun ListStart(
    empty: Boolean,
    apply: RvApplyTo?,
    onApply: (RvApplyTo) -> Unit,
    onAdd: () -> Unit,
    onAddNode: (() -> Unit)?,
    noMatch: Boolean,
    memberGroups: (@Composable () -> Unit)?,
) {
    when {
        empty -> RvGutter { RvNoSubscription(onAdd, onAddNode) }

        apply != null -> {
            RvGutter { RvApplyCard(apply, onApply) }
            Spacer(Modifier.height(RvSpace.cardGap))
        }
    }
    if (!empty && memberGroups != null) {
        RvGutter { memberGroups() }
        Spacer(Modifier.height(RvSpace.cardGap))
    }
    // It folds open as the last section folds away, and away as one comes back.
    RvFold(noMatch) { RvGutter { RvEmptyCaption(stringResource(R.string.rv_nodes_no_match), stringResource(R.string.rv_conn_none_line)) } }
}

/**
 * How many of the picker's [total] rows (訂閱 rows and node rows, in order) are composed: shown, at first those that
 * fill the window, then [ROWS_PER_FRAME] more each frame until all are; composed ahead and hidden ([LocalRvShown]), from
 * none, a row a frame, filling the window at once if it is shown before they are in. On the phone, composing all 50 rows
 * in the page's first frame took 52 ms of the UI thread in the profile build (23 ms to compose, 10 to measure, 7 to
 * draw); the rows below the window come in over the next frames, out of sight.
 */
@Composable
internal fun rememberRowsComposed(total: Int): () -> Int {
    val window = LocalWindowInfo.current.containerSize.height
    val row = with(LocalDensity.current) { RvSize.rowTwoLine.roundToPx() }
    val fill = window / row.coerceAtLeast(1) + 1
    val shown = LocalRvShown.current
    // Not observed here: whether it is shown decides where the count starts, not when this composes.
    val composed = remember { mutableIntStateOf(if (Snapshot.withoutReadObservation { shown() }) fill else 0) }
    LaunchedEffect(total) {
        while (composed.intValue < total) {
            withFrameNanos {}
            composed.intValue = (if (shown()) maxOf(composed.intValue, fill) else composed.intValue) + ROWS_PER_FRAME
        }
    }
    return { if (shown()) maxOf(composed.intValue, fill) else composed.intValue }
}

/**
 * A row is about 3 ms to compose, apply and measure on the phone (profile build, 120 Hz): one a frame keeps a frame
 * within its budget while the page or the sheet moves; four made each of those frames 13 to 20 ms.
 */
private const val ROWS_PER_FRAME = 1
private const val SEARCH_GESTURE = "search"
private const val TRACE_FOCUS = "RvSearchFocus"
