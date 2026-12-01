package dev.doona.android.designsystem.rv

import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.FrameRateCategory
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.InfiniteAnimationPolicy
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.preferredFrameRate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import dev.doona.android.R
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Every duration and easing of the sample's motion, in one place (brief rv-motion). Revolut's measured values where there
 * are any: press about 60 ms, nav collapse about 130 ms, a push at once (here a slide, as a tab switch's, [TAB_MS]), a theme cross-fade
 * 330 ms, the pull-down's reveal about 700 ms and return about 400 ms, decelerating with no overshoot, a long press at
 * about 500 ms. Every animation reads them through [RvMotionScale], which makes each instant at animator scale 0.
 */
internal object RvMotion {
    /** The state layer under a finger comes up, and goes, in about 60 ms (measured); a press's shrink lands as fast. */
    const val PRESS_MS = 60

    /**
     * However short the tap, a press stays down this long after the finger came down before it goes, so it is seen (the
     * owner on mo7: 「點擊按鈕沒看到動畫呀」); a row's highlight then fades out in [PRESS_FADE_MS].
     */
    const val PRESS_HOLD_MS = 90L
    const val PRESS_FADE_MS = 150

    /**
     * A control under a finger shrinks to [PRESS_SCALE] of its size, one as wide as it is tall (a disc, an icon button) to
     * [PRESS_ROUND]; let go, it springs back at damping [PRESS_BOUNCE] ([RvSpring.Default]'s stiffness: about 9 % of the
     * way past its size, settled in about 300 ms). Rows do not shrink.
     */
    const val PRESS_SCALE = 0.96f
    const val PRESS_ROUND = 0.90f
    const val PRESS_BOUNCE = 0.6f

    /** The floating nav collapsing or expanding (measured about 130 ms). */
    const val NAV_MS = 130

    /**
     * A push: the new page slides in from the right edge over the old one, which moves 1/[PUSH_UNDER_PARTS] of the width
     * left, both on the tab switch's spring ([TAB_MS]); a pop runs it backwards (the owner, 2026-12-01: a push at 80 ms
     * read as a cut).
     */
    const val PUSH_UNDER_PARTS = 4

    /**
     * A tab switch: the page leaving and the one coming in slide side by side a screen's width, on a critically damped
     * spring that comes within 1 % of the way in about this (the owner, 2026-12-01: pages moving sideways, never a cut
     * or a fade).
     */
    const val TAB_MS = 330

    /** A spring moving something in screen widths is at rest within a thousandth of one (about a pixel). */
    const val REST_WIDTH = 0.001f

    /** The short cross-fade of a value or a state that changes (status, rates, a result). */
    const val FADE_MS = 150

    /**
     * Material's shared axis: [axisShift] of travel (the search page's rise), the old gone in the first [AXIS_FADE] of a
     * fade through; the nav's pill slides in [AXIS_MS].
     */
    const val AXIS_MS = 250
    const val AXIS_FADE = 0.35f
    val axisShift = 30.dp

    /** The segmented control's pill sliding to the chosen segment (as long as S2's shared axis); H1's hero turning to its other view. */
    const val SLIDE_MS = 250

    /**
     * The search page (measured): it follows the search pill, which becomes its field, in 270 ms; the keyboard rises
     * only after that, with the IME's own animation.
     */
    const val SEARCH_MS = 270

    /** A placeholder turning into the hero art, and a theme change, cross-fade in 330 ms (measured on Revolut's hero art). */
    const val HERO_FADE_MS = 330

    /**
     * A long-press menu (as Revolut's More popup) scales from [MENU_FROM] (Material's menu's) and fades in, from where it
     * was asked for, in about 267 ms ([Decelerate]), and goes the same way in about 233 ms ([Accelerate]); both measured.
     * [RvSheet] rises and falls in the same times.
     */
    const val MENU_MS = 267
    const val MENU_OUT_MS = 233
    const val MENU_FROM = 0.8f

    /**
     * A row coming or going (an import, a delete, 查看全部) grows or shrinks in [ITEM_MS], [STAGGER_MS] apart ([STAGGER_ROWS]
     * at most); a leaving row's words are gone in [ITEM_OUT_MS], before an arriving row's fade in over [FADE_MS] (RvItems).
     */
    const val ITEM_MS = 300
    const val ITEM_OUT_MS = 75
    const val STAGGER_ROWS = 4

    /** A live rate glides to each new average of it (time constant [GLIDE_TAU_MS]) in [GLIDE_MS] ([rvGlidingRate]). */
    const val GLIDE_MS = 700
    const val GLIDE_TAU_MS = 2_000.0

    /** A drag dismisses a sheet past this share of its height, or when it lets go faster than [sheetFling] a second. */
    const val SHEET_DISMISS_SHARE = 0.33f
    val sheetFling = 1_000.dp

    /**
     * Pull-down: the picker's page grows out of 活動's 節點 pill, and goes back into it, in about 230 ms (Revolut's home
     * pull, measured: 7 frames at 30 fps). A pull let go once committed springs back under it in about 400 ms.
     * The way out is a spring of that speed damped by [OPEN_DAMPING] (owner, pull7: a physical release): it lands a little
     * past full, the page drawn at most [OPEN_OVER] larger than the screen however hard the throw, and comes back.
     */
    const val REVEAL_MS = 230
    const val OPEN_DAMPING = 0.8f
    const val OPEN_OVER = 0.015f
    const val RETURN_MS = 400

    /** A pull let go short of its threshold springs back in about 167 ms (measured); so does H1's hero swipe. */
    const val SNAP_MS = 167

    /** A row moving to its new place, a card opening in place, the map panning to a new node: the return's 400 ms. */
    const val MOVE_MS = 400

    /**
     * Tapping the tab already shown glides its page back to the top, decelerating, as long as the return of a pull:
     * quick from anywhere, and the page's top settles into place rather than arriving at speed (G6).
     */
    const val TOP_MS = 400

    /** One section, or one latency result, after another. */
    const val STAGGER_MS = 30

    /** A live sample arrives every second, and a live chart glides one step in that second. */
    const val SAMPLE_MS = 1_000

    /** While connected, the map marker's ring runs outward to its glow once in this period. */
    const val PULSE_MS = 1_600

    /** An indeterminate progress bar fills across once in this period; without motion it rests at [BUSY_STILL]. */
    const val BUSY_MS = 1_000
    const val BUSY_STILL = 0.5f

    /** The old shell's busy spinner turns once in this period. */
    const val SPINNER_MS = 1_000

    /** A long press opens after about 500 ms (measured), or later if the user set a longer delay. */
    const val LONG_PRESS_MS = 500L

    /**
     * The pull commits on release where its projection passes [pullCommit], once past [pullDead], the travel before
     * anything shows (measured 16 dp, then 110 dp to the full blur). Past the commit distance the pull meets resistance
     * and runs out [pullGive] further at most, however far the finger goes. H1's hero swipe takes the same
     * rubber band sideways, and turns on a fling of [pullFling] per second.
     */
    val pullCommit = 126.dp
    val pullFling = 1_000.dp
    val pullDead = 16.dp
    val pullGive = 96.dp

    /**
     * A release's projection: where momentum would carry it, its velocity times this many seconds (UIScrollView's normal
     * deceleration, 0.998 a millisecond, Apple's WWDC18 "Designing Fluid Interfaces"). About 250 dp per second commits a
     * pull from its dead zone, the notification shade's least fling.
     */
    const val PROJECTION_S = 0.5f

    /**
     * Revolut's pull: as the finger travels from [pullDead] to [pullCommit], 活動 blurs and washes out toward the page,
     * [PULL_WASH] of the way at most, and the 節點 pill, the picker's anchor, stays sharp and grows by [ANCHOR_GROW]
     * (measured 1.00 to 1.03). 活動 is recorded once, at a quarter of its size ([RvGlass]), and its blur's radius grows
     * with the pull, so the pull's frames blur that small copy and record nothing.
     */
    const val ANCHOR_GROW = 0.03f
    const val PULL_WASH = 0.6f

    /**
     * A held row (G4's reorder) scrolls the page while the finger is within [reorderEdge] of the viewport's top or
     * bottom, faster the deeper it goes, up to [reorderScroll] per second at the very edge.
     */
    val reorderEdge = 64.dp
    val reorderScroll = 1_200.dp

    /** A spring moving something in pixels is at rest within half a pixel. */
    const val REST_PX = 0.5f

    /** A critically damped spring is within 1 % of its travel after this many radians (the root of (1 + x)e^-x = 0.01). */
    const val SETTLED_RADIANS = 6.64f

    /** The pull-down's curve: decelerating to rest, no overshoot (Material's standard decelerate). */
    val Decelerate: Easing = CubicBezierEasing(0f, 0f, 0f, 1f)

    /** What leaves: accelerating away (the menu's and the sheet's close). */
    val Accelerate: Easing = CubicBezierEasing(0.3f, 0f, 1f, 1f)
    val Standard: Easing = FastOutSlowInEasing

    /** What arrives and settles (a row coming in): Material 3's emphasized decelerate. */
    val Emphasized: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
}

/**
 * Material 3's spring speeds (md.sys.motion.spring, the standard scheme's stiffness): [spatial] for what moves or
 * changes size, [effects] for colour and opacity. Fast for small parts (a switch, a button), Default for what covers
 * part of the screen (a sheet), Slow for the whole screen. Every spring here is critically damped: Revolut overshoots
 * nowhere (UX2, "no overshoot anywhere"), but for the nodes page's way out of the pill ([RvMotion.OPEN_DAMPING])
 * and a press's return ([RvMotion.PRESS_BOUNCE]).
 */
internal enum class RvSpring(val spatial: Float, val effects: Float) {
    Fast(1_400f, 3_800f),
    Default(700f, 1_600f),
    Slow(300f, 800f),
}

/**
 * The animator duration scale the user set: at 0 (Remove animations, or Developer options) [instant] is true and every
 * spec from [tween] snaps. Other scales need nothing here: Compose already stretches every animation by the scale.
 */
@Immutable
internal class RvMotionScale(val instant: Boolean) {
    fun <T> tween(ms: Int, easing: Easing = RvMotion.Standard, delay: Int = 0): FiniteAnimationSpec<T> =
        if (instant) snap() else androidx.compose.animation.core.tween(ms, delay, easing)

    /**
     * A gesture's settling: a spring stiff enough that, with damping ratio 1 (no overshoot), it comes within 1 % of its
     * travel in about [ms], so it takes the finger's velocity and still lands in the measured time; [threshold] is where
     * it counts as at rest (half a pixel, or a thousandth of a fraction). A lower [damping] lets it overshoot.
     */
    fun settle(ms: Int, threshold: Float, damping: Float = Spring.DampingRatioNoBouncy): FiniteAnimationSpec<Float> {
        if (instant) return snap()
        val omega = RvMotion.SETTLED_RADIANS * MS_PER_SECOND / ms
        return spring(damping, omega * omega, threshold)
    }

    /** [RvSpring]'s spring for something that moves or changes size. */
    fun <T> spatial(speed: RvSpring, threshold: T? = null): FiniteAnimationSpec<T> = if (instant) snap() else spring(Spring.DampingRatioNoBouncy, speed.spatial, threshold)

    /** [RvSpring]'s spring for a colour or an opacity. */
    fun <T> effects(speed: RvSpring): FiniteAnimationSpec<T> = if (instant) snap() else spring(Spring.DampingRatioNoBouncy, speed.effects)

    private companion object {
        const val MS_PER_SECOND = 1_000f
    }
}

/** The scale as the system has it now: Compose's [MotionDurationScale] follows the setting, so a change recomposes this. */
@Composable
internal fun rememberRvMotion(): RvMotionScale = LocalContext.current.contentResolver.let { resolver ->
    remember(resolver, rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor) { RvMotionScale(Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f) }
}

/**
 * A live chart's glide: when [values] moved on by one sample (the window shifted left), the series is drawn [shift] steps
 * right of rest, from 1 down to 0 over [RvMotion.SAMPLE_MS], with [lead] (the sample that just left) in front, so the
 * line scrolls on instead of jumping a step each second. Any other change draws at rest. While [covered] it is drawn
 * where it was when the cover came ([drawnShift]). Animations turned off mid-glide, it lands at rest.
 */
internal class RvGlide(val lead: Float?, val shift: Animatable<Float, AnimationVector1D>, private val covered: () -> Boolean = { false }) {
    private var held = Float.NaN

    /**
     * The steps right of rest to draw the series at: [shift], or while [covered] where it stood when the cover came, read
     * without observing the animation, so a covered page's frames redraw nothing and nothing jumps.
     */
    fun drawnShift(): Float {
        if (!covered()) {
            held = Float.NaN
            return shift.value
        }
        if (held.isNaN()) held = Snapshot.withoutReadObservation { shift.value }
        return held
    }
}

/**
 * Whether the page is covered, as 活動 is under the pull and the picker: its live charts hold their glide, so that it
 * does not change, and the blur and glass over it are not drawn again, on every frame.
 */
internal val LocalRvCovered = staticCompositionLocalOf<() -> Boolean> { { false } }

@Composable
internal fun rememberRvGlide(values: List<Float>): RvGlide {
    val motion = Rv.motion
    val covered = LocalRvCovered.current
    val seen = remember { arrayOfNulls<List<Float>>(1) }
    val glide = remember(values) {
        val before = seen[0]
        seen[0] = values
        val shifted = before != null && before.size == values.size && values.size > 1 && before.subList(1, before.size) == values.subList(0, values.size - 1)
        val lead = before?.firstOrNull()?.takeIf { shifted && !motion.instant }
        RvGlide(lead, Animatable(if (lead == null) 0f else 1f), covered)
    }
    LaunchedEffect(glide, motion.instant) { glide.shift.animateTo(0f, motion.tween(RvMotion.SAMPLE_MS, LinearEasing)) }
    return glide
}

/**
 * Moves the element to a new place in its parent over [RvMotion.MOVE_MS] instead of jumping, as a list re-sorted by
 * latency moves its rows (the item placement animation of a lazy list, for a plain column). Key the element by its item.
 * While not [animate] (rows above it growing or shrinking, which already move it smoothly) it follows at once.
 */
@Composable
internal fun Modifier.rvMoves(animate: Boolean = true): Modifier {
    val motion = Rv.motion
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(IntOffset.Zero, IntOffset.VectorConverter) }
    val at = remember { arrayOfNulls<IntOffset>(1) }
    return onPlaced { coordinates ->
        val now = coordinates.positionInParent().round()
        val before = at[0]
        at[0] = now
        if (before != null && before != now && animate && !motion.instant) {
            scope.launch {
                offset.snapTo(offset.value + before - now)
                offset.animateTo(IntOffset.Zero, motion.tween(RvMotion.MOVE_MS))
            }
        }
    }.offset { offset.value }
}

