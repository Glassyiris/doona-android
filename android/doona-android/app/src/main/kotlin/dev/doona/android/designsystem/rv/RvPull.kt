package dev.doona.android.designsystem.rv

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.tanh

/**
 * 活動's pull-down to the node picker (ARCH D30), as the notification shade: never deaf to the finger.
 *
 * While 活動 is at its top a downward drag is [opening]: from its first pixel ([placed]) the nodes page comes down from
 * the screen's top as one page, header and all, its foot ([edge]) under the finger; 活動 recedes and dims as it comes
 * ([depth]). Past the threshold a haptic tick says letting go now opens; letting go where momentum would carry the pull
 * past the threshold commits, as a tap on 活動's 節點 pill does: [shown] springs on to 1 from where the finger left it,
 * carrying its velocity, lands a little past the screen's foot ([RvMotion.DROP_DAMPING]) and comes to rest, with a
 * confirming tick. Back (or the system's predictive back, which the page follows up), the back disc, or [closing], a
 * pull down at the page's top, run it back up in about [RvMotion.RETURN_MS], with no overshoot and no tick. A touch while
 * it is on its way in or out catches it; the finger then moves it, and letting go settles it where momentum would carry it.
 * Whether it is open survives a pushed page, the activity's recreation and a change of the animation scale ([motion]).
 */
@Stable
internal class RvPullState(open: Boolean, private val scope: CoroutineScope, motion: RvMotionScale, private val px: RvPullPx, private val haptic: HapticFeedback) {
    /**
     * The animation scale its settling follows: kept up to date by [rememberRvPullState], so that turning animations
     * off or on leaves an open picker open.
     */
    var motion = motion

    /** How far the page has come down: 0 on 活動, 1 open; the drop runs a little past 1 before it rests there. */
    val shown = Animatable(if (open) 1f else 0f).apply { updateBounds(lowerBound = 0f) }

    /** Committed and not on its way back: the picker takes back, and 活動 no pull. */
    var open by mutableStateOf(open)
        private set

    /** The screen's height in pixels: the page's whole way down. */
    var height by mutableFloatStateOf(0f)

    /** 活動's pull: the picker follows it to its full height; let go with it projected past the threshold, the picker opens. */
    val opening = RvStretch(scope, { this.motion }, px, enabled = { !this.open && !moving }, onCommit = ::reveal, gesture = "pull", bound = { maxOf(height, px.commit) })

    /** The picker's pull down at its top: let go past the threshold, the picker closes. */
    val closing = RvStretch(scope, { this.motion }, px, enabled = { this.open && !moving }, onCommit = { close(-it) }, gesture = "pull-close")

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
     * Placed on screen: [drawn], or while 活動's pull brings the picker down before it commits. Derived, so what reads it
     * hears only of a flip, not of each frame of the pull.
     */
    val placed by derivedStateOf { drawn || opening.pulled > 0f }

    /**
     * The page's foot, in pixels down the screen: from the screen's top it reaches the finger over the dead zone
     * ([RvPullPx.dead]), then stays under it, never past the screen's foot.
     */
    val edge: Float get() {
        val pulled = opening.pulled
        val caught = (pulled / px.dead).coerceAtMost(1f)
        return ((opening.downY + pulled) * caught).coerceIn(0f, height)
    }

    /** The page's whole way: the screen's height. */
    private val span: Float get() = height.coerceAtLeast(1f)

    /** How far the finger has brought the page, 0 to 1, as [reach] counts it. */
    private fun pulledReach(): Float = edge / span

    /**
     * How far the page is down: [shown], or how far the finger has brought its foot while it holds it short of a reveal;
     * 1 with the foot at the screen's, a little more as the drop lands.
     */
    val reach: Float get() = maxOf(shown.value, pulledReach())

    /**
     * How far 活動 has receded under the picker, 0 to 1: full by half the [reach], eased, as the notification shade's
     * blur and wallpaper zoom follow its expansion (ShadeInterpolation.getNotificationScrimAlpha).
     */
    val depth: Float get() = RvMotion.Standard.transform((reach * 2f).coerceAtMost(1f))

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

    /** Whether 活動 is covered: the pull's progress, then how far the page is down. */
    val look: Float get() = maxOf(opening.progress, shown.value)

    /** Drops the page, carrying a downward [velocity] in pixels per second; it lands with a confirming tick. */
    fun reveal(velocity: Float = 0f) = drop(velocity, confirm = true)

