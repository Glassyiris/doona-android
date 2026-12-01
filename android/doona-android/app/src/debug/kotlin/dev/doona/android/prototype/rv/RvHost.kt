package dev.doona.android.prototype.rv

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import dev.doona.android.app.RvKept
import dev.doona.android.app.RvUnder
import dev.doona.android.app.rvBackSpec
import dev.doona.android.app.rvPushMove
import dev.doona.android.app.rvPushSpring
import dev.doona.android.app.rvSearchMove
import dev.doona.android.designsystem.rv.LocalRvShared
import dev.doona.android.designsystem.rv.Rv
import dev.doona.android.designsystem.rv.RvFrames
import dev.doona.android.designsystem.rv.RvHeroSwipe
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.designsystem.rv.RvMotionScale
import dev.doona.android.designsystem.rv.RvShared
import dev.doona.android.designsystem.rv.RvSteadyLocals
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** The motion options the owner compares; the default is H0. */
@Immutable
internal data class RvMotionOptions(
    val hero: RvHeroSwipe = RvHeroSwipe.Off,
)

/**
 * The sample's pages: [stack] (routes, the tab home first, the page on top last), each drawn by [page] with its saved
 * state kept while it is on the stack, on the page's background. The pages under the one on top stay composed out of
 * sight ([RvUnder]), so back brings each back as it was instead of composing it again. A push or a pop moves as the app's ([rvPushMove]); a
 * switch between tab homes slides as the app's: the homes share one place in the move ([HOMES]), which keeps each home
 * composed and slides between them ([RvKept]), in the nav's order ([TABS]). Android's predictive back seeks the pop
 * ([rvBackSpec]) with the gesture, so the page follows the finger; releasing past the system's threshold calls [onBack]
 * and the pop runs on from there, and a cancelled gesture runs the pop back to the page and leaves the stack as it was.
 * With [onTab], a horizontal drag moves between the homes and back on a home other than 活動 slides to 活動 with the
 * gesture, as the app's ([RvKept]); on 活動 back is left to the system.
 */
@Composable
internal fun RvStackHost(stack: List<String>, onBack: () -> Unit, modifier: Modifier = Modifier, onTab: ((String) -> Unit)? = null, page: @Composable (String) -> Unit) {
    val motion = Rv.motion
    val holder = rememberSaveableStateHolder()
    val state = remember { SeekableTransitionState(moved(stack)) }
    val transition = rememberTransition(state, label = "stack")
    // Whether a back gesture is under way; its progress is not state: each event seeks the transition directly, so the host composes nothing for it.
    var seeking by remember { mutableStateOf(false) }
    // Whether the move is a back gesture's, previewed or committed, which the finger scrubs.
    var backing by remember { mutableStateOf(false) }
    // Every page drawn so far: one off the stack starts afresh next time; the homes keep their state.
    val seen = remember { mutableSetOf<String>() }
    // Each state's page, kept by its route (the homes' by HOMES'), so it moves between the move's states and the pages
    // kept under the top one ([RvUnder]) as it is, instead of being composed again.
    val kept = remember { mutableMapOf<String, @Composable (List<String>) -> Unit>() }
    val warm = remember { mutableStateOf(true) }
    PredictiveBackHandler(enabled = stack.size > 1) { events ->
        try {
            seeking = true
            events.collect {
                backing = true
                state.seekTo(it.progress, moved(stack.dropLast(1)))
            }
            // The pop runs on with the preview's move until it lands ([backing] is cleared there).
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
                    backing = false
                }
            } else if (state.targetState != target) {
                // A cancelled back gesture: the pop runs back from where the finger left it, then the page is at rest.
                if (!motion.instant) {
                    val ms = (state.fraction * RvMotion.TAB_MS).roundToInt()
                    Animatable(state.fraction).animateTo(0f, tween(ms, easing = LinearEasing)) { launch { state.seekTo(value) } }
                }
                state.snapTo(target)
                backing = false
            }
            (seen - stack.toSet() - TABS.values.toSet()).forEach {
                holder.removeState(it)
                seen -= it
                kept -= it
            }
        }
    }
    val rise = with(LocalDensity.current) { RvMotion.axisShift.roundToPx() }
    val now by rememberUpdatedState(stack)
    val tabs by rememberUpdatedState(onTab)
    val draw by rememberUpdatedState(page)
    val pageOf = { moved: List<String> ->
        kept.getOrPut(moved.last()) {
            movableContentOf { shown: List<String> ->
                if (shown != HOMES) seen += shown.last()
                RvSteadyLocals { StackPage(shown, now, transition, holder, warm, tabs, draw) }
            }
        }
    }
    SharedTransitionLayout(modifier) {
        transition.AnimatedContent(transitionSpec = { move(motion, rise, stack.first(), if (backing) motion.rvBackSpec() else motion.rvPushSpring()) }, contentKey = { it.last() }) { shown ->
            val shared = remember(this) { RvShared(this@SharedTransitionLayout, this, RvMotion.TAB_MS) }
            CompositionLocalProvider(LocalRvShared provides { shared }) {
                val from = transition.currentState
                val to = transition.targetState
                // The page the move goes to keeps the pages under it composed, but for the one the move leaves, which
                // draws them; a page the move has left draws nothing, in the frame the page on top takes it.
                // Only routes still on the stack (one a change took off may have lost its data), and not the homes
                // while their home is also a page on it.
                val under = (1 until to.size).map { moved(to.take(it)) }.filter { it != from && if (it == HOMES) now.first() !in now.drop(1) else it.last() in now }
                if (shown == to) RvUnder(under) { pageOf(it)(it) }
                if (shown == from || shown == to) pageOf(shown)(shown)
            }
        }
    }
}