/**
 * The height of a fade between two contents of different heights ([transition], [RvFadeThrough], [RvValueFade],
 * [RvSkeletonFade]) moving over [RvMotion.MOVE_MS] instead of jumping, so what follows below moves: taller, it grows as
 * the swap starts; shorter, it shrinks once the old content has gone. The content stands at [alignment] in the height
 * shown, cut where it is taller, so it never lies over what follows. Its width, a swap that keeps the height, and a
 * change of height outside a swap pass at once, as at animator scale 0.
 */
@Composable
internal fun Modifier.rvSwapHeight(transition: Transition<*>, alignment: Alignment): Modifier {
    val motion = Rv.motion
    val scope = rememberCoroutineScope()
    val shown = remember { Animatable(0f) }
    // The content's height and whether a swap was under way at the last placement, and where the content stood in the
    // height shown: plain holders. Measure only reads them: a lookahead or intrinsic pass measures again and must not act.
    val seen = remember { intArrayOf(-1) }
    val swapped = remember { booleanArrayOf(false) }
    val drawn = remember { intArrayOf(0, 0) }
    return drawWithContent {
        val top = drawn[1]
        if (top >= 0 && top + drawn[0] <= size.height) return@drawWithContent drawContent()
        // Cut only the side the content overflows: a card's shadow on the other side stays.
        clipRect(-size.width, if (top < 0) 0f else -size.height, size.width * 2, if (top + drawn[0] > size.height) size.height else size.height * 2) { this@drawWithContent.drawContent() }
    }.layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        val swap = !motion.instant && !isLookingAhead && (transition.currentState != transition.targetState || swapped[0])
        // Until the move starts the height last placed stands, so a new height never shows for a frame first.
        val h = when {
            isLookingAhead || motion.instant -> placeable.height
            shown.isRunning -> constraints.constrainHeight(shown.value.roundToInt())
            swap && seen[0] >= 0 -> constraints.constrainHeight(seen[0])
            else -> placeable.height
        }
        layout(placeable.width, h) {
            drawn[0] = placeable.height
            drawn[1] = alignment.align(IntSize(0, placeable.height), IntSize(0, h), layoutDirection).y
            placeable.place(0, drawn[1])
        }
    }.onPlaced { coordinates ->
        val now = coordinates.size.height
        val before = seen[0]
        val swapping = transition.currentState != transition.targetState
        val move = before >= 0 && before != now && (swapping || swapped[0]) && !motion.instant
        swapped[0] = swapping
        if (!move) {
            seen[0] = now
            return@onPlaced
        }
        scope.launch {
            if (!shown.isRunning) shown.snapTo(before.toFloat())
            seen[0] = now
            shown.animateTo(now.toFloat(), motion.tween(RvMotion.MOVE_MS))
        }
    }
}

