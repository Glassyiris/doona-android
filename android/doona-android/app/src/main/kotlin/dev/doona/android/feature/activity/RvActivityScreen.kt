package dev.doona.android.feature.activity

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import dev.doona.android.R
import dev.doona.android.designsystem.rv.LocalFrameInsets
import dev.doona.android.designsystem.rv.LocalRvCovered
import dev.doona.android.designsystem.rv.RV_NAV_ACTIVITY
import dev.doona.android.designsystem.rv.RV_NO_VALUE
import dev.doona.android.designsystem.rv.Rv
import dev.doona.android.designsystem.rv.RvEmptyState
import dev.doona.android.designsystem.rv.RvFloatingNav
import dev.doona.android.designsystem.rv.RvGutter
import dev.doona.android.designsystem.rv.RvHeroSwipe
import dev.doona.android.designsystem.rv.RvNavFade
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvPageEnd
import dev.doona.android.designsystem.rv.RvPageEndRoom
import dev.doona.android.designsystem.rv.RvPullLook
import dev.doona.android.designsystem.rv.RvSkeletonCards
import dev.doona.android.designsystem.rv.RvSkeletonHero
import dev.doona.android.designsystem.rv.RvTopBar
import dev.doona.android.designsystem.rv.figure
import dev.doona.android.designsystem.rv.rememberRvGlass
import dev.doona.android.designsystem.rv.rvGlassSource
import dev.doona.android.designsystem.rv.rvNavMiddle
import dev.doona.android.designsystem.rv.rvShade
import dev.doona.android.feature.model.RvNode
import dev.doona.android.feature.model.RvRouteMode
import dev.doona.android.feature.model.RvSubscription
import dev.doona.android.feature.model.fastest

/**
 * The 活動 screen in Revolut's home structure (#11, #15): a header with the connection state, the download rate as the
 * hero figure and the upload rate under it on a dot map of the world that marks the node's country (#07, #08), four round
 * actions, then the outbound card (item 24: the mode, the main node and the rule groups that sent traffic today),
 * download and upload as two of Revolut's square home tiles (either opens the traffic page), and three more cards as
 * Revolut's home goes on: 今日用量, 訂閱 and 最快節點. Over the content sit the glass top bar (measured §4) and the
 * floating glass bottom bar (§9), which shrinks while the content scrolls up. It renders [RvActivityState] with its
 * mode, the rule groups that sent traffic today ([rules]), and the lower cards read [cards]. A [banner] heads the cards
 * ([RvGutter]'s slot); with no subscription, [noSubscription] puts the empty state with 新增訂閱 (which runs it) in their
 * place, as on 策略. While [loading] (before the engine is ready)
 * the hero's three lines and the cards are skeletons of themselves ([RvSkeletonHero], [ActivitySkeleton]), and the
 * content fades in over them in place, as the empty state and a failed read's two cards do; the map, the actions, the bar and the nav are there from the start. [navFade] (a
 * sample for the owner, off by default) lays [RvNavFade] under the nav.
 */
