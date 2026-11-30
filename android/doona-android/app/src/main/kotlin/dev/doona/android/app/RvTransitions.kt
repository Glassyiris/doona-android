package dev.doona.android.app

import androidx.activity.BackEventCompat
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.scene.Scene
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.designsystem.rv.RvMotionScale
import kotlin.math.roundToInt

// RV's page transitions (rv-gestures S1, G7), shared by the app's NavDisplay ([RvNavHost]) and the design sandbox's
// stack host, so both move alike. A tab switch between tab roots moves no scene: the roots' scene slides them ([RvKept]).

/**
 * A push, as Revolut's ([RvMotion.PUSH_MS]): the old page fades out while it moves [shift] px left, and the new one fades
 * in in place. A pop runs it backwards: the page on top fades out in place, and the one under it fades in while it
 * comes back from [shift] px left.
 */
internal fun rvPushMove(motion: RvMotionScale, shift: Int, forward: Boolean): ContentTransform {
    val ms = RvMotion.PUSH_MS
    return if (forward) {
        fadeIn(motion.tween(ms)) togetherWith (fadeOut(motion.tween(ms)) + slideOutHorizontally(motion.tween(ms)) { -shift })
    } else {
        ContentTransform(fadeIn(motion.tween(ms)) + slideInHorizontally(motion.tween(ms)) { -shift }, fadeOut(motion.tween(ms)), targetContentZIndex = -1f)
    }
}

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

/**
 * A predictive back's preview ([RvMotion.BACK_MS]): the page on top shrinks to [RvMotion.BACK_SCALE] and moves away from
 * the swipe's [edge] by 1/[RvMotion.BACK_SHIFT_PARTS] of its width less [margin] px, fading out only at the end, over the page under it,
 * which stands in place. The gesture's progress seeks the move: the shrink and the shift decelerate ([RvMotion.Decelerate]),
 * so most of them show within the first part of a swipe, as the system's own preview does, and the fade runs linearly.
 */
internal fun rvBackPreview(motion: RvMotionScale, margin: Int, edge: Int): ContentTransform {
    val ms = RvMotion.BACK_MS
    val fade = (ms * RvMotion.BACK_FADE).roundToInt()
    val away = if (edge == BackEventCompat.EDGE_RIGHT) -1 else 1
    val exit = scaleOut(motion.tween(ms, RvMotion.Decelerate), targetScale = RvMotion.BACK_SCALE) +
        slideOutHorizontally(motion.tween(ms, RvMotion.Decelerate)) { away * (it / RvMotion.BACK_SHIFT_PARTS - margin) } +
        fadeOut(motion.tween(fade, LinearEasing, delay = ms - fade))
    return ContentTransform(EnterTransition.None, exit, targetContentZIndex = -1f)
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
 * pushed or popped; else the push of [push] px, so a detail opened from search and the pop back to search move as
 * any detail does. At animator scale 0 nothing moves.
 */
internal fun AnimatedContentTransitionScope<Scene<NavKey>>.rvSceneMove(motion: RvMotionScale, rise: Int, push: Int, forward: Boolean): ContentTransform = when {
    motion.instant || initialState.rvTab() != targetState.rvTab() -> EnterTransition.None togetherWith ExitTransition.None
    (if (forward) targetState else initialState).rvTop() == NodeSearchKey -> rvSearchMove(motion, rise, forward)
    else -> rvPushMove(motion, push, forward)
}

/**
 * The app's predictive back from the swipe's [edge]: [rvBackPreview] for every pop the finger can follow, the search
 * page's sinking as on a plain back. At animator scale 0 nothing moves.
 */
internal fun AnimatedContentTransitionScope<Scene<NavKey>>.rvSceneBack(motion: RvMotionScale, rise: Int, push: Int, margin: Int, edge: Int): ContentTransform = when {
    motion.instant || initialState.rvTop() == NodeSearchKey -> rvSceneMove(motion, rise, push, forward = false)
    else -> rvBackPreview(motion, margin, edge)
}