/**
 * [value] while [keep], else the last value kept: what a sheet, a fold or a row on its way out goes on drawing after the
 * state that showed it is gone. It may draw, never act: act on the live value.
 */
@Composable
internal fun <T> rememberRvLast(value: T, keep: Boolean = value != null): T {
    val last = remember { arrayOf<Any?>(value) }
    if (keep) last[0] = value
    @Suppress("UNCHECKED_CAST")
    return last[0] as T
}

/** Something under way with no known end (connecting, a latency test): [RvProgress] filling across, again and again. */
@Composable
internal fun RvBusy(modifier: Modifier = Modifier) {
    val spoken = stringResource(R.string.rv_a11y_busy)
    val info = { ProgressBarRangeInfo.Indeterminate }
    if (Rv.motion.instant || !rvAwake()) return RvProgressBar({ RvMotion.BUSY_STILL }, modifier, info, spoken)
    val fill = rememberInfiniteTransition(label = "busy").animateFloat(0f, 1f, infiniteRepeatable(tween(RvMotion.BUSY_MS, easing = RvMotion.Standard), RepeatMode.Restart), label = "fill")
    // An ambient loop: a layer of its own, so a frame of it redraws the bar alone, voting the normal rate; the fill is
    // read as it is measured, so a frame composes nothing.
    RvProgressBar({ fill.value }, modifier.preferredFrameRate(FrameRateCategory.Normal).graphicsLayer {}, info, spoken)
}

