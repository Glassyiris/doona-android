package dev.doona.android.prototype.rv

import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import dev.doona.android.app.RvKept
import dev.doona.android.app.rvBackPreview
import dev.doona.android.app.rvPushMove
import dev.doona.android.app.rvSearchMove
import dev.doona.android.designsystem.rv.LocalRvShared
import dev.doona.android.designsystem.rv.Rv
import dev.doona.android.designsystem.rv.RvFrames
import dev.doona.android.designsystem.rv.RvHeroSwipe
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.designsystem.rv.RvMotionScale
import dev.doona.android.designsystem.rv.RvShared
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Android's back from a tab home: on 策略, 連線 or 設定 with nothing stacked on it, back goes to the [home] tab (活動); on
 * [home] it is left to the system, which leaves the app. A page stacked on a tab, or a page that is no tab, pops as before.
 */
@Composable
internal fun RvBackToHome(stack: List<String>, home: String, tabs: Set<String>, onHome: () -> Unit) {
    BackHandler(enabled = stack.size == 1 && stack[0] != home && stack[0] in tabs, onBack = onHome)
}

/** The motion options the owner compares; the default is H0. */
@Immutable
internal data class RvMotionOptions(
    val hero: RvHeroSwipe = RvHeroSwipe.Off,
)

/**
 * The sample's pages: [stack] (routes, the tab home first, the page on top last), each drawn by [page] with its saved
 * state kept while it is on the stack. A push or a pop moves as the app's ([rvPushMove]); a switch between tab homes
 * slides as the app's: the homes share one place in the move ([HOMES]), which keeps each home composed and slides
 * between them ([RvKept]), in the nav's order ([TABS]). Android's predictive back seeks [rvBackPreview] with the gesture, so the page follows
 * the finger; releasing past the system's threshold calls [onBack] and the pop runs on from there, and a cancelled
 * gesture runs the pop back to the page and leaves the stack as it was.
 */
@Composable
internal fun RvStackHost(stack: List<String>, onBack: () -> Unit, modifier: Modifier = Modifier, page: @Composable (String) -> Unit) {
    val motion = Rv.motion
    val holder = rememberSaveableStateHolder()
    val state = remember { SeekableTransitionState(moved(stack)) }
    val transition = rememberTransition(state, label = "stack")
    // Whether a back gesture is under way; its progress is not state: each event seeks the transition directly, so the host composes nothing for it.
    var seeking by remember { mutableStateOf(false) }
    // The edge of the back gesture being previewed or committed, which side the page moves away to; null on any other move.
    var backEdge by remember { mutableStateOf<Int?>(null) }
    // Every page drawn so far: one off the stack starts afresh next time; the homes keep their state.
    val seen = remember { mutableSetOf<String>() }
    val warm = remember { mutableStateOf(true) }
    PredictiveBackHandler(enabled = stack.size > 1) { events ->
        try {
            seeking = true
            events.collect {
                backEdge = it.swipeEdge
                state.seekTo(it.progress, moved(stack.dropLast(1)))
            }
            // The pop runs on with the preview's move until it lands ([backEdge] is cleared there).
            seeking = false
            onBack()
        } catch (e: CancellationException) {
            seeking = false
            throw e
        }
    }
    if (!seeking) {
        LaunchedEffect(stack) {
            val target = moved(stack)
            if (state.currentState != target) {
                val gesture = stackGesture(state.currentState, target)
                RvFrames.begin(gesture)
                try {
                    state.animateTo(target)
                } finally {
                    RvFrames.end(gesture)
                    backEdge = null
                }
            } else if (state.targetState != target) {
                // A cancelled back gesture: the pop runs back from where the finger left it, then the page is at rest.
                if (!motion.instant) {
                    val ms = (state.fraction * RvMotion.BACK_MS).roundToInt()
                    Animatable(state.fraction).animateTo(0f, tween(ms, easing = LinearEasing)) { launch { state.seekTo(value) } }
                }
                state.snapTo(target)
                backEdge = null
            }
            (seen - stack.toSet() - TABS.values.toSet()).forEach {
                holder.removeState(it)
                seen -= it
            }
        }
    }
    val rise = with(LocalDensity.current) { RvMotion.axisShift.roundToPx() }
    val push = with(LocalDensity.current) { RvMotion.pushShift.roundToPx() }
    val margin = with(LocalDensity.current) { RvMotion.backMargin.roundToPx() }
    SharedTransitionLayout(modifier) {
        transition.AnimatedContent(transitionSpec = { backEdge?.let { back(motion, rise, margin, it) } ?: move(motion, rise, push, stack.first()) }, contentKey = { it.last() }) { shown ->
            val shared = remember(this) { RvShared(this@SharedTransitionLayout, this, RvMotion.PUSH_MS) }
            CompositionLocalProvider(LocalRvShared provides shared) {
                if (shown == HOMES) {
                    // A home's route pushed as a page (設定 over 活動) is that page's while it is in the move.
                    val homes = TABS.values.filter { it == stack.first() || (it !in transition.currentState && it !in transition.targetState) }
                    RvKept(homes, stack.first(), warm.value, { warm.value = false }, { TABS.values.indexOf(it) }) { home -> holder.SaveableStateProvider(home) { page(home) } }
                } else {
                    seen += shown.last()
                    holder.SaveableStateProvider(shown.last()) { page(shown.last()) }
                }
            }
        }
    }
}