/**
 * [shown]'s page, on the page's background, so a page sliding over another hides it: the homes ([RvKept]), [stack]'s
 * home drawn, or the page on top of its route.
 */
@Composable
private fun StackPage(
    shown: List<String>,
    stack: List<String>,
    transition: Transition<List<String>>,
    holder: SaveableStateHolder,
    warm: MutableState<Boolean>,
    onTab: ((String) -> Unit)?,
    page: @Composable (String) -> Unit,
) = Box(Modifier.background(Rv.colors.page), propagateMinConstraints = true) {
    if (shown == HOMES) {
        // A home's route pushed as a page (設定 over 活動) is that page's while it is in the move.
        val homes = TABS.values.filter { it == stack.first() || (it !in transition.currentState && it !in transition.targetState) }
        val back = ACTIVITY.takeIf { onTab != null && stack.size == 1 }
        RvKept(homes, stack.first(), warm.value, { warm.value = false }, { TABS.values.indexOf(it) }, back, onTab) { home -> holder.SaveableStateProvider(home) { page(home) } }
    } else {
        holder.SaveableStateProvider(shown.last()) { page(shown.last()) }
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
 * page pushed or popped, predictive back or not; else the push on [spec].
 */
private fun AnimatedContentTransitionScope<List<String>>.move(motion: RvMotionScale, rise: Int, home: String, spec: FiniteAnimationSpec<IntOffset>): ContentTransform {
    val from = initialState
    val to = targetState
    val tab = when {
        to == HOMES -> from.first() != home
        from == HOMES -> false
        else -> from.first() != to.first()
    }
    return when {
        motion.instant || tab -> EnterTransition.None togetherWith ExitTransition.None
        (if (to.size > from.size) to else from).last() == SEARCH -> rvSearchMove(motion, rise, forward = to.size > from.size)
        else -> rvPushMove(spec, forward = to != HOMES && (from == HOMES || to.size > from.size))
    }
}

/** [RvFrames]' name for the move from [from] to [to]: `tab`, or `push-` or `pop-` and the route of the page that moves. */
private fun stackGesture(from: List<String>, to: List<String>): String = when {
    from != HOMES && to != HOMES && from.first() != to.first() -> "tab"
    to == HOMES -> "pop-" + from.last().substringBefore(':')
    from == HOMES || to.size > from.size -> "push-" + to.last().substringBefore(':')
    else -> "pop-" + from.last().substringBefore(':')
}