/**
 * Whether the page this is on can be seen: its lifecycle is at least STARTED. A tab root kept composed while another tab
 * shows is only CREATED ([dev.doona.android.app.RvKept]); there its ambient loops (the busy bar, the shimmer, the map's
 * pulse) rest and ask for no frame.
 */
@Composable
internal fun rvAwake(): Boolean = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.STARTED)

/**
 * Runs [tick] every [RvMotion.SAMPLE_MS] for as long as the caller lives: a live value's clock. Like an infinite
 * animation it yields to an [InfiniteAnimationPolicy], so a test that advances its clock by itself does not spin on it.
 */
internal suspend fun rvEverySample(tick: () -> Unit) {
    val loop: suspend () -> Unit = {
        while (true) {
            delay(RvMotion.SAMPLE_MS.toLong())
            tick()
        }
    }
    currentCoroutineContext()[InfiniteAnimationPolicy]?.onInfiniteOperation(loop) ?: loop()
}

/**
 * Cross-fades [content] when [target] changes, as a theme change does: the last frame of the old look, held as a
 * picture, fades out over the new one in [RvMotion.HERO_FADE_MS]. The content is composed once, so its state stays.
 */
@Composable
internal fun <T> RvLookFade(target: T, content: @Composable (T) -> Unit) {
    // It wraps the theme, so it reads the scale itself.
    val motion = rememberRvMotion()
    var shown by remember { mutableStateOf(target) }
    var before by remember { mutableStateOf<ImageBitmap?>(null) }
    val fade = remember { Animatable(0f) }
    val layer = rememberGraphicsLayer()
    LaunchedEffect(target) {
        if (target == shown) return@LaunchedEffect
        if (!motion.instant) before = layer.toImageBitmap()
        shown = target
        fade.snapTo(1f)
        fade.animateTo(0f, motion.tween(RvMotion.HERO_FADE_MS, LinearEasing))
        before = null
    }
    Box(
        Modifier.drawWithContent {
            layer.record { this@drawWithContent.drawContent() }
            drawLayer(layer)
            before?.let { drawImage(it, alpha = fade.value) }
        },
    ) { content(shown) }
}

