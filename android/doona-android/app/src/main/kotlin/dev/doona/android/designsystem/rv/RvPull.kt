package dev.doona.android.designsystem.rv

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 活動's pull-down to the node picker (ARCH D30), as Revolut's home pull: never deaf to the finger.
 *
 * While 活動 is at its top a downward drag is [opening]: 活動 stays where it is and blurs and washes out toward the page
 * as the finger travels ([look]), all but its 節點 pill, the picker's [anchor], which stays sharp and grows a little.
 * Past the threshold a haptic tick says letting go now opens; letting go where momentum would carry the pull past the
 * threshold commits, as a tap on the pill does: the picker's page grows out of the pill on a spring that carries the
 * finger's speed ([shown] runs a little past 1, [RvMotion.OPEN_DAMPING], and comes to rest there), with a confirming
 * tick once it rests. Back (or the system's predictive back, which the page follows), the back disc, or [closing], a pull down at
 * the picker's top, run it back into the pill in the same time. A touch while it is on its way in or out catches it; the
 * finger then moves it, and letting go settles it where momentum would carry it.
 * Whether it is open survives a pushed page, the activity's recreation and a change of the animation scale ([motion]).
 */
@Stable
internal class RvPullState(open: Boolean, private val scope: CoroutineScope, motion: RvMotionScale, px: RvPullPx, private val haptic: HapticFeedback) {
    /**
     * The animation scale its settling follows: kept up to date by [rememberRvPullState], so that turning animations
     * off or on leaves an open picker open.
     */
    var motion = motion

    /** How far the picker has come out of the pill, in time: 0 on 活動, 1 open; the way out runs a little past 1. */
    val shown = Animatable(if (open) 1f else 0f).apply { updateBounds(lowerBound = 0f) }

    /** Committed and not on its way back: the picker takes back, and 活動 no pull. */
    var open by mutableStateOf(open)
        private set

    /** The screen's height in pixels: what a finger that catches the picker moves it against. */
    var height by mutableFloatStateOf(0f)

    /** 活動's 節點 pill in the window, unscaled ([rvPullAnchor]): the hole in the wash, and where the picker grows from. */
    var anchor by mutableStateOf(Rect.Zero)

    /**
     * 活動's pull: 活動 blurs and washes out with it; let go with it projected past the threshold, the picker opens at
     * the speed the finger moved [look] (its progress runs from 0 to 1 over the travel from the dead zone to the threshold).
     */
    val opening = RvStretch(scope, { this.motion }, px, enabled = { !this.open && !moving }, onCommit = { reveal(it / (px.commit - px.dead)) }, gesture = "pull")

    /** The picker's pull down at its top: let go past the threshold, the picker closes. */
    val closing = RvStretch(scope, { this.motion }, px, enabled = { this.open && !moving }, onCommit = { close() }, gesture = "pull-close")

    /** A finger (or a back gesture) holds the picker part way; [moved] once it has dragged it. */
    private var held by mutableStateOf(false)
    private var moved = false
    private var backFrom = 1f

    /** On its way in or out, or held: a touch anywhere catches it. */
    val moving: Boolean get() = shown.isRunning || held

    /**
     * Draw the picker: from a reveal until a close has run all the way back. A state of its own, set only there, so
     * that composition, which reads it, hears of it only when it flips. Worked out from [shown] as `open || shown > 0`,
     * it read [shown] on every frame of a close (where [open] is already false) and composed the whole picker again
     * each frame, about 100 ms a frame in a debug build.
     */
    var drawn by mutableStateOf(open)
        private set

    /**
     * Composed, shown or not: from [warmUp], as soon as 活動 is pulled, or from a reveal, and kept from then on. On the
     * phone composing the picker took the reveal's first frame 45 ms and disposing it the close's last 24 ms; composed
     * while the finger pulls (a row a frame) and kept, neither falls in a frame that moves. Not [drawn], it is measured
     * but not placed: not drawn, not touched, and hidden from accessibility. Not composed before a pull, so a page pushed
     * over an unpulled 活動 does not dispose it with 活動.
     */
    var warm by mutableStateOf(open)
        private set

    /** Composes the picker ahead, hidden. */
    fun warmUp() {
        warm = true
    }

    /**
     * How far 活動 is blurred and washed out, and how far its 節點 pill has grown: the pull's progress, then how far
     * the picker is out (not past 1 as it lands).
     */
    val look: Float get() = maxOf(opening.progress, shown.value.coerceAtMost(1f))

    /**
     * Opens the picker: its page springs out of the pill from wherever it is, [rate] ([shown] a second) carried on;
     * settled open, not caught nor turned round on the way, it ticks if [confirm].
     */
    fun reveal(rate: Float = 0f, confirm: Boolean = true) {
        open = true
        drawn = true
        warm = true
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            RvFrames.begin(REVEAL)
            try {
                shown.animateTo(1f, motion.settle(RvMotion.REVEAL_MS, FRACTION, RvMotion.OPEN_DAMPING), rate)
                if (confirm) haptic.performHapticFeedback(HapticFeedbackType.Confirm)
            } finally {
                RvFrames.end(REVEAL)
            }
        }
    }

    /** Back into the pill the way it came, from wherever it is. */
    fun close() {
        open = false
        held = false
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            RvFrames.begin(CLOSE)
            try {
                // At animator scale 0 it is gone in this frame: an animation, even a snap, would end in the next one.
                if (motion.instant) shown.snapTo(0f) else shown.animateTo(0f, motion.tween(RvMotion.REVEAL_MS, BACK))
                // All the way back, not caught nor turned round on the way (either cancels the animation above).
                drawn = false
            } finally {
                RvFrames.end(CLOSE)
            }
        }
    }

    fun grab() {
        RvFrames.begin(GRAB)
        held = true
        moved = false
        scope.launch(start = CoroutineStart.UNDISPATCHED) { shown.stop() }
    }

    fun drag(dy: Float) {
        moved = true
        // Caught past 1 as it lands, it stays where it is rather than jump in.
        scope.launch(start = CoroutineStart.UNDISPATCHED) { shown.snapTo((shown.value + dy / height.coerceAtLeast(1f)).coerceIn(0f, maxOf(1f, shown.value))) }
    }

    /** Lets the picker go: a touch that did not drag sends it on its way; otherwise where momentum would carry it decides. */
    fun letGo(velocity: Float) {
        RvFrames.end(GRAB)
        held = false
        val opens = if (moved) shown.value + velocity * RvMotion.PROJECTION_S / height.coerceAtLeast(1f) >= HALF else open
        if (opens) reveal(velocity / height.coerceAtLeast(1f)) else close()
    }

    /** The system's back gesture started: the picker will follow it back from where it is. */
    fun backStarted() {
        held = true
        backFrom = shown.value
        scope.launch(start = CoroutineStart.UNDISPATCHED) { shown.stop() }
    }

    fun backProgress(progress: Float) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) { shown.snapTo(backFrom * (1f - progress)) }
    }

    /** A cancelled back gesture: the picker goes back to open, with no tick (nothing was done). */
    fun backCancelled() {
        held = false
        reveal(confirm = false)
    }

    private companion object {
        const val FRACTION = 0.001f
        const val HALF = 0.5f
        const val REVEAL = "reveal"
        const val CLOSE = "close"
        const val GRAB = "picker-grab"

        /** The close's curve: Material's emphasized decelerate run backwards in time, so the page goes back in fast. */
        val BACK = Easing { 1f - RvMotion.Emphasized.transform(1f - it) }
    }
}

