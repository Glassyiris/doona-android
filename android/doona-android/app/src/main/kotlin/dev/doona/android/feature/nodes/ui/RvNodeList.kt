package dev.doona.android.feature.nodes.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import dev.doona.android.R
import dev.doona.android.designsystem.rv.Rv
import dev.doona.android.designsystem.rv.RvAlpha
import dev.doona.android.designsystem.rv.RvCard
import dev.doona.android.designsystem.rv.RvChipPick
import dev.doona.android.designsystem.rv.RvDelta
import dev.doona.android.designsystem.rv.RvFilterChipRow
import dev.doona.android.designsystem.rv.RvFlag
import dev.doona.android.designsystem.rv.RvGutter
import dev.doona.android.designsystem.rv.RvItems
import dev.doona.android.designsystem.rv.RvLatencyChange
import dev.doona.android.designsystem.rv.RvLatencyText
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.designsystem.rv.RvNodesSize
import dev.doona.android.designsystem.rv.RvPlace
import dev.doona.android.designsystem.rv.RvRangeRow
import dev.doona.android.designsystem.rv.RvRow
import dev.doona.android.designsystem.rv.RvSearchPill
import dev.doona.android.designsystem.rv.RvSeeAll
import dev.doona.android.designsystem.rv.RvSpace
import dev.doona.android.designsystem.rv.RvText
import dev.doona.android.designsystem.rv.rvLatencyWaiting
import dev.doona.android.designsystem.rv.rvRaisedReach
import dev.doona.android.designsystem.rv.rvRowSelect
import dev.doona.android.designsystem.rv.rvSharedSearch
import dev.doona.android.feature.model.RvNode
import dev.doona.android.feature.model.RvNodeGroup
import dev.doona.android.feature.model.RvNodeSort
import dev.doona.android.feature.nodes.RvScoreMarks

/**
 * The node list's control row: the search pill, which opens the search page ([onSearch]), unless that is null, [RvSpace.searchGap]
 * over the order as a row of Revolut's range chips, every key in view and the active one raised. Chips rather than a filter chip and its menu: a
 * filter chip's chevron promises a menu, which this library does not have, and four short keys fit on one row, so the
 * choice and the active key are one tap and one glance. A page whose bar already searches the nodes (策略's 全域) leaves
 * the pill out: one search per page (rule 9); the main node's pushed page has none in its bar, so its list keeps it.
 */
@Composable
internal fun RvNodeListControls(sort: RvNodeSort, onSort: (RvNodeSort) -> Unit, onSearch: (() -> Unit)?, comparable: Boolean = true) {
    Column {
        if (onSearch != null) {
            RvSearchPill(onSearch, Modifier.fillMaxWidth())
            // What it searches starts one search gap under it, as under every search (RvSearchSlot); here, the order.
            Spacer(Modifier.height(RvSpace.searchGap))
        }
        // The control row's gap below measures from the selected chip's shadow, the edge the eye sees.
        val sorts = RvNodeSort.entries
        RvRangeRow(sorts.map { stringResource(it.label) }, sorts.indexOf(sort), { onSort(sorts[it]) }, Modifier.padding(bottom = rvRaisedReach), disabledIndex = if (comparable) -1 else RvNodeSort.Stability.ordinal)
    }
}

/**
 * The main node's page's control row (ruling q-p3c-mainchips, decision 2026-11-25 19:25: one node picker, one look): the
 * search pill, which opens the search page ([onSearch]), then [RvSpace.searchGap] over the 訂閱 and 排序 chips of every
 * node picker ([rvNodeChips]: [subscription], [order]).
 */
@Composable
internal fun RvNodePickerControls(subscription: RvChipPick, order: RvChipPick, onSearch: () -> Unit) {
    Column {
        // It opens the search page, whose field it becomes.
        RvSearchPill(onSearch, Modifier.fillMaxWidth().rvSharedSearch())
        Spacer(Modifier.height(RvSpace.searchGap))
        RvFilterChipRow(subscription, order)
    }
}

/**
 * The node list (the picker under 全域 and the main node's page, rv-final's pull-down picker): one card per group, its
 * head row over its nodes in 節點's rows, the [currentId] node's flag checked. By default a group is a subscription,
 * headed by its 訂閱 row (use against quota, end date, what is left); under 地區 it is a country, headed by the same row
 * with the country's flag, its name and how many nodes it has; the nodes of no subscription close the list in one 組態內
 * card. Each card shows its first [ROWS] and the current nodes ([currentId], and [alsoCurrent] for UDP's while apart)
 * wherever they fall, then 查看全部 opens the rest in place. A tap on a node picks it ([onPick]), and the check moves.
 * Under 穩定 a row's second trailing line is how many of its kept tests answered, where its change is otherwise. While a
 * latency test of every node, or of one node, runs ([LocalRvTesting], [LocalRvTestingNodes]) a busy bar stands at the
 * row's end in the room of the latency and what is under it, as in the pull-down picker ([RvLatencyChange]): the name
 * keeps its width and lines.
 */