/**
 * Swaps [content] for [target]'s as Material's fade through does, so the old and the new are never seen at once: the old
 * fades out in the first [RvMotion.AXIS_FADE] of [RvMotion.FADE_MS] (accelerating away), then the new fades in
 * (decelerating), both at [alignment] in the room the wider takes, its height moving to the new one ([rvSwapHeight]);
 * at animator scale 0 at once. For a state that turns one thing into another in place (a glyph into a busy bar, a word
 * into its opposite), where [androidx.compose.animation.Crossfade] would lay the two over each other half seen. [keyOf] says what counts as a change, as [RvValueFade]'s does: a new
 * target under the same key is drawn in place.
 */
@Composable
internal fun <T> RvFadeThrough(
    target: T,
    label: String,
    modifier: Modifier = Modifier,
    alignment: Alignment = Alignment.Center,
    keyOf: (T) -> Any? = { it },
    content: @Composable (T) -> Unit,
) {
    val motion = Rv.motion
    val out = (RvMotion.FADE_MS * RvMotion.AXIS_FADE).roundToInt()
    RvLanding(target, label) { transition ->
        transition.AnimatedContent(
            modifier.rvSwapHeight(transition, alignment),
            transitionSpec = {
                val enter = fadeIn(motion.tween(RvMotion.FADE_MS - out, RvMotion.Decelerate, delay = out))
                ContentTransform(enter, fadeOut(motion.tween(out, RvMotion.Accelerate)), sizeTransform = null)
            },
            contentAlignment = alignment,
            contentKey = keyOf,
        ) { content(it) }
    }
}