/** The pull-down's state, the picker [open] at first or not; afterwards whatever it was when the activity went. */
@Composable
internal fun rememberRvPullState(open: Boolean = false): RvPullState {
    val motion = Rv.motion
    val scope = rememberCoroutineScope()
    val px = with(LocalDensity.current) { RvPullPx(RvMotion.pullCommit.toPx(), RvMotion.pullDead.toPx(), RvMotion.pullGive.toPx()) }
    val haptic = LocalHapticFeedback.current
    val saver = Saver<RvPullState, Boolean>({ it.open }, { RvPullState(it, scope, motion, px, haptic) })
    // Not keyed on the scale: a new state would close an open picker. A plain field, read only when a settle starts.
    return rememberSaveable(saver = saver) { RvPullState(open, scope, motion, px, haptic) }.also { it.motion = motion }
}

/**
 * What 活動 shows of the pull: the [progress] its 節點 pill follows, [open], what a tap on the pill does (the pull's
 * release), and [anchor], told where the pill is.
 */
@Immutable
internal class RvPullLook(val progress: () -> Float, val open: (() -> Unit)?, val anchor: (Rect) -> Unit = {}) {
    companion object {
        val None = RvPullLook({ 0f }, null)
    }
}

/** What the picker does with the pull: [close] it, move its list by [stretch]. */
@Immutable
internal class RvPickerMotion(val close: () -> Unit, val stretch: () -> Float)

