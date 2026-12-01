package dev.doona.android.designsystem.rv

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * The one press feedback: the content colour's state layer over the visible shape, up in [RvMotion.PRESS_MS]. [shape] is
 * the visible shape the focus outline follows.
 */
@Composable
internal fun rvPressIndication(shape: Shape): IndicationNodeFactory =
    RvPressIndication(Rv.colors.stateLayer, Rv.colors.positive, Rv.motion.instant, inset = null, radius = Rv.highlightRadius, shape = shape, layer = true)

/**
 * A row's press, the same layer as Revolut highlights a row (revolut-ux3 §1, §2): inset [RvSpace.tight] in the row, its
 * corners [Rv.highlightRadius], so inside a card it follows the card's corners. Its focus outline follows the same shape.
 * It fades out in [RvMotion.PRESS_FADE_MS], so a tap that opens a page still shows it going.
 */
@Composable
internal fun rvRowIndication(): IndicationNodeFactory =
    RvPressIndication(Rv.colors.stateLayer, Rv.colors.positive, Rv.motion.instant, inset = RvSpace.tight, radius = Rv.highlightRadius, shape = RoundedCornerShape(Rv.highlightRadius), layer = true)

/**
 * Only the focus outline of [rvPressIndication], for a control that draws its own press (the primary button, a disc):
 * every clickable of the library shows focus the same way (q-a11y-focus).
 */
@Composable
internal fun rvFocusIndication(shape: Shape): IndicationNodeFactory =
    RvPressIndication(Rv.colors.stateLayer, Rv.colors.positive, Rv.motion.instant, inset = null, radius = Rv.highlightRadius, shape = shape, layer = false)

private data class RvPressIndication(
    val color: Color,
    val focus: Color,
    val instant: Boolean,
    val inset: Dp?,
    val radius: Dp,
    val shape: Shape,
    val layer: Boolean,
) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = PressNode(interactionSource, this)
}

/**
 * Shows the layer while any press lasts (a short tap still shows it fully before it goes), and, over it, a
 * [RvChrome.focusRing] outline in [RvPressIndication.focus] while the clickable has focus from a keyboard or a D-pad.
 * Compose gives a clickable focus only outside touch mode, so a tap never draws it; the input mode is checked as well.
 * Switch Access moves accessibility focus, which emits no FocusInteraction, so it draws no outline here; the system draws
 * its own switch highlight.
 */
private class PressNode(private val source: InteractionSource, private val spec: RvPressIndication) :
    Modifier.Node(),
    DrawModifierNode,
    CompositionLocalConsumerModifierNode {
    private val shown = Animatable(0f)
    private var focused = false

    override fun onAttach() {
        // Not `::to`: in this lambda that is Kotlin's `to` on the CoroutineScope, a Pair, and the layer never rose.
        if (spec.layer) coroutineScope.launch { source.rvFollowPress(::layerTo) }
        coroutineScope.launch {
            source.interactions.collect { interaction ->
                val now = when (interaction) {
                    is FocusInteraction.Focus -> true
                    is FocusInteraction.Unfocus -> false
                    else -> focused
                }
                if (now != focused) {
                    focused = now
                    invalidateDraw()
                }
            }
        }
    }

    private suspend fun layerTo(target: Float) {
        // A row's highlight (the inset one) fades out slower than it came.
        val ms = if (target == 0f && spec.inset != null) RvMotion.PRESS_FADE_MS else RvMotion.PRESS_MS
        if (spec.instant) shown.snapTo(target) else shown.animateTo(target, tween(ms, easing = LinearEasing)) { invalidateDraw() }
        invalidateDraw()
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        val a = shown.value
        if (a > 0f) {
            if (spec.inset == null) {
                drawRect(spec.color, alpha = RvAlpha.PRESSED * a)
            } else {
                val i = spec.inset.toPx()
                val box = Size((size.width - 2 * i).coerceAtLeast(0f), (size.height - 2 * i).coerceAtLeast(0f))
                drawRoundRect(spec.color, Offset(i, i), box, CornerRadius(spec.radius.toPx()), alpha = RvAlpha.PRESSED * a)
            }
        }
        if (focused && currentValueOf(LocalInputModeManager).inputMode == InputMode.Keyboard) drawFocusRing()
    }

    /** The outline lies inside the visible shape, [RvChrome.focusRing] wide, so a clip round the clickable never trims it. */
    private fun DrawScope.drawFocusRing() {
        val i = spec.inset?.toPx() ?: 0f
        val box = Size((size.width - 2 * i).coerceAtLeast(0f), (size.height - 2 * i).coerceAtLeast(0f))
        val outline = spec.shape.createOutline(box, layoutDirection, this)
        translate(i, i) {
            clipPath(outline.rvPath()) { drawOutline(outline, spec.focus, style = Stroke(RvChrome.focusRing.toPx() * 2)) }
        }
    }
}