/**
 * [content] on the transition of [RvFadeThrough] and [RvValueFade] to [target]. Animations turned off while it runs, it
 * is made again at the target, so the fade under way lands at once (a running transition keeps the duration scale it
 * started with); turned off at rest, it is kept, and so is what its content holds (an open picker, a scroll).
 */
@Composable
internal fun <T> RvLanding(target: T, label: String, content: @Composable (Transition<T>) -> Unit) {
    val instant = Rv.motion.instant
    val landing = remember { RvLandings(instant) }
    key(landing.of(instant)) {
        val transition = updateTransition(target, label)
        landing.running = transition.currentState != transition.targetState
        content(transition)
    }
}

/** [RvLanding]'s count of the times animations were turned off while its transition ran; plain fields, set as it composes. */
private class RvLandings(private var instant: Boolean) {
    var running = false
    private var count = 0

    fun of(now: Boolean): Int {
        if (now && !instant && running) count++
        instant = now
        return count
    }
}

/**
 * Takes no touch while [leaving]: a row, a sheet or a page on its way out is still drawn, but what it would do may be
 * gone or already done (the second tap of a double tap), so a tap on it does nothing.
 */
internal fun Modifier.rvNoTouch(leaving: Boolean): Modifier = if (!leaving) {
    this
} else {
    pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }
}

/** Long presses inside [content] open after [RvMotion.LONG_PRESS_MS], or the user's own longer delay. */
@Composable
internal fun RvLongPressTiming(content: @Composable () -> Unit) {
    val base = LocalViewConfiguration.current
    val timing = remember(base) {
        object : ViewConfiguration by base {
            override val longPressTimeoutMillis = maxOf(base.longPressTimeoutMillis, RvMotion.LONG_PRESS_MS)
        }
    }
    CompositionLocalProvider(LocalViewConfiguration provides timing, content = content)
}