    /** Brings the page down from wherever it is; a drop that lands, not caught nor turned round, ticks if [confirm]. */
    private fun drop(velocity: Float, confirm: Boolean) {
        open = true
        drawn = true
        warm = true
        // The picker has already come down with the finger, so the reveal takes over from that distance.
        val from = if (height > 0f) pulledReach().coerceIn(0f, 1f) else null
        if (from != null) opening.clear()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            from?.let { shown.snapTo(it) }
            RvFrames.begin(REVEAL)
            try {
                shown.animateTo(1f, motion.settle(RvMotion.REVEAL_MS, FRACTION, RvMotion.DROP_DAMPING), velocity / span)
                if (confirm) haptic.performHapticFeedback(HapticFeedbackType.Confirm)
            } finally {
                RvFrames.end(REVEAL)
            }
        }
    }

    /** Back up to 活動 the way it came, from wherever it is; [velocity] in pixels per second, downward positive. */
    fun close(velocity: Float = 0f) {
        open = false
        held = false
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            RvFrames.begin(CLOSE)
            try {
                // At animator scale 0 it is gone in this frame: an animation, even a snap, would end in the next one.
                if (motion.instant) shown.snapTo(0f) else shown.animateTo(0f, motion.settle(RvMotion.RETURN_MS, FRACTION), velocity / span)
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
        // Caught past the screen's foot as the drop lands, it stays where it is rather than jump up.
        scope.launch(start = CoroutineStart.UNDISPATCHED) { shown.snapTo((shown.value + dy / span).coerceIn(0f, maxOf(1f, shown.value))) }
    }

    /** Lets the picker go: a touch that did not drag sends it on its way; otherwise where momentum would carry it decides. */
    fun letGo(velocity: Float) {
        RvFrames.end(GRAB)
        held = false
        val opens = if (moved) shown.value + velocity * RvMotion.PROJECTION_S / span >= HALF else open
        if (opens) reveal(velocity) else close(velocity)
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

    /** A cancelled back gesture: the page goes back down, with no tick (nothing was done). */
    fun backCancelled() {
        held = false
        drop(0f, confirm = false)
    }

    private companion object {
        const val FRACTION = 0.001f
        const val HALF = 0.5f
        const val REVEAL = "reveal"
        const val CLOSE = "close"
        const val GRAB = "picker-grab"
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

/** What 活動 shows of the pull: its [progress], and [open], what a tap on 活動's 節點 pill does (the pull's release). */
@Immutable
internal class RvPullLook(val progress: () -> Float, val open: (() -> Unit)?) {
    companion object {
        val None = RvPullLook({ 0f }, null)
    }
}

/** What the picker does with the pull: [close] it, move its list by [stretch]. */
@Immutable
internal class RvPickerMotion(val close: () -> Unit, val stretch: () -> Float)

/**
 * 活動 with the node picker it pulls down over it as one page, header and all, its foot under the finger: the page
 * comes down from the screen's top, and 活動 recedes to [RvMotion.PUSH_ZOOM] with [RvSize.cardRadius] corners over
 * black and dims, on the same progress both ways.
 */
@Composable
internal fun RvPullDown(state: RvPullState, activity: @Composable (RvPullLook) -> Unit, picker: @Composable (RvPickerMotion) -> Unit) {
    PullBack(state)
    ThresholdTick(state.opening)
    ThresholdTick(state.closing)
    WarmUp(state)
    val look = remember(state) { RvPullLook({ state.look }, { state.reveal() }) }
    // One motion, kept: a new one would make the picker compose again whenever this does.
    val motion = remember(state) { RvPickerMotion({ state.close() }, { state.closing.pulled }) }
    val over = with(LocalDensity.current) { RvMotion.dropOver.toPx() }
    val surface = Modifier.graphicsLayer { translationY = dropOffset(state.reach, state.height, over) }
    Box(Modifier.fillMaxSize().onSizeChanged { state.height = it.height.toFloat() }.then(state.opening.catching).then(state.opening.nested)) {
        // What 活動's corners and edges open onto as it recedes, as under an iOS sheet.
        if (state.placed) Box(Modifier.fillMaxSize().background(Color.Black))
        Box(Modifier.fillMaxSize().graphicsLayer { recede(state.depth) }) { activity(look) }
        if (state.placed) {
            // The dim is a layer's alpha, so its frames redraw nothing: drawn, it made this box, 活動 and its bars
            // with their glass, record again on every frame of the sheet.
            Box(
                Modifier.fillMaxSize().graphicsLayer {
                    alpha = RvMotion.DIM * state.depth
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                }.background(Color.Black),
            )
        }
        if (state.warm) PickerBox(state, surface) { picker(motion) }
        if (state.moving) GrabLayer(state)
    }
}

/**
 * The page's offset down the screen [reach] of the way down a [height] tall screen: its foot at the screen's top at 0,
 * at the screen's foot at 1; past 1, as the drop lands, it eases toward [over] pixels further and no more.
 */
private fun dropOffset(reach: Float, height: Float, over: Float): Float {
    val past = (reach - 1f) * height
    return if (past <= 0f) past else over * tanh(past / over)
}

/**
 * 活動 [depth] of the way back under the picker: smaller, toward [RvMotion.PUSH_ZOOM], its corners rounded once it
 * moves. At rest a plain layer, as before the pull.
 */
private fun GraphicsLayerScope.recede(depth: Float) {
    val scale = 1f - (1f - RvMotion.PUSH_ZOOM) * depth
    scaleX = scale
    scaleY = scale
    clip = depth > 0f
    shape = if (depth > 0f) RECEDED else RectangleShape
}

/** 活動's shape as it recedes: a card's. */
private val RECEDED = RoundedCornerShape(RvSize.cardRadius)

/**
 * The picker, with its own pull down at the top to close it. Until it is [RvPullState.placed] it is measured and not
 * placed, so nothing draws it; until it is [RvPullState.drawn] no touch reaches its pull, its semantics are cleared, and
 * its rows follow no latency test or update (a busy bar would run in each) and still come in one a frame.
 */
@Composable
private fun PickerBox(state: RvPullState, modifier: Modifier, content: @Composable () -> Unit) {
    val drawn = state.drawn
    val shown = remember(state) { { state.drawn } }
    val placed = remember(state) { { state.placed } }
    // Not yet drawn, it is still laid out over 活動: it must not take 活動's touches.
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
        layout(width, height) { if (placed()) placeables.forEach { it.placeRelative(0, 0) } }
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