/**
 * The move's state for [stack]: the stack, or [HOMES] on a tab home, whichever it is. The homes are one state, so a
 * switch between them starts no move: the move's content draws the home on [stack] (its first route) and keeps the
 * others composed.
 */
private fun moved(stack: List<String>): List<String> = if (stack.size == 1) HOMES else stack

/** The move's one state for every tab home ([moved]); no route has its name. */
private val HOMES = listOf("")

/**
 * A move from [initialState] to [targetState], [home] being the tab home the stack is on now: none when the tab changes
 * (from a page to another tab's home, or to a page on another tab); the search page's rise of [rise] px when it is the
 * page pushed or popped; else the push of [push] px.
 */
private fun AnimatedContentTransitionScope<List<String>>.move(motion: RvMotionScale, rise: Int, push: Int, home: String): ContentTransform {
    val from = initialState
    val to = targetState
    val tab = when {
        to == HOMES -> from.first() != home
        from == HOMES -> false
        else -> from.first() != to.first()
    }
    return when {
        motion.instant || tab -> EnterTransition.None togetherWith ExitTransition.None
        to.last() == SEARCH || from.last() == SEARCH -> rvSearchMove(motion, rise, forward = to.size > from.size)
        else -> rvPushMove(motion, push, forward = to != HOMES && (from == HOMES || to.size > from.size))
    }
}

/** A predictive back from [edge]: the search page sinks as on a plain back; every other page shows [rvBackPreview]. */
private fun AnimatedContentTransitionScope<List<String>>.back(motion: RvMotionScale, rise: Int, margin: Int, edge: Int): ContentTransform = when {
    motion.instant -> EnterTransition.None togetherWith ExitTransition.None
    initialState.last() == SEARCH -> rvSearchMove(motion, rise, forward = false)
    else -> rvBackPreview(motion, margin, edge)
}

/** [RvFrames]' name for the move from [from] to [to]: `tab`, or `push-` or `pop-` and the route of the page that moves. */
private fun stackGesture(from: List<String>, to: List<String>): String = when {
    from != HOMES && to != HOMES && from.first() != to.first() -> "tab"
    to == HOMES -> "pop-" + from.last().substringBefore(':')
    from == HOMES || to.size > from.size -> "push-" + to.last().substringBefore(':')
    else -> "pop-" + from.last().substringBefore(':')
}