@Composable
internal fun RvActivityScreen(
    state: RvActivityState,
    onAction: (ActivityAction) -> Unit,
    onConnect: () -> Unit,
    routes: RvActivityRoutes,
    nodes: List<RvNode>,
    subscriptions: List<RvSubscription>?,
    pull: RvPullLook = RvPullLook.None,
    hero: RvHeroSwipe = RvHeroSwipe.Off,
    banner: RvNotice? = null,
    noSubscription: (() -> Unit)? = null,
    loading: Boolean = false,
    navFade: Boolean = false,
    rules: List<RvActivityRule>?,
    cards: RvActivityCards,
    cycleMode: (() -> Unit)? = state.mode?.let { mode -> { onAction(ActivityAction.SetMode(mode.next())) } },
) {
    val mode = state.mode
    val insets = LocalFrameInsets.current ?: WindowInsets.systemBars
    val scroll = rememberScrollState()
    val glass = rememberRvGlass()
    // While the pull or the picker covers 活動 the map's pulse rests and the tiles' lines hold, so 活動 does not change
    // under them.
    val covered = remember(pull) { derivedStateOf { pull.progress() > 0f } }
    val resting = remember(covered) { { covered.value } }
    // The pulse rests too once the header, the map with it, is scrolled out of view: nothing redraws for a ring not seen.
    var headerPx by remember { mutableIntStateOf(Int.MAX_VALUE) }
    val mapAway = remember(scroll) { derivedStateOf { scroll.value >= headerPx } }
    val pulseRests = remember(resting, mapAway) { { resting() || mapAway.value } }
    // A second's tick changes the rates and the minute's samples, nothing else. The hero's figures read them through
    // [ticking] and the traffic tiles take [state]; the rest of 活動 takes [steady], equal from one tick to the next, so a
    // tick recomposes those two and skips the rest. It recomposed the whole page each second: 7.5 ms on the phone.
    val ticking = rememberUpdatedState(state)
    val steady = state.steady()
    val look = remember(hero, nodes, loading) { HeroLook(hero, nodes, loading) }
    val fastest = remember(nodes) { nodes.fastest(FASTEST) }
    CompositionLocalProvider(LocalRvCovered provides resting) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().rvGlassSource(glass).background(Rv.colors.page).verticalScroll(scroll)) {
                Box(Modifier.onSizeChanged { headerPx = it.height }) {
                    Header(steady, ticking, mode, pulseRests, insets, look, cards.node) {
                        NodesPill(pull, routes.nodes)
                        HeroActions(steady, onAction, onConnect, routes, cycleMode)
                    }
                }
                RvGutter(Modifier, banner) {
                    // One host: the skeleton only while the cards are still waiting; a failed read, the empty state and
                    // the cards all fade in over it in its place.
                    RvSkeletonCards(loading && subscriptions != null && noSubscription == null, { ActivitySkeleton(mode, steady.node?.name ?: RV_NO_VALUE) }) {
                        if (subscriptions == null) {
                            TrafficTiles(state, routes.traffic)
                            RvUsageCard(cards.today, cards.nowHour, cards.yesterdayByNow)
                        } else if (noSubscription != null) {
                            RvEmptyState(
                                stringResource(R.string.rv_empty_subscription),
                                stringResource(R.string.rv_empty_subscription_line),
                                stringResource(R.string.rv_add_subscription),
                                noSubscription,
                            )
                        } else {
                            OutboundCard(steady, mode, routes, nodes, rules, cards)
                            TrafficTiles(state, routes.traffic)
                            RvUsageCard(cards.today, cards.nowHour, cards.yesterdayByNow)
                            // Nodes with no subscription (組態內 or a file's) leave no card to sum: no 「0 B 剩餘」 over nothing.
                            if (subscriptions.isNotEmpty()) RvSubscriptionsCard(subscriptions, cards.nowEpochMs, routes.subscriptions)
                            RvFastestCard(fastest, steady.node?.id ?: cards.mainNodeId, routes.nodes)
                        }
                    }
                }
                RvPageEndRoom(RvPageEnd.Nav, insets)
            }
            RvTopBar(glass, insets, rvShade(scroll), onSearch = routes.search, onStats = routes.stats, Modifier.align(Alignment.TopCenter), routes.subscriptions)
            if (navFade) RvNavFade(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(rvNavMiddle(insets)))
            RvFloatingNav(RV_NAV_ACTIVITY, routes.tab, glass, scroll, insets, Modifier.align(Alignment.BottomCenter))
        }
    }
}

/**
 * Where 活動 leads: a traffic tile (流量詳情 on its direction), 統計, the search page (the search pill), 節點 (最快節點's header, and the hero's 節點 pill
 * where 活動 has no pull), the node row's node
 * page (by its node; with no node the row opens nothing), the nav's tabs, the mode picker, a rule row (by its group), the
 * full list of rules, the latency test, 訂閱 (the top bar's disc and the card's header) and the round 更多 action.
 */
internal class RvActivityRoutes(
    val traffic: (upload: Boolean) -> Unit,
    val stats: () -> Unit,
    val search: () -> Unit,
    val nodes: () -> Unit,
    val node: (String) -> Unit,
    val tab: (Int) -> Unit,
    val mode: (() -> Unit)?,
    val rule: (String) -> Unit,
    val rules: () -> Unit,
    val test: () -> Unit,
    val subscriptions: () -> Unit,
    val more: () -> Unit,
)

/** Whether the hero [swipe]s to the main node, one of [nodes] (H1), and whether it waits for its figures ([loading]). */
internal class HeroLook(val swipe: RvHeroSwipe, val nodes: List<RvNode>, val loading: Boolean)

/** The 最快節點 card lists the first three of the 節點 page's fastest. */
private const val FASTEST = 3

/** The mode's word; 「—」 while honk publishes no mode, implying none. */
@Composable
internal fun modeText(mode: RvRouteMode?): String =
    // honk-gap:runtime-mode
    mode?.let { stringResource(it.label) } ?: RV_NO_VALUE

internal val RvRouteMode.label: Int
    get() = when (this) {
        RvRouteMode.Rule -> R.string.rv_mode_rule
        RvRouteMode.Global -> R.string.mode_global
        RvRouteMode.Direct -> R.string.mode_direct
    }