private fun Outline.rvPath(): Path = when (this) {
    is Outline.Generic -> path
    is Outline.Rectangle -> Path().apply { addRect(rect) }
    is Outline.Rounded -> Path().apply { addRoundRect(roundRect) }
}

/**
 * How far a press on [source] is up, 0 to 1: rising and falling linearly in [RvMotion.PRESS_MS] ([rvFollowPress]), as a
 * row's state layer does. Read its value where it is drawn.
 */
@Composable
internal fun rvPressLevel(source: InteractionSource): State<Float> {
    val motion = Rv.motion
    val press = remember { Animatable(0f) }
    LaunchedEffect(source, motion) { source.rvFollowPress { press.animateTo(it, motion.tween(RvMotion.PRESS_MS, LinearEasing)) } }
    return press.asState()
}

/**
 * The press's shrink, for every pressable control but a row: while a press on [source] lasts ([rvFollowPress]), what is
 * drawn after this shrinks to [RvMotion.PRESS_SCALE] of its size, or to [RvMotion.PRESS_ROUND] if it is as wide as it is
 * tall, landing in [RvMotion.PRESS_MS]; let go, it springs back a little past its size ([RvMotion.PRESS_BOUNCE]). The
 * scale is the layer's, read as it is drawn, so a press lays nothing out. Put it before the control's fill, so the fill
 * shrinks too. At animator scale 0 nothing shrinks; the state layer alone shows the press, at once.
 */
@Composable
internal fun Modifier.rvPressScale(source: InteractionSource): Modifier {
    val motion = Rv.motion
    val down = remember { Animatable(0f) }
    LaunchedEffect(source, motion) {
        if (!motion.instant) {
            source.rvFollowPress { to ->
                down.animateTo(to, if (to > 0f) motion.settle(RvMotion.PRESS_MS, Spring.DefaultDisplacementThreshold) else spring(RvMotion.PRESS_BOUNCE, RvSpring.Default.spatial))
            }
        }
    }
    if (motion.instant) return this
    return graphicsLayer {
        val depth = 1f - if (size.width == size.height) RvMotion.PRESS_ROUND else RvMotion.PRESS_SCALE
        val scale = 1f - depth * down.value
        scaleX = scale
        scaleY = scale
    }
}

/**
 * Runs [to] with 1 as a press on this source begins, and with 0 once the last press has ended, the rise to 1 has
 * finished and [RvMotion.PRESS_HOLD_MS] has passed since the press began, so a short tap still shows its press fully,
 * and long enough to be seen, before it goes.
 */
internal suspend fun InteractionSource.rvFollowPress(to: suspend (Float) -> Unit): Unit = coroutineScope {
    var held = 0
    var rising: Job? = null
    interactions.collect { interaction ->
        when (interaction) {
            is PressInteraction.Press -> {
                held++
                rising = launch {
                    launch { to(1f) }
                    // Held on frames, not a delay: the press is still work in progress while it lasts.
                    val down = withFrameMillis { it }
                    var now = down
                    while (now - down < RvMotion.PRESS_HOLD_MS) now = withFrameMillis { it }
                }
            }

            is PressInteraction.Release, is PressInteraction.Cancel -> {
                held = (held - 1).coerceAtLeast(0)
                val up = rising
                launch {
                    up?.join()
                    if (held == 0) to(0f)
                }
            }
        }
    }
}
