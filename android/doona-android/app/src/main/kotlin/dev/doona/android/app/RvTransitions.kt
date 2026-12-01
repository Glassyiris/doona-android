package dev.doona.android.app

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.ui.unit.IntOffset
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.scene.Scene
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.designsystem.rv.RvMotionScale

// RV's page transitions (rv-gestures S1, G7), shared by the app's NavDisplay ([RvNavHost]) and the design sandbox's
// stack host, so both move alike. A tab switch between tab roots moves no scene: the roots' scene slides them ([RvKept]).

/**
 * A push: the new page slides in from the right edge over the old one, which moves 1/[RvMotion.PUSH_UNDER_PARTS] of the
 * width left; a pop runs it backwards, the page on top going out to the right over the one under it, which comes back
 * from the left. Both move on [spec]: the tab switch's spring ([rvPushSpring]) for a push or a pop, linear for a
 * predictive back ([rvBackSpec]), so the page follows the gesture's progress and a commit goes on from where it is.
 */
internal fun rvPushMove(spec: FiniteAnimationSpec<IntOffset>, forward: Boolean): ContentTransform {
    val under = { width: Int -> -width / RvMotion.PUSH_UNDER_PARTS }
    return if (forward) {
        slideInHorizontally(spec) { it } togetherWith slideOutHorizontally(spec, under)
    } else {
        ContentTransform(slideInHorizontally(spec, under), slideOutHorizontally(spec) { it }, targetContentZIndex = -1f)
    }
}

/** The tab switch's spring ([RvMotion.TAB_MS]), for a page's offset: as fast as the pages of a tab switch move. */
internal fun RvMotionScale.rvPushSpring(): FiniteAnimationSpec<IntOffset> =
    (settle(RvMotion.TAB_MS, RvMotion.REST_WIDTH) as? SpringSpec<*>)?.let { spring(it.dampingRatio, it.stiffness, IntOffset.VisibilityThreshold) } ?: snap()

/** A predictive back's pop: as long as a push, linear, so the finger's progress is the pages' share of the way. */
internal fun RvMotionScale.rvBackSpec(): FiniteAnimationSpec<IntOffset> = tween(RvMotion.TAB_MS, LinearEasing)

/**
 * The search page (G7): it fades in rising [shift] px while the pill becomes its field,
 * in [RvMotion.SEARCH_MS]; on the way back it sinks and fades out over the page it came from.
 */
internal fun rvSearchMove(motion: RvMotionScale, shift: Int, forward: Boolean): ContentTransform {
    val ms = RvMotion.SEARCH_MS
    return if (forward) {
        (fadeIn(motion.tween(ms)) + slideInVertically(motion.tween(ms)) { shift }) togetherWith fadeOut(motion.tween(ms))
    } else {
        ContentTransform(fadeIn(motion.tween(ms)), fadeOut(motion.tween(ms)) + slideOutVertically(motion.tween(ms)) { shift }, targetContentZIndex = -1f)
    }
}

/** The metadata entry [RvNavHost] puts on every entry: its back stack key, which [Scene]s otherwise do not show. */
internal const val RV_NAV_KEY = "dev.doona.android.app.key"

/** The key of [entry], as [RvNavHost] recorded it. */
internal fun rvKeyOf(entry: NavEntry<*>): NavKey? = entry.metadata[RV_NAV_KEY] as? NavKey

/** The key of the page this scene draws. */
internal fun Scene<*>.rvTop(): NavKey? = (this as? RvScene)?.top?.invoke()

/** The tab this scene is on. */
internal fun Scene<*>.rvTab(): Tab? = (this as? RvScene)?.tab?.invoke()

/**
 * The app's move from one scene to the next ([forward] for a push, else a pop, predictive or not): none when the tab
 * changes, as a tab switch from a pushed page shows the new tab at once (活動 stays at the bottom of the stack, so a tab switch can look
 * like a push, and the tab of each side tells them apart); the search page's rise of [rise] px when it is the page
 * pushed or popped; else the push ([rvPushMove]) on [spec], so a detail opened from search and the pop back to search
 * move as any detail does. At animator scale 0 nothing moves.
 */
internal fun AnimatedContentTransitionScope<Scene<NavKey>>.rvSceneMove(
    motion: RvMotionScale,
    rise: Int,
    forward: Boolean,
    spec: FiniteAnimationSpec<IntOffset> = motion.rvPushSpring(),
): ContentTransform = when {
    motion.instant || initialState.rvTab() != targetState.rvTab() -> EnterTransition.None togetherWith ExitTransition.None
    (if (forward) targetState else initialState).rvTop() == NodeSearchKey -> rvSearchMove(motion, rise, forward)
    else -> rvPushMove(spec, forward)
}

/**
 * The app's predictive back: the pop, which the finger scrubs ([rvBackSpec]), from either edge; the search page's
 * sinking as on a plain back. At animator scale 0 nothing moves.
 */
internal fun AnimatedContentTransitionScope<Scene<NavKey>>.rvSceneBack(motion: RvMotionScale, rise: Int): ContentTransform =
    rvSceneMove(motion, rise, forward = false, spec = motion.rvBackSpec())