@Composable
internal fun RvNodeGroups(
    groups: List<RvNodeGroup>,
    currentId: String,
    sort: RvNodeSort,
    nowEpochMs: Long,
    alsoCurrent: Set<String> = emptySet(),
    score: RvScoreMarks? = null,
    onPick: (String) -> Unit,
) {
    val current = setOf(currentId) + alsoCurrent
    RvGutter {
        RvItems(groups, { it.key }, RvSpace.cardGap) { GroupCard(it, current, sort, nowEpochMs, score, onPick) }
    }
}

@Composable
private fun GroupCard(group: RvNodeGroup, current: Set<String>, sort: RvNodeSort, nowEpochMs: Long, score: RvScoreMarks?, onPick: (String) -> Unit) {
    var all by rememberSaveable(group.key) { mutableStateOf(false) }
    val shown = if (all) group.nodes else group.nodes.take(ROWS) + group.nodes.drop(ROWS).filter { it.id in current }
    val count = group.nodes.size
    RvCard {
        when (group) {
            is RvNodeGroup.Subscription -> RvSubscriptionRow(group.subscription, nowEpochMs)
            is RvNodeGroup.Inline -> RvInlineRow(count)
            is RvNodeGroup.Place -> PlaceRow(group.place, count)
        }
        RvItems(shown.withIndex().toList(), { it.value.id }) { (order, node) -> NodeRow(node, node.id in current, sort, score?.mark(node.id), order, onPick) }
        RvSeeAll(pluralStringResource(R.plurals.rv_nodes_see_all, count, count), shown = shown.size < count) { all = true }
    }
}

/** A country's head row, laid out as a subscription's: its flag, its name, and how many nodes it has. */
@Composable
private fun PlaceRow(place: RvPlace, count: Int) {
    RvRow({ RvFlag(place.flag, RvNodesSize.rowFlag) }, stringResource(place.label), pluralStringResource(R.plurals.rv_nodes_nodes, count, count))
}

/**
 * 節點's row as a choice: the flag (checked when [current]), name, protocol and place, latency over its change, or under
 * 穩定 over how many of its tests answered. A test's result lands as in every picker ([rvLatencyWaiting]): [order] ×
 * [RvMotion.STAGGER_MS] after the card's first, fading in where the busy bar stood.
 */
@Composable
private fun NodeRow(node: RvNode, current: Boolean, sort: RvNodeSort, lead: String?, order: Int, onPick: (String) -> Unit) {
    val inUse = stringResource(R.string.rv_nodes_in_use)
    // A node no member of the main group carries cannot be picked: faded, it takes no press.
    val canPick = LocalRvRowActions.current.canPick(node.id)
    val pick = (if (canPick) Modifier else Modifier.graphicsLayer { alpha = RvAlpha.DISABLED }).rvRowSelect(current, { onPick(node.id) }, enabled = canPick)
    val steady = stringResource(R.string.rv_nodes_stability, node.answered, node.history.size)
    val waiting = rvLatencyWaiting(order, node.id)
    val landed by animateFloatAsState(if (waiting) 0f else 1f, Rv.motion.tween(RvMotion.FADE_MS), label = "latency")
    val fade = Modifier.graphicsLayer { alpha = landed }
    val second: @Composable () -> Unit = if (sort == RvNodeSort.Stability) {
        { Box(fade) { RvText(steady, Rv.type.rowSub, color = Rv.colors.textSecondary, align = TextAlign.End) } }
    } else {
        { Box(fade) { RvDelta(node.changeMs) } }
    }
    RvRow(
        { RvNodeDisc(node, RvNodesSize.rowFlag, current = current) },
        rvNodeTitle(node),
        rvNodeLine(lead, node.protocol, stringResource(node.place.label)),
        if (current) pick.semantics { stateDescription = inUse } else pick,
        titleEnd = { Box(fade) { RvLatencyText(node.latencyMs, node.timedOut) } },
        subtitleEnd = second,
        endBusy = waiting,
        titleKeepWords = false,
    )
}

/** As many rows as a policy group's page shows before its 查看全部: the list is one to pick from. */
private const val ROWS = 8