/**
 * 活動 with the node picker it pulls down over it, as Revolut's home: 活動 never moves; as it is pulled it blurs and
 * washes out toward the page, its 節點 pill sharp, and the picker's page then grows out of the pill ([scaleOut]).
 */
@Composable
internal fun RvPullDown(state: RvPullState, activity: @Composable (RvPullLook) -> Unit, picker: @Composable (RvPickerMotion) -> Unit) {
    PullBack(state)
    ThresholdTick(state.opening)
    ThresholdTick(state.closing)
    WarmUp(state)
    val look = remember(state) { RvPullLook({ state.look }, { state.reveal() }, { state.anchor = it }) }
    // One motion, kept: a new one would make the picker compose again whenever this does.
    val motion = remember(state) { RvPickerMotion({ state.close() }, { state.closing.pulled }) }
    // 活動's glass records where 活動, and so this box, sits in the window: the pill's place, given in the window, less that.
    val blurred = rememberRvGlass()
    val hole = remember { Path() }
    val page = Rv.colors.page
    val sized = Modifier.onSizeChanged { state.height = it.height.toFloat() }
    Box(Modifier.fillMaxSize().then(sized).then(state.opening.catching).then(state.opening.nested)) {
        Box(Modifier.fillMaxSize().rvGlassSource(blurred)) { activity(look) }
        // The pull's frames draw 活動 again only as a texture: 活動 itself records nothing while it holds still under the
        // pull, and the GPU blurs its quarter-size copy again at the pull's radius.
        // The pill stays sharp only until the page comes out: the page fades in over it, and would show it through.
        Box(Modifier.fillMaxSize().drawBehind { wash(blurred, if (state.shown.value > 0f) Rect.Zero else state.anchor.translate(-blurred.origin), state.look, hole, page) })
        if (state.warm) PickerBox(state, Modifier.graphicsLayer { scaleOut(state.shown.value, state.anchor.translate(-blurred.origin)) }) { picker(motion) }
        if (state.moving) GrabLayer(state)
    }
}

/**
 * The pull's anchor, 活動's 節點 pill: it tells [look] where it is in the window, unscaled (measured outside its own
 * layer), and grows by [RvMotion.ANCHOR_GROW] as the pull's progress runs to 1, as the hole round it does.
 */
internal fun Modifier.rvPullAnchor(look: RvPullLook): Modifier = onGloballyPositioned { look.anchor(it.boundsInRoot()) }.graphicsLayer {
    val grow = 1f + RvMotion.ANCHOR_GROW * look.progress()
    scaleX = grow
    scaleY = grow
}

/**
 * 活動 [blurred] by [look] of the glass's radius and washed toward the [page] colour by [look] of [RvMotion.PULL_WASH],
 * everywhere but the [anchor] pill grown by [RvMotion.ANCHOR_GROW] of [look] about its centre, through which the sharp
 * 活動 shows; [hole] is the pill's outline, kept between frames. The blur grows with the pull: no sharp and blurred
 * copies laid over each other.
 */
private fun DrawScope.wash(blurred: RvGlass, anchor: Rect, look: Float, hole: Path, page: Color) {
    val small = blurred.shrunk
    if (look <= 0f || small.width == 0 || small.height == 0) return
    with(blurred) { blurBy(look) }
    val grow = 1f + RvMotion.ANCHOR_GROW * look
    val halfWidth = anchor.width * grow / 2f
    val halfHeight = anchor.height * grow / 2f
    val center = anchor.center
    hole.rewind()
    hole.addRoundRect(RoundRect(center.x - halfWidth, center.y - halfHeight, center.x + halfWidth, center.y + halfHeight, CornerRadius(halfHeight)))
    clipPath(hole, ClipOp.Difference) {
        scale(blurred.size.width / small.width.toFloat(), blurred.size.height / small.height.toFloat(), Offset.Zero) { drawLayer(blurred.blurred) }
        drawRect(page, alpha = RvMotion.PULL_WASH * look)
    }
}

/**
 * The picker's page [shown] of the way out of the [anchor] pill: scaled about the pill's centre from the pill's width
 * to the screen's, and fading in with it; past 1, as it lands, a little larger, [RvMotion.OPEN_OVER] at most. Open, it
 * is a plain layer.
 */
