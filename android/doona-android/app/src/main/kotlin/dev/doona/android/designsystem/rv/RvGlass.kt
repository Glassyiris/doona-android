package dev.doona.android.designsystem.rv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.IntSize
import kotlin.math.ceil

/**
 * Frosted glass over a screen's content, Revolut's Glass style done with the platform's own blur: [rvGlassSource]
 * records the content into one layer each time it draws, and a [blurred] copy of it, smaller by [GLASS_SHRINK]; each
 * [rvGlass] surface above it draws the part of that copy under it, enlarged back, then its tint. The GPU blurs the
 * content once a frame for all the surfaces, at a sixteenth of its pixels: a full-size blur for each surface took about
 * 6 of the 10 ms of GPU a frame on 活動 (perf-c). [blurred] is drawn into a texture of its own
 * ([CompositingStrategy.Offscreen]) that the surfaces sample: a blur effect on the layer they draw would run again for
 * each of them. On the GPU the surfaces keep referring to the recording, so they follow the content as it scrolls.
 */
@Stable
internal class RvGlass(val layer: GraphicsLayer, private val blur: GraphicsLayer, val blurred: GraphicsLayer) {
    /** Where the recorded content sits in the window, and how far it reaches: a surface's blur reads no further. */
    var origin by mutableStateOf(Offset.Zero)
    var size by mutableStateOf(IntSize.Zero)

    private var radius = Float.NaN
    private var recorded = IntSize.Zero

    /** [size] made smaller by [GLASS_SHRINK], in whole pixels: the size of [blurred]. */
    val shrunk get() = IntSize(ceil(size.width * GLASS_SHRINK).toInt(), ceil(size.height * GLASS_SHRINK).toInt())

    /**
     * Records [blurred]: [layer] drawn into [shrunk], then blurred by [RvChrome.blur] at that scale. The blur reads the
     * whole content, so a surface's edges blur what lies past them, and clamps only at the content's own edges, the
     * screen's, where clamping is right; blurring a surface's own rectangle alone smeared whatever crossed its edges
     * across the fill as a dark or pale streak (item 23). The blur is made again only when the radius changes. The two
     * copies refer to [layer], which the content records again each time it draws, so they are recorded again only at
     * a new size: a figure that changes under the glass draws the content again, not the copies.
     */
    fun DrawScope.recordBlur() {
        val small = shrunk
        if (small.width == 0 || small.height == 0) return
        blurBy(1f)
        if (this@RvGlass.size == recorded) return
        recorded = this@RvGlass.size
        val scaleX = small.width / this@RvGlass.size.width.toFloat()
        val scaleY = small.height / this@RvGlass.size.height.toFloat()
        blur.record(small) { scale(scaleX, scaleY, Offset.Zero) { drawLayer(layer) } }
        blurred.record(small) { drawLayer(blur) }
    }

    /**
     * Blurs by [fraction] of [RvChrome.blur] until the next [recordBlur], none at 0: nothing is recorded again, the GPU
     * blurs the small copy again (the pull's blur growing with the finger).
     */
    fun DrawScope.blurBy(fraction: Float) {
        val radius = RvChrome.blur.toPx() * GLASS_SHRINK * fraction
        if (radius == this@RvGlass.radius) return
        this@RvGlass.radius = radius
        blur.renderEffect = if (radius > 0f) BlurEffect(radius, radius, TileMode.Clamp) else null
    }
}

/**
 * How much smaller than the content the glass blurs it. The blur's radius (20 dp) spans many of the smaller pixels, so
 * the enlarged copy shows no step, and the GPU draws and blurs a sixteenth of the pixels.
 */
private const val GLASS_SHRINK = 0.25f

@Composable
internal fun rememberRvGlass(): RvGlass {
    val layer = rememberGraphicsLayer()
    val blur = rememberGraphicsLayer()
    val blurred = rememberGraphicsLayer()
    return remember(layer, blur, blurred) {
        blurred.compositingStrategy = CompositingStrategy.Offscreen
        RvGlass(layer, blur, blurred)
    }
}

/** Records what this element draws for the [glass] surfaces above it, and draws it unchanged. */
internal fun Modifier.rvGlassSource(glass: RvGlass): Modifier = onGloballyPositioned {
    glass.origin = it.positionInRoot()
    glass.size = it.size
}.drawWithContent {
    glass.layer.record { this@drawWithContent.drawContent() }
    drawLayer(glass.layer)
    with(glass) { recordBlur() }
}

/** A glass surface's tints: [over] the blur, and [solid] where there is no blur. */
@Immutable
internal class RvGlassTint(val over: Color, val solid: Color)

/**
 * This element's background in [shape]: the [glass] content behind it blurred under [tint]'s `over`.
 * Each tint is a plain fill. It used to be a gradient from the element's bottom edge to that same edge; Skia draws a
 * gradient of no length as its last colour, transparent, so no glass tint ever showed and the blurred content showed
 * through at full strength (item 23).
 */
@Composable
internal fun Modifier.rvGlass(glass: RvGlass, shape: Shape, tint: RvGlassTint): Modifier = rvGlass(glass, shape) { tint.over }

/**
 * [rvGlass] whose `over` tint is read as the surface draws, so a tint that moves every frame composes nothing. Where
 * the surface sits is state, so a surface that moves draws its part of the backdrop again.
 */
@Composable
internal fun Modifier.rvGlass(glass: RvGlass, shape: Shape, over: () -> Color): Modifier {
    var origin by remember { mutableStateOf(Offset.Zero) }
    return onGloballyPositioned { origin = it.positionInRoot() }
        .clip(shape)
        .drawBehind {
            val small = glass.shrunk
            // A glass whose content is not laid out yet has no backdrop.
            if (small.width > 0 && small.height > 0) {
                // A surface held still while its content slides away (the floating nav in a tab switch) reads the
                // nearest part of the content, never past its side, where there is nothing to blur.
                val at = (origin - glass.origin).let { it.copy(x = it.x.coerceIn(0f, (glass.size.width - size.width).coerceAtLeast(0f))) }
                val scaleX = glass.size.width / small.width.toFloat()
                val scaleY = glass.size.height / small.height.toFloat()
                translate(-at.x, -at.y) { scale(scaleX, scaleY, Offset.Zero) { drawLayer(glass.blurred) } }
            }
            drawRect(over())
        }
}
