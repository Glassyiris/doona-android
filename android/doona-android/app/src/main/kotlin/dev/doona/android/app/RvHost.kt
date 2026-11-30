package dev.doona.android.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.util.lerp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.rememberLifecycleOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreProvider
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.scene.Scene
import androidx.navigation3.scene.SceneStrategy
import androidx.navigation3.scene.SceneStrategyScope
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.navigation3.ui.NavDisplay
import androidx.savedstate.compose.LocalSavedStateRegistryOwner
import dev.doona.android.designsystem.rv.LocalRvNav
import dev.doona.android.designsystem.rv.LocalRvShared
import dev.doona.android.designsystem.rv.LocalRvTabSlide
import dev.doona.android.designsystem.rv.Rv
import dev.doona.android.designsystem.rv.RvFrames
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.designsystem.rv.RvShared
import dev.doona.android.designsystem.rv.RvTabSlide
import dev.doona.android.designsystem.rv.rvNoTouch
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * The app's pages: [backStack] (活動 first, the page on top last) shown by Navigation 3's [NavDisplay] with RV's
 * transitions ([rvSceneMove]). Each entry gets its own saved state and ViewModels, which Navigation 3 clears only once
 * the entry is off the stack and its exit has finished; the stack itself is the caller's, saved with the activity
 * (`rememberNavBackStack`), so it survives process death. If a restored key has no entry, the host resets the stack
 * to 活動 before showing any page.
 *
 * NavDisplay holds every tab root the app routes, whichever tab is current, so no root is ever popped: each keeps its
 * saved state and ViewModels. The roots share one scene ([RvScenes]), which keeps each root it has shown composed
 * ([RvKept]), and after the app's first frames the others too: a tab switch between roots then slides the two roots
 * sideways inside that scene and builds nothing. A page pushed on a root has a scene of its own; the roots leave
 * composition with their scene, and back to a root composes that root alone.
 *
 * Back pops the top page; while a predictive back gesture runs the page shrinks and moves with the finger
 * ([rvSceneBack]), and a cancelled gesture runs the
 * page back and pops nothing, a committed one pops once: a second back while the popped page still leaves pops
 * nothing, whether that page had been shown or was still coming in, as it is the one back would pop
 * ([RvTabMoves.shown]); a page pushed while it leaves is popped. On a tab root back goes to 活動, which is always
 * underneath, as a tab switch does: sliding, with no preview under the finger. On 活動 back is left to the system,
 * which leaves the app. A page that handles back itself (the pull-down's picker on 活動) registers after the host, so
 * it closes first; a root kept out of sight hears no back (its lifecycle stops at CREATED).
 *
 * Every entry shares one [SharedTransitionLayout] ([LocalRvShared]); the floating nav shows the app's three tabs
 * ([LocalRvNav]).
 */
@Composable
internal fun RvNavHost(backStack: MutableList<NavKey>, modifier: Modifier = Modifier, entries: EntryProviderScope<NavKey>.() -> Unit) {
    val motion = Rv.motion
    val rise = with(LocalDensity.current) { RvMotion.axisShift.roundToPx() }
    val push = with(LocalDensity.current) { RvMotion.pushShift.roundToPx() }
    val margin = with(LocalDensity.current) { RvMotion.backMargin.roundToPx() }
    val provider = entryProvider(fallback = ::rvUnrouted, builder = entries)
    val routed: (NavKey) -> Boolean = { key -> RV_UNROUTED !in provider(key).metadata }
    // Checked once per stack, when it is created or restored; a key pushed later without an entry still fails.
    var unrouted by remember(backStack) { mutableStateOf(!backStack.all(routed)) }
    if (unrouted) {
        SideEffect {
            backStack.clear()
            backStack.add(ActivityKey)
            unrouted = false
        }
        return
    }
    val moves = remember(backStack) { RvTabMoves(backStack.toList()) }
    moves.see(backStack.toList())
    val tab = currentTab(backStack)
    BackHandler(enabled = backStack.size == 2 && tab != Tab.Activity) { backStack.selectTab(Tab.Activity) }
    // NavDisplay's stack: the tab roots in the nav's order, then the pages over the current tab's root, each knowing its
    // tab. A page with another tab's root key stands with the pages. A switch between roots leaves it as it is. A stack
    // that does not start on 活動 (a page shown alone, as in a test) is all pages.
    val pages = if (backStack.first() == ActivityKey) backStack.drop(if (tab == Tab.Activity) 1 else 2) else backStack.toList()
    val roots = Tab.entries.map { it.key }.filter { it !in pages && routed(it) }
    val shown = { currentTab(backStack) }
    val warm = remember { mutableStateOf(true) }
    CompositionLocalProvider(LocalRvNav provides APP_NAV) {
        SharedTransitionLayout(modifier) {
            val saved = rememberSaveableStateHolderNavEntryDecorator<NavKey>()
            val models = rememberRvViewModels { provider(it).contentKey }
            val rv = remember(this) { rvEntryDecorator(this, moves) }
            val decorators = remember(saved, models, rv) { listOf(saved, models, rv) }
            NavDisplay(
                entries = rememberDecoratedNavEntries(roots + pages, decorators) { key -> rvKeyed(key, provider(key), tab) },
                sceneStrategies = listOf(RvScenes(roots.size, shown, warm)),
                sharedTransitionScope = this,
                onBack = { backStack.popShown(moves) },
                transitionSpec = { rvSceneMove(motion, rise, push, forward = true) },
                popTransitionSpec = { rvSceneMove(motion, rise, push, forward = false) },
                predictivePopTransitionSpec = { edge -> rvSceneBack(motion, rise, push, margin, edge) },
            )
        }
    }
}

/**
 * NavDisplay's scenes for [RvNavHost]'s entries, the first [roots] of them the tab roots. With no page over them, one
 * scene for all the roots, drawing the [shown] tab's root and keeping the others composed ([RvKept]; warming them once
 * while [warm]); it is the same scene whichever root shows, so NavDisplay moves nothing on a switch (the scene slides
 * its roots), and it leaves back to the host.
 * Each page has a scene of its own, as in Navigation 3's single pane.
 */
private data class RvScenes(val roots: Int, val shown: () -> Tab, val warm: MutableState<Boolean>) : SceneStrategy<NavKey> {
    override fun SceneStrategyScope<NavKey>.calculateScene(entries: List<NavEntry<NavKey>>): Scene<NavKey> {
        if (entries.size > roots) {
            val top = entries.last()
            val key = rvKeyOf(top)
            val tab = top.metadata[RV_NAV_TAB] as? Tab
            return RvScene(top.contentKey, { tab }, { key }, listOf(top), entries.dropLast(1)) { top.Content() }
        }
        val keys = entries.map { it.contentKey }
        // A scene still leaving after a root became a page may not hold the tab shown now: it draws its first root.
        val root = { entries.firstOrNull { rvKeyOf(it) == shown().key } ?: entries.first() }
        // A root's place in the nav, which the slide between roots goes by.
        val order = entries.associate { entry -> entry.contentKey to APP_NAV.indexOfFirst { it.id == rvKeyOf(entry)?.let(::tabOf)?.navId } }
        return RvScene(RV_ROOTS, shown, { rvKeyOf(root()) }, entries, emptyList()) {
            RvKept(keys, root().contentKey, warm.value, { warm.value = false }, { order[it] ?: -1 }) { key -> entries.first { it.contentKey == key }.Content() }
        }
    }
}

/**
 * A scene of [RvScenes]: it draws [top]'s page, on [tab]. Two are equal when they hold the same entries under the same
 * [key], as Navigation 3's single pane scenes are, so a scene worked out again for the same stack is the same scene.
 */
internal class RvScene(
    override val key: Any,
    val tab: () -> Tab?,
    val top: () -> NavKey?,
    override val entries: List<NavEntry<NavKey>>,
    override val previousEntries: List<NavEntry<NavKey>>,
    override val content: @Composable () -> Unit,
) : Scene<NavKey> {
    override fun equals(other: Any?): Boolean = other is RvScene && key == other.key && entries == other.entries && previousEntries == other.previousEntries

    override fun hashCode(): Int = (key.hashCode() * HASH + entries.hashCode()) * HASH + previousEntries.hashCode()
}

private const val RV_ROOTS = "dev.doona.android.app.roots"
private const val HASH = 31

/**
 * Keeps each of [pages] it has shown composed, [page] drawing it, and slides to [shown]: the page leaving and the one
 * coming in move sideways together, a screen's width, the new one from the side its tab is on in the nav ([order]), on
 * a spring ([RvMotion.TAB_MS]) that a switch while they move turns toward the new page, from where they are and as
 * fast as they go. The pages stand on a strip, one width apart: the new page stands next to the ones on screen, on its
 * side, so a switch never jumps; at rest only [shown] is on screen. Each page's floating nav holds still while its page
 * moves, its pill in step ([LocalRvTabSlide]). While [warm], it composes the others too, one a frame from its second
 * frame, then calls [onWarm]. A page off screen is measured, so its lists stay composed, but not placed: it draws
 * nothing. Every page but [shown], on screen or not, takes no touch, has no semantics, and its lifecycle stops at
 * CREATED, which stops what it collects while STARTED (its data, its back handlers) and its ambient motion
 * ([dev.doona.android.designsystem.rv.rvAwake]).
 */
@Composable
internal fun <K : Any> RvKept(pages: List<K>, shown: K, warm: Boolean, onWarm: () -> Unit, order: (K) -> Int, page: @Composable (K) -> Unit) {
    val motion = Rv.motion
    val kept = remember { mutableStateListOf(shown) }
    if (shown !in kept) SideEffect { kept += shown }
    val drawn = pages.filter { it == shown || it in kept }
    // Each page's place on the strip, and where the strip stands: a page is (its slot - at) widths right of its place.
    val slots = remember { mutableStateMapOf(shown to 0) }
    val at = remember { Animatable(0f) }
    var last by remember { mutableStateOf(shown) }
    SideEffect {
        if (shown != last) slots.stand(shown, last, at.value, order)
        last = shown
    }
    LaunchedEffect(shown) {
        val to = slots[shown] ?: return@LaunchedEffect
        RvFrames.begin(TAB_SLIDE)
        try {
            at.animateTo(to.toFloat(), motion.settle(RvMotion.TAB_MS, RvMotion.REST_WIDTH))
        } finally {
            RvFrames.end(TAB_SLIDE)
        }
    }
    LaunchedEffect(warm) {
        if (!warm) return@LaunchedEffect
        pages.forEach {
            if (it !in kept) {
                withFrameNanos {}
                kept += it
            }
        }
        onWarm()
    }
    val now by rememberUpdatedState(shown)
    val pill = { slots.pillAt(at.value, order, now) }
    Layout({
        drawn.forEach { k ->
            key(k) {
                val seen = k == shown
                val owner = rememberLifecycleOwner(if (seen) Lifecycle.State.RESUMED else Lifecycle.State.CREATED)
                val slide = remember(k) { RvTabSlide({ slots[k]?.let { it - at.value } ?: 0f }, pill) { k == now } }
                Box(if (seen) Modifier else Modifier.clearAndSetSemantics {}.rvNoTouch(true), propagateMinConstraints = true) {
                    CompositionLocalProvider(LocalLifecycleOwner provides owner, LocalRvTabSlide provides slide) { page(k) }
                }
            }
        }
    }) { measurables, constraints ->
        val placeables = measurables.map { it.measure(constraints) }
        val front = placeables[drawn.indexOf(shown)]
        layout(front.width, front.height) {
            // The page coming in last, over the one leaving, and always: its floating nav is the one drawn, held on
            // screen from the switch's first frame, while the page itself still stands a width away.
            drawn.forEachIndexed { i, k -> if (k != shown) onStrip(placeables[i], slots[k], at.value) }
            onStrip(front, slots[shown], at.value, always = true)
        }
    }
}

/**
 * Places [page] (slot - [at]) widths right of its place while that leaves it on screen, or [always]; a page off the
 * strip is not placed.
 */
private fun Placeable.PlacementScope.onStrip(page: Placeable, slot: Int?, at: Float, always: Boolean = false) {
    val off = (slot ?: return) - at
    if (always || onScreen(off)) page.place((off * page.width).roundToInt(), 0)
}

/** Whether a page [off] widths from its place shows: more than a thousandth of it, about a pixel ([RvMotion.REST_WIDTH]). */
private fun onScreen(off: Float): Boolean = abs(off) < 1f - RvMotion.REST_WIDTH

/**
 * Stands [shown], the page a switch from [from] brings in, on the strip: the pages off screen at [at] leave it, and a
 * page not on it stands one width past the ones on screen, on the side its tab is on from [from]'s in the nav ([order]).
 */
private fun <K> MutableMap<K, Int>.stand(shown: K, from: K, at: Float, order: (K) -> Int) {
    keys.retainAll(filterValues { onScreen(it - at) }.keys)
    if (shown in this) return
    val near = at.roundToInt()
    this[shown] = if (order(shown) > order(from)) (values.maxOrNull() ?: near) + 1 else (values.minOrNull() ?: near) - 1
}

/**
 * Where the nav's pill stands, in tabs from the first ([order]), with the strip at [at]: between the tabs of the two
 * pages on screen, as far along as the strip; on [shown]'s tab when only one is.
 */
private fun <K> Map<K, Int>.pillAt(at: Float, order: (K) -> Int, shown: K): Float {
    val lo = floor(at).toInt()
    val left = entries.firstOrNull { it.value == lo }?.key
    val right = entries.firstOrNull { it.value == lo + 1 }?.key
    return if (left == null || right == null) order(left ?: right ?: shown).toFloat() else lerp(order(left).toFloat(), order(right).toFloat(), at - lo)
}

private const val TAB_SLIDE = "tab-slide"

/**
 * Navigation 3's ViewModel decorator ([androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator]),
 * except that a [StepKey]'s page gets the ViewModels of the page it is a step of, found by [contentKeyOf] its root
 * key: they are cleared when that page is popped, as every page's are, and never by popping a step.
 */
@Composable
private fun rememberRvViewModels(contentKeyOf: (NavKey) -> Any): NavEntryDecorator<NavKey> {
    val provider = rememberViewModelStoreProvider(checkNotNull(LocalViewModelStoreOwner.current) { "RvNavHost runs inside a ViewModelStoreOwner" })
    val keyOf by rememberUpdatedState(contentKeyOf)
    return remember(provider) {
        NavEntryDecorator(onPop = provider::clearKey) { entry ->
            val step = rvKeyOf(entry) as? StepKey
            val store = step?.let { keyOf(it.root()) } ?: entry.contentKey
            val owner = rememberViewModelStoreOwner(store, provider, LocalSavedStateRegistryOwner.current)
            CompositionLocalProvider(LocalViewModelStoreOwner provides owner) { entry.Content() }
        }
    }
}

/** The page this step is, in the end, a step of. */
private tailrec fun StepKey.root(): AppKey = when (val up = parent) {
    is StepKey -> up.root()
    else -> up
}

/**
 * What the host's provider gives a key [RvNavHost]'s entries do not route: an entry marked [RV_UNROUTED], so the host
 * can drop the key from a restored stack, and that fails as an unknown key always did if it is ever shown.
 */
private fun rvUnrouted(key: NavKey): NavEntry<NavKey> = NavEntry(key, metadata = mapOf(RV_UNROUTED to true)) { error("No page for $key") }

private const val RV_UNROUTED = "dev.doona.android.app.unrouted"

/** [entry] with its [key] and the [tab] it is on in its metadata, so a transition can tell which page and which tab each scene shows. */
private fun rvKeyed(key: NavKey, entry: NavEntry<NavKey>, tab: Tab): NavEntry<NavKey> =
    NavEntry(key, entry.contentKey, entry.metadata + (RV_NAV_KEY to key) + (RV_NAV_TAB to tab)) { entry.Content() }

private const val RV_NAV_TAB = "dev.doona.android.app.tab"

/**
 * Gives each page the shared-element scopes of [layout] and its own coming and going. A page leaving takes no touch.
 * Only the page on top is taken as shown: the roots kept out of sight under it are not.
 */
private fun rvEntryDecorator(layout: SharedTransitionScope, moves: RvTabMoves) = NavEntryDecorator<NavKey> { entry ->
    val scope = LocalNavAnimatedContentScope.current
    val shared = remember(scope) { RvShared(layout, scope, RvMotion.PUSH_MS) }
    val key = rvKeyOf(entry)
    val move = scope.transition
    if (key != null && key == moves.top && move.currentState == EnterExitState.Visible && move.targetState == EnterExitState.Visible) {
        SideEffect { moves.show(key) }
    }
    if (key != null) DisposableEffect(key) { onDispose { moves.left(key) } }
    CompositionLocalProvider(LocalRvShared provides shared) {
        // A page on its way out, popped or covered, takes no touch while it is still drawn.
        Box(Modifier.rvNoTouch(move.targetState == EnterExitState.PostExit), propagateMinConstraints = true) { entry.Content() }
    }
}

/**
 * The back stack as the host last saw it, the key on [top] last. The host updates it as it composes, before the page
 * the change brings in composes.
 */
private class RvTabMoves(private var stack: List<NavKey>) {
    val top: NavKey get() = stack.last()

    /**
     * The page last shown on its own, every move into it finished: the page the user sees on top, which back pops. The
     * host's back sets it to the page it pops, so while that page leaves it is the one shown; once it has left ([left])
     * nothing is, until the page under it is shown on its own.
     */
    var shown: NavKey? = null
        private set

    /** The stack [shown] was on top of when it was shown or popped. */
    private var shownOn: List<NavKey> = emptyList()

    /** Takes [key], on top of [on], as the page shown. */
    fun show(key: NavKey, on: List<NavKey> = stack) {
        shown = key
        shownOn = on
    }

    /**
     * Whether the shown page is leaving [now]: it is off the stack and nothing has come on since, [now] being what was
     * under it. A page pushed while it leaves is the one back pops.
     */
    fun leaving(now: List<NavKey>): Boolean {
        val key = shown ?: return false
        return key !in now && now.size < shownOn.size && shownOn.subList(0, now.size) == now
    }

    /** [key]'s page has left the composition: if it was the shown page and is off the stack, its exit is over. */
    fun left(key: NavKey) {
        if (shown == key && key !in stack) shown = null
    }

    fun see(now: List<NavKey>) {
        stack = now
    }
}

/**
 * Back from the host: pops the page on top once, and takes that page as the one shown ([RvTabMoves.shown]) until it
 * has left. A second back meanwhile finds the shown page leaving and pops nothing, rather than the page underneath:
 * after a pop, and as well after a back that popped a pushed page while it still came in, when the page last shown was
 * the one under it. A page pushed while the shown page leaves is popped, as any page coming in is.
 */
private fun MutableList<NavKey>.popShown(moves: RvTabMoves) {
    if (size < 2 || moves.leaving(this)) return
    val top = last()
    val on = toList()
    pop(top)
    moves.show(top, on)
}