private fun GraphicsLayerScope.scaleOut(shown: Float, anchor: Rect) {
    if (shown == 1f || size.width <= 0f) return
    val scale = lerp(anchor.width / size.width, 1f, shown).coerceAtMost(1f + RvMotion.OPEN_OVER)
    scaleX = scale
    scaleY = scale
    transformOrigin = TransformOrigin(anchor.center.x / size.width, anchor.center.y / size.height)
    alpha = shown.coerceAtMost(1f)
}

/**
 * The picker, with its own pull down at the top to close it. Until it is [RvPullState.drawn] its content is measured and
 * not placed, so nothing draws it, no touch reaches it nor its pull, its semantics are cleared, and its rows follow no latency test or
 * update (a busy bar would run in each) and still come in one a frame.
 */
@Composable
private fun PickerBox(state: RvPullState, modifier: Modifier, content: @Composable () -> Unit) {
    val drawn = state.drawn
    val shown = remember(state) { { state.drawn } }
    // Hidden, it is still laid out over 活動, scaled round the pill: it must not take 活動's touches.
    val touch = if (drawn) state.closing.catching.then(state.closing.nested) else Modifier.clearAndSetSemantics {}
    Layout(
        {
            CompositionLocalProvider(
                LocalRvShown provides shown,
                LocalRvTesting provides (drawn && LocalRvTesting.current),
                LocalRvTestingNodes provides if (drawn) LocalRvTestingNodes.current else emptySet(),
                LocalRvUpdating provides if (drawn) LocalRvUpdating.current else emptySet(),
                content = content,
            )
        },
        modifier.fillMaxSize().then(touch),
    ) { measurables, constraints ->
        // As a Box lays out its content, at its top start, but placed only while shown.
        val placeables = measurables.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        val width = placeables.maxOfOrNull { it.width }?.coerceAtLeast(constraints.minWidth) ?: constraints.minWidth
        val height = placeables.maxOfOrNull { it.height }?.coerceAtLeast(constraints.minHeight) ?: constraints.minHeight
        layout(width, height) { if (shown()) placeables.forEach { it.placeRelative(0, 0) } }
    }
}

/**
 * Whether the content is on screen: the picker composed ahead is not until it is revealed. Its rows come in one a frame
 * while hidden, and a shared element there takes part only while shown.
 */
internal val LocalRvShown = staticCompositionLocalOf<() -> Boolean> { { true } }

/** The subscriptions being updated: their rows show [RvBusy] where what is left would be. */
internal val LocalRvUpdating = compositionLocalOf { emptySet<String>() }

/** Composes the picker ahead, hidden, at 活動's pull's first pixel: by the time the pull commits its rows are in. */
@Composable
private fun WarmUp(state: RvPullState) {
    LaunchedEffect(state) {
        if (state.warm) return@LaunchedEffect
        snapshotFlow { state.opening.pulled > 0f }.first { it }
        state.warmUp()
    }
}

/** Over everything while the picker moves or is held: a touch catches it, the finger moves it 1:1, letting go settles it. */
@Composable
private fun GrabLayer(state: RvPullState) {
    val drag = rememberDraggableState { state.drag(it) }
    Box(Modifier.fillMaxSize().draggable(drag, Orientation.Vertical, startDragImmediately = true, onDragStarted = { state.grab() }, onDragStopped = { state.letGo(it) }))
}

/**
 * Back while the picker is open, or on its way in, takes it back; the system's predictive back moves it with the gesture,
 * with animations off too, as a drag does: the finger places it, and the close or the return that follows is
 * instant then (owner item a11y-pull).
 */
@Composable
private fun PullBack(state: RvPullState) {
    PredictiveBackHandler(enabled = state.open) { events ->
        try {
            var started = false
            events.collect {
                if (!started) state.backStarted()
                started = true
                state.backProgress(it.progress)
            }
            state.close()
        } catch (e: CancellationException) {
            state.backCancelled()
            throw e
        }
    }
}

/** One haptic tick each time [stretch] crosses its threshold on the way out; none on the way back. */
@Composable
private fun ThresholdTick(stretch: RvStretch) {
    val haptic = LocalHapticFeedback.current
    LaunchedEffect(stretch) { snapshotFlow { stretch.armed }.collect { if (it) haptic.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate) } }
}
