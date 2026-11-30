package dev.doona.android.app

import androidx.compose.animation.EnterExitState
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreProvider
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.navigation3.ui.NavDisplay
import androidx.savedstate.compose.LocalSavedStateRegistryOwner
import dev.doona.android.designsystem.rv.LocalRvNav
import dev.doona.android.designsystem.rv.LocalRvShared
import dev.doona.android.designsystem.rv.LocalRvTabEntry
import dev.doona.android.designsystem.rv.Rv
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.designsystem.rv.RvShared
import dev.doona.android.designsystem.rv.rvNoTouch

/**
 * The app's pages: [backStack] (活動 first, the page on top last) shown by Navigation 3's [NavDisplay] with RV's
 * transitions ([rvSceneMove]). Each entry gets its own saved state and ViewModels, which Navigation 3 clears only once
 * the entry is off the stack and its exit has finished; the stack itself is the caller's, saved with the activity
 * (`rememberNavBackStack`), so it survives process death. If a restored key has no entry, the host resets the stack
 * to 活動 before showing any page.
 *
 * Back pops the top page; while a predictive back gesture runs the page shrinks and moves with the finger
 * ([rvSceneBack]), and a cancelled gesture runs the
 * page back and pops nothing, a committed one pops once: a second back while the popped page still leaves pops
 * nothing, whether that page had been shown or was still coming in, as it is the one back would pop
 * ([RvTabMoves.shown]); a page pushed while it leaves is popped. On a tab root back pops to 活動, which is always
 * underneath, and on 活動 back is left to the system, which leaves the app. A page that handles back itself (the
 * pull-down's picker on 活動) registers after the host, so it closes first.
 *
 * Every entry shares one [SharedTransitionLayout] ([LocalRvShared]); the floating nav shows the app's three tabs
 * ([LocalRvNav]); a tab root a tab switch is showing gets the tab it came from ([LocalRvTabEntry]).
 */
@Composable
internal fun RvNavHost(backStack: MutableList<NavKey>, modifier: Modifier = Modifier, entries: EntryProviderScope<NavKey>.() -> Unit) {
    val motion = Rv.motion
    val shift = with(LocalDensity.current) { RvMotion.axisShift.roundToPx() }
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
    CompositionLocalProvider(LocalRvNav provides APP_NAV) {
        SharedTransitionLayout(modifier) {
            val rv = remember(this) { rvEntryDecorator(this, moves) }
            NavDisplay(
                backStack = backStack,
                onBack = { backStack.popShown(moves) },
                entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator(), rememberRvViewModels { provider(it).contentKey }, rv),
                sharedTransitionScope = this,
                transitionSpec = { rvSceneMove(motion, shift, forward = true) },
                popTransitionSpec = { rvSceneMove(motion, shift, forward = false) },
                predictivePopTransitionSpec = { edge -> rvSceneBack(motion, shift, margin, edge) },
                entryProvider = { key -> rvKeyed(key, provider(key)) },
            )
        }
    }
}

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

/** [entry] with its [key] in its metadata, so a transition can tell which page and which tab each scene shows. */
private fun rvKeyed(key: NavKey, entry: NavEntry<NavKey>): NavEntry<NavKey> = NavEntry(key, entry.contentKey, entry.metadata + (RV_NAV_KEY to key)) { entry.Content() }

/**
 * Gives each page the shared-element scopes of [layout] and its own coming and going, and [LocalRvTabEntry] to the
 * page a tab switch brings in. A page leaving takes no touch.
 */
private fun rvEntryDecorator(layout: SharedTransitionScope, moves: RvTabMoves) = NavEntryDecorator<NavKey> { entry ->
    val shared = RvShared(layout, LocalNavAnimatedContentScope.current, RvMotion.PUSH_MS)
    val key = rvKeyOf(entry)
    val from = moves.from?.takeIf { key == moves.top }?.navId
    val move = LocalNavAnimatedContentScope.current.transition
    if (key != null && move.currentState == EnterExitState.Visible && move.targetState == EnterExitState.Visible) {
        SideEffect { moves.show(key) }
    }
    if (key != null) DisposableEffect(key) { onDispose { moves.left(key) } }
    CompositionLocalProvider(LocalRvShared provides shared, LocalRvTabEntry provides from) {
        // A page on its way out, popped or covered, takes no touch while it is still drawn.
        Box(Modifier.rvNoTouch(move.targetState == EnterExitState.PostExit), propagateMinConstraints = true) { entry.Content() }
    }
}

/**
 * The tab the last change of the back stack switched from ([from], null if it stayed on its tab), and the key it left on [top]. The host updates it as it
 * composes, before the page the change brings in composes; seeing the same stack again changes nothing, so a
 * composition run twice gives the same answer. A page read again later (a pop back to a tab root) is no tab switch.
 */
private class RvTabMoves(private var stack: List<NavKey>) {
    var from: Tab? = null
        private set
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
        if (now == stack) return
        from = currentTab(stack).takeIf { it != currentTab(now) }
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
