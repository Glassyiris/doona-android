package dev.doona.android.designsystem.rv

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.TargetedFlingBehavior
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.FrameRateCategory
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.preferredFrameRate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.em
import dev.doona.android.R
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Where values sit in a chart's canvas, in pixels: 0 on [bottom], [high] on [top]. */
private class Scale(val high: Float, val top: Float, val bottom: Float) {
    fun y(value: Float) = if (high <= 0f) bottom else bottom - (bottom - top) * (value / high).coerceIn(0f, 1f)
}

/** A tile's figure: the number large, its unit small on the same baseline. */
internal class RvFigure(val whole: String, val unit: String)

/** An amount as a figure: the number large, the unit small. */
internal fun RvAmount.figure() = RvFigure(number, unit)

/** [RvFormat] in the current locale: how every page writes bytes, rates, durations and dates. */
@Composable
internal fun rememberRvFormat(): RvFormat {
    val locale = LocalConfiguration.current.locales[0]
    return remember(locale) { RvFormat(locale) }
}

/**
 * Tiles side by side ([RvSparkTile]), [RvSpace.tileGap] apart, each as tall as the tallest: square, or taller, all of
 * them, when one's text needs more room at a large font size.
 */
@Composable
internal fun RvTileRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(RvSpace.tileGap), content = content)
}

/**
 * How paged tiles ([pager]) settle when let go: the library's gesture spring over [RvMotion.SLIDE_MS], no overshoot, at
 * once with animations off.
 */
@Composable
internal fun rvTileFling(pager: PagerState): TargetedFlingBehavior =
    PagerDefaults.flingBehavior(pager, snapAnimationSpec = Rv.motion.settle(RvMotion.SLIDE_MS, RvMotion.REST_PX))

/**
 * One of Revolut's crypto home tiles, square as they are: [caption] at the top start, [icon] in the series' tinted 20 dp
 * disc at the top end, the [figure] in bold, a secondary [note] under it, and the sparkline of [values] at the bottom
 * (measured §10.2: 148 x 60 dp). With [quiet] (no
 * connection, or no traffic) the tile takes Revolut's empty chart card instead: a larger figure over ghost bars, and
 * [note] says why there is no line. The whole tile is one button.
 *
 * The [figure] is a live rate, its unit right after the number ([RvSteadyTileFigure]). At a large font size it keeps
 * one line, smaller where it must (fitting [widest], so its size holds as the rate moves), the note
 * wraps, and the tile grows past square to hold them over the whole sparkline; in a [RvTileRow] its neighbour grows
 * with it.
 */
@Composable
internal fun RvSparkTile(
    caption: String,
    @DrawableRes icon: Int,
    figure: RvFigure,
    note: String,
    values: List<Float>,
    series: RvSeries,
    quiet: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    ghost: FloatArray = RV_GHOST_DOWN,
    widest: List<RvFigure>,
) {
    val type = Rv.type
    RvCard(modifier.fillMaxHeight().rvPress(RoundedCornerShape(Rv.cardRadius), Role.Button, onClick)) {
        Column(Modifier.fillMaxWidth().rvSquareAtLeast().padding(RvChartSize.tilePad)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // One tile layout in every state and on every page: the in-card header's 19 sp, the value at the tile's size (L-03).
                RvText(caption, type.cardTitle, Modifier.weight(1f), color = Rv.colors.textSecondary)
                Box(Modifier.size(RvChartSize.tileDisc).clip(CircleShape).background(series.disc), contentAlignment = Alignment.Center) {
                    RvGlyph(icon, RvChartSize.tileGlyph, series.line)
                }
            }
            Spacer(Modifier.height(RvSpace.tight))
            RvSteadyTileFigure(figure, widest)
            RvText(note, type.tileCaption, color = Rv.colors.textSecondary, maxLines = Int.MAX_VALUE)
            Spacer(Modifier.weight(1f))
            if (quiet) RvGhostBars(ghost) else RvSparkline(values, series.line)
        }
    }
}

/**
 * At least as tall as it is wide: a tile's square, taller only when its content needs it. The height the place gives
 * (a [RvTileRow]'s) is filled; where it gives none, the square is.
 */
private fun Modifier.rvSquareAtLeast() = layout { measurable, constraints ->
    val side = minOf(constraints.maxWidth, constraints.maxHeight)
    val placeable = measurable.measure(constraints.copy(minHeight = maxOf(constraints.minHeight, side)))
    // Asked for its intrinsic height, the content answers with its own, which the square may exceed.
    layout(placeable.width, maxOf(placeable.height, side)) { placeable.place(0, 0) }
}

/**
 * A figure in [style], its unit in [unitStyle] on the same baseline; the unit may be CJK (毫秒). It keeps one
 * line: where it does not fit the width, number and unit shrink together ([rvShrinkToFit]), never cut.
 */
@Composable
internal fun RvFigureText(figure: RvFigure, style: TextStyle, unitStyle: TextStyle, modifier: Modifier = Modifier) {
    // The unit as a share of the figure's size, so the two shrink together. The share is taken at this font scale, whose
    // sizes do not grow in proportion, and of the unit's size in whole px, as a span in sp is set: unshrunk, the unit
    // is the size it was.
    val density = LocalDensity.current
    val unit = remember(style, unitStyle, density) {
        val share = with(density) { unitStyle.fontSize.toPx().roundToInt() / style.fontSize.toPx() }
        unitStyle.toSpanStyle().copy(fontSize = share.em)
    }
    BasicText(figure.text(unit), modifier, style = style.copy(color = Rv.colors.text), maxLines = 1, autoSize = rvShrinkToFit(style))
}

/** The figure as one text, its unit in [unit]; a CJK unit (毫秒) in the CJK face, as every RV text sets one ([scripted]). */
private fun RvFigure.text(unit: SpanStyle) = buildAnnotatedString {
    append(whole)
    withStyle(unit) { append(scripted(this@text.unit)) }
}

/**
 * A tile's sparkline, as Revolut's crypto tiles draw one: [values] as a 2 dp line in [color] from zero to 10 % above
 * their peak, over a neutral grey fill that fades to nothing at the bottom, and a light grey dotted line at the first
 * known sample. Missing samples keep their place in the window. No axes and no labels. It glides only where it can be
 * seen: scrolled out of the screen, or on a page not seen ([rvAwake]), it stands at rest and asks for no frame.
 */
@Composable
internal fun RvSparkline(values: List<Float>, color: Color, modifier: Modifier = Modifier) {
    val colors = Rv.colors
    var inView by remember { mutableStateOf(true) }
    val glide = if (inView && rvAwake()) rememberRvGlide(values) else AT_REST
    val opening = remember(values) { values.firstOrNull { !it.isNaN() } }
    val peak = remember(values) { values.maxOfOrNull { if (it.isNaN()) 0f else it } ?: 0f }
    // A layer of its own: a frame of the glide records the line alone, not the page around it with the glass over it.
    // An ambient loop, so the layer votes the normal rate, as the map's pulse does.
    val layer = Modifier.preferredFrameRate(FrameRateCategory.Normal).graphicsLayer {}
    Canvas(modifier.fillMaxWidth().height(RvChartSize.spark).testTag(RvPart.FRAME).onGloballyPositioned { inView = !it.boundsInWindow().isEmpty }.then(layer)) {
        if (values.size < 2 || opening == null) return@Canvas
        val stroke = RvChartSize.sparkStroke.toPx()
        val scale = Scale(peak * RvChartSize.SPARK_HEADROOM, 0f, size.height - stroke / 2)
        gliding(glide, values, size.width) {
            drawPath(areaUnder(values, glide.lead, scale, size.width, size.height), Brush.verticalGradient(listOf(colors.tileFill, Color.Transparent), scale.y(peak), size.height))
        }
        dottedAcross(colors.reference, scale.y(opening))
        gliding(glide, values, size.width) { drawPath(polyline(values, glide.lead, scale, size.width), color, style = lineStroke(stroke)) }
    }
}

/**
 * Draws [draw] with [values] at rest, or, while [glide] runs, with the sample that just left in front and the whole
 * moved right by what is left of a step, clipped to [right]: the window scrolls on by one sample each second.
 */
private inline fun DrawScope.gliding(glide: RvGlide, values: List<Float>, right: Float, draw: DrawScope.() -> Unit) {
    if (glide.lead == null) return draw()
    val step = right / (values.size - 1)
    clipRect(right = right) {
        translate(left = glide.drawnShift() * step) { draw() }
    }
}

/** The detail chart's test tag: where a test scrubs it and captures it. */
internal const val RV_CHART = "rv-chart"

/**
 * Revolut's stock chart (measured §10.1), full-bleed: [values] as a line in [series]'s colour on an axis from zero to
 * peak × 1.15, over a tint that fades out linearly to the plot's bottom, on a hairline grid that fades at its ends. A
 * dotted line marks the start value. Opaque pills carry the peak (right), the low (right) and the start (left); each sits
 * on its value where the line leaves room, else just above or under it, and the strip under the plot keeps room for a
 * pill under the bottom. The live point at the end carries a soft halo. A missing sample (NaN) breaks the line. A finger
 * on the chart moves [scrub] to the second under it, shows a line in the series' colour and a dot there and hides the
 * pills; lifting it calls [onScrub] with null, and [onHold] is true while it is down. The scrub ticks as it reaches the peak sample or either end (G5). A new
 * [set] (another range or direction; the samples that follow are the same set) cross-fades from the old series to the new
 * one while the axis moves to the new peak, with no placeholder.
 * With fewer than two known samples the grid stays alone, with the [empty] line on it when one is given.
 */
@Composable
internal fun RvDetailChart(
    values: List<Float>,
    series: RvSeries,
    label: (Float) -> String,
    scrub: Int?,
    onScrub: (Int?) -> Unit,
    onHold: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    set: Any = 0,
    empty: String? = null,
) {
    val colors = Rv.colors
    val ink = DetailInk(series, colors, RvPillInk(colors.pill, colors.raisedShadow), Rv.type.pill.copy(color = colors.textSecondary), rememberTextMeasurer(), label)
    // A finger down holds the series where it is drawn (a covered glide), so the line, the marker and the pick agree.
    val moving = rememberRvGlide(values)
    var held by remember { mutableStateOf<RvGlide?>(null) }
    val glide = held ?: moving
    val hold = { down: Boolean ->
        held = if (down) RvGlide(moving.lead, moving.shift) { true }.also { it.drawnShift() } else null
        onHold(down)
    }
    val change = rememberRangeChange(values, set, series)
    val stats = remember(values) { chartStats(values) }
    val previous = remember(change) { change.before?.let(::chartStats) }
    val haptics = LocalHapticFeedback.current
    val ticks = remember(haptics) { ScrubTicks(haptics) }
    val follow: (Int?) -> Unit = { i ->
        ticks.follow(i, values)
        onScrub(i)
    }
    val browse = if (stats == null) {
        Modifier
    } else {
        val summary = stringResource(R.string.rv_chart_summary, label(stats.first), label(stats.second), label(stats.third))
        val back = stringResource(R.string.rv_chart_previous)
        val next = stringResource(R.string.rv_chart_next)
        val now = stringResource(R.string.rv_now)
        val source = remember { MutableInteractionSource() }
        val report by rememberUpdatedState(onScrub)
        LaunchedEffect(source) {
            source.interactions.collect { if (it is FocusInteraction.Unfocus) report(null) }
        }
        fun move(forward: Boolean): Boolean {
            val indices = if (forward) ((scrub ?: -1) + 1)..values.lastIndex else (scrub ?: values.size) - 1 downTo 0
            return indices.firstOrNull { !values[it].isNaN() }?.also(follow) != null
        }
        Modifier.semantics {
            // A selected point is described by the caller's [modifier] on this node; the summary is for no selection.
            if (scrub == null) contentDescription = summary
            customActions = buildList {
                add(CustomAccessibilityAction(back) { move(false) })
                add(CustomAccessibilityAction(next) { move(true) })
                if (scrub != null) {
                    add(
                        CustomAccessibilityAction(now) {
                            follow(null)
                            true
                        },
                    )
                }
            }
        }.onKeyEvent { event ->
            event.type == KeyEventType.KeyDown && (event.key == Key.DirectionLeft || event.key == Key.DirectionRight) && move(event.key == Key.DirectionRight)
        }.indication(source, rvFocusIndication(RoundedCornerShape(Rv.cardRadius))).focusable(interactionSource = source)
    }
    Box(Modifier.fillMaxWidth().height(RvChartSize.detail + RvChartSize.pill + RvChartSize.pillClear)) {
        Canvas(modifier.matchParentSize().testTag(RV_CHART).then(browse).scrubbing(values, glide::drawnShift, hold, follow)) {
            hairlineGrid(colors.grid, RvChartSize.detail.toPx())
            val top = if (change.moving) change.top.value else (stats?.third ?: 0f) * RvChartSize.DETAIL_HEADROOM
            val fade = change.fade.value
            // The series fading out keeps its own colours: another direction's are not this one's.
            val gone = if (change.series == series) ink else DetailInk(change.series, colors, ink.pill, ink.pillStyle, ink.measurer, label)
            change.before?.takeIf { scrub == null && values.isNotEmpty() && fade < 1f }?.let { detailSeries(it, previous, gone, top, AT_REST, 1f - fade, null) }
            detailSeries(values, stats, ink, top, glide, fade, scrub)
        }
        if (empty != null && stats == null) RvEmptyChartLine(empty, Modifier.fillMaxWidth().height(RvChartSize.detail))
    }
}

/**
 * The line an empty chart shows centred on its grid, such as 尚無資料 (the owner's q-stats A, 2026-11-24: keep the
 * chart's place, say there is no data, draw no curve). Every chart with nothing to draw shows it the same way.
 */
@Composable
internal fun RvEmptyChartLine(line: String, modifier: Modifier = Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        RvText(line, Rv.type.tileCaption, color = Rv.colors.textSecondary, align = TextAlign.Center)
    }
}

/** What the detail chart draws a series with: its colours, the pills' look and type, and how a value reads. */
private class DetailInk(val series: RvSeries, colors: RvColors, val pill: RvPillInk, val pillStyle: TextStyle, val measurer: TextMeasurer, val label: (Float) -> String) {
    val reference = colors.detailReference
    val ring = colors.page
}

/**
 * One series of the detail chart at [alpha] on an axis from zero to [top]: its fill, the dotted start line, the line, the
 * live point, then the [scrub]bed second's marker or else the value pills.
 */
private fun DrawScope.detailSeries(values: List<Float>, stats: Triple<Float, Float, Float>?, ink: DetailInk, top: Float, glide: RvGlide, alpha: Float, scrub: Int?) {
    val (opening, low, peak) = stats ?: return
    val plot = RvChartSize.detail.toPx()
    val stroke = RvChartSize.detailStroke.toPx()
    val line = ink.series.line
    val scale = Scale(top, 0f, plot - stroke)
    val right = size.width - RvChartSize.detailEnd.toPx()
    gliding(glide, values, right) {
        drawPath(areaUnder(values, glide.lead, scale, right, plot), Brush.verticalGradient(listOf(ink.series.area, Color.Transparent), scale.y(peak), plot), alpha)
    }
    dottedAcross(ink.reference, scale.y(opening), alpha)
    gliding(glide, values, right) { drawPath(polyline(values, glide.lead, scale, right), line, alpha, lineStroke(stroke)) }
    val live = liveValue(values, glide)?.let { Offset(right, scale.y(it)) }
    live?.let {
        drawCircle(line.copy(alpha = RvAlpha.HALO), RvChartSize.liveHalo.toPx() / 2, it, alpha)
        drawCircle(line, RvChartSize.liveDot.toPx() / 2, it, alpha)
    }
    if (scrub != null && scrub in values.indices) {
        if (!values[scrub].isNaN()) scrubMarker(Offset(right * (scrub + glide.drawnShift()) / (values.size - 1), scale.y(values[scrub])), line, ink.ring, plot)
        return
    }
    val pills = PillPlacer(this, values, scale, right, live)
    pills.place(ink.measurer.measure(ink.label(peak), ink.pillStyle), scale.y(peak), end = true, ink.pill, alpha)
    pills.place(ink.measurer.measure(ink.label(low), ink.pillStyle), scale.y(low), end = true, ink.pill, alpha)
    pills.place(ink.measurer.measure(ink.label(opening), ink.pillStyle), scale.y(opening), end = false, ink.pill, alpha)
}

private fun chartStats(values: List<Float>): Triple<Float, Float, Float>? {
    var opening = Float.NaN
    var low = Float.POSITIVE_INFINITY
    var peak = Float.NEGATIVE_INFINITY
    var count = 0
    for (v in values) if (!v.isNaN()) {
        if (count++ == 0) opening = v
        low = minOf(low, v)
        peak = maxOf(peak, v)
    }
    return if (count < 2) null else Triple(opening, low, peak)
}

/** The detail chart's axis for [values]: up to their peak × [RvChartSize.DETAIL_HEADROOM], or 0 with nothing known. */
private fun axisTop(values: List<Float>): Float = (values.maxOfOrNull { if (it.isNaN()) 0f else it } ?: 0f) * RvChartSize.DETAIL_HEADROOM

/** A series that does not glide: the one a range change fades out. */
private val AT_REST = RvGlide(null, Animatable(0f))

/**
 * A change of range or direction on the detail chart (G5): the series shown [before] fades out as the new one fades in ([fade], 0 to
 * 1 over [RvMotion.FADE_MS]), and the axis's [top] moves from where it was to the new series' over [RvMotion.MOVE_MS],
 * [moving] until it is there, the series before in its own [series] colours. With nothing before (the first range shown,
 * or at animator scale 0) it is at rest at once.
 */
private class RangeChange(val before: List<Float>?, from: Float, val series: RvSeries) {
    val fade = Animatable(if (before == null) 1f else 0f)
    val top = Animatable(from)
    var moving by mutableStateOf(before != null)
}

/** The series last shown and the change that showed it, carried from one set to the next. */
private class RangeHeld(var values: List<Float>? = null, var change: RangeChange? = null, var series: RvSeries? = null)

@Composable
private fun rememberRangeChange(values: List<Float>, set: Any, series: RvSeries): RangeChange {
    val motion = Rv.motion
    val held = remember { RangeHeld() }
    val change = remember(set) {
        val before = held.values?.takeIf { !motion.instant }
        // A change caught on its way moves the axis on from where it is.
        val from = held.change?.takeIf { it.moving }?.top?.value ?: before?.let(::axisTop) ?: 0f
        RangeChange(before, from, held.series ?: series).also { held.change = it }
    }
    held.values = values
    held.series = series
    LaunchedEffect(change) {
        if (change.before == null) return@LaunchedEffect
        launch { change.fade.animateTo(1f, motion.tween(RvMotion.FADE_MS, LinearEasing)) }
        change.top.animateTo(axisTop(values), motion.tween(RvMotion.MOVE_MS))
        change.moving = false
    }
    return change
}

/**
 * The scrub's haptic ticks (G5): one as the finger reaches the series' peak sample or either end, whether it lands on
 * the sample or passes over it, and none while it stays there.
 */
private class ScrubTicks(private val haptics: HapticFeedback) {
    private var at: Int? = null

    fun follow(i: Int?, values: List<Float>) {
        val from = at
        at = i
        if (i == null || i == from) return
        val peak = values.indices.filterNot { values[it].isNaN() }.maxByOrNull { values[it] } ?: return
        if (listOf(0, peak, values.lastIndex).any { reaches(from, i, it) }) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
    }

    /** Whether a move from [from] (none: the finger just landed) to [to] arrives at or passes over [mark]. */
    private fun reaches(from: Int?, to: Int, mark: Int) = if (from == null) to == mark else mark != from && mark in minOf(from, to)..maxOf(from, to)
}

/** The value the line crosses the chart's right edge at: the last sample, or while it glides in, on its way to it. */
private fun liveValue(values: List<Float>, glide: RvGlide): Float? {
    val last = values.lastOrNull()?.takeUnless { it.isNaN() } ?: return null
    val before = values.getOrNull(values.size - 2)?.takeUnless { it.isNaN() || glide.lead == null } ?: return last
    return last + (before - last) * glide.drawnShift()
}

/**
 * Sets value pills on the detail chart without covering its line, its live point or one another: each tries its value's
 * height, then just above it, then just under it (down into the strip under the plot), first at its edge and then a pill's
 * height further in at a time up to the middle, and takes the first that is clear.
 */
private class PillPlacer(val scope: DrawScope, val values: List<Float>, val scale: Scale, val right: Float, live: Offset?) {
    private val taken = mutableListOf<Rect>()
    private val clear = with(scope) { RvChartSize.pillClear.toPx() }

    init {
        live?.let { taken += Rect(it, with(scope) { RvChartSize.liveHalo.toPx() / 2 }) }
    }

    fun place(text: TextLayoutResult, y: Float, end: Boolean, ink: RvPillInk, alpha: Float) = with(scope) {
        val pill = rvPillSize(text)
        val inset = RvChartSize.pillInset.toPx()
        val edge = if (end) size.width - inset - pill.width else inset
        val tops = listOf(y - pill.height / 2, y - clear - pill.height, y + clear).map { it.coerceIn(0f, size.height - pill.height) }
        val steps = maxOf(0, ((size.width / 2 - inset - pill.width / 2) / pill.height).toInt())
        val spots = (0..steps).flatMap { k -> tops.map { Offset(if (end) edge - k * pill.height else edge + k * pill.height, it) } }
        val rect = Rect(spots.firstOrNull { free(Rect(it, pill)) } ?: Offset(edge, tops.last()), pill)
        taken += rect
        rvValuePill(text, rect.topLeft, ink, alpha)
    }

    /** Whether [rect], grown by the clearance, misses the other pills, the live point and every segment of the line. */
    private fun free(rect: Rect): Boolean {
        val zone = rect.inflate(clear)
        if (taken.any { it.overlaps(zone) }) return false
        val step = right / (values.size - 1)
        return values.indices.none { i ->
            val x = i * step
            val y = values[i].takeUnless { it.isNaN() }?.let(scale::y) ?: return@none false
            val next = values.getOrNull(i + 1)?.takeUnless { it.isNaN() }?.let(scale::y) ?: y
            // The segment from this sample to the next crosses the zone's columns somewhere between its two heights.
            x <= zone.right && x + step >= zone.left && maxOf(y, next) >= zone.top && minOf(y, next) <= zone.bottom
        }
    }
}

/**
 * The detail chart's hairlines in [color] over its [plot] height (measured §10.1): a row every [RvChartSize.gridRow] and a
 * column every [RvChartSize.gridColumn], the columns fading in and out at the plot's top and bottom, the rows at the
 * screen's edges.
 */
private fun DrawScope.hairlineGrid(color: Color, plot: Float) {
    val hairline = 1f
    val fade = listOf(Color.Transparent, color, color, Color.Transparent)
    val column = RvChartSize.gridColumn.toPx()
    var x = column
    while (x < size.width) {
        drawLine(Brush.verticalGradient(fade, 0f, plot), Offset(x, 0f), Offset(x, plot), hairline)
        x += column
    }
    var y = hairline / 2
    while (y < plot) {
        drawLine(Brush.horizontalGradient(fade), Offset(0f, y), Offset(size.width, y), hairline)
        y += RvChartSize.gridRow.toPx()
    }
}

/** The scrubbed second: a 1 dp line down the [plot] in the series' [color], and a dot in it on the curve, ringed in [ring]. */
private fun DrawScope.scrubMarker(at: Offset, color: Color, ring: Color, plot: Float) {
    drawLine(color, Offset(at.x, 0f), Offset(at.x, plot), RvChartSize.scrubLine.toPx())
    val dot = RvChartSize.scrubDot.toPx() / 2
    drawCircle(ring, dot + RvChartSize.scrubRing.toPx(), at)
    drawCircle(color, dot, at)
}

/**
 * [values] spread over [0, right], joined by straight segments: at one sample a second the line stays dense and jagged,
 * as Revolut's are, and a spike keeps its sharp tip. A missing sample (NaN) breaks the line; nothing bridges the gap.
 */
private fun polyline(values: List<Float>, lead: Float?, scale: Scale, right: Float): Path {
    val step = right / (values.size - 1)
    return Path().apply {
        var drawing = false
        for (i in (if (lead == null) 0 else -1)..values.lastIndex) {
            val v = if (i < 0) checkNotNull(lead) else values[i]
            when {
                v.isNaN() -> drawing = false

                drawing -> lineTo(i * step, scale.y(v))

                else -> {
                    moveTo(i * step, scale.y(v))
                    drawing = true
                    // A sample alone between two gaps draws as a dot under the round cap, not as nothing.
                    if (values.getOrNull(i + 1)?.isNaN() != false) lineTo(i * step, scale.y(v))
                }
            }
        }
    }
}

/** The area under each unbroken run of [values] over [0, right], down to [bottom]. */
private fun areaUnder(values: List<Float>, lead: Float?, scale: Scale, right: Float, bottom: Float) = Path().apply {
    val step = right / (values.size - 1)
    var drawing = false
    for (i in (if (lead == null) 0 else -1)..values.size) {
        val value = if (i < 0) lead else values.getOrNull(i)
        if (value != null && !value.isNaN()) {
            if (!drawing) moveTo(i * step, bottom)
            lineTo(i * step, scale.y(value))
            drawing = true
        } else if (drawing) {
            lineTo((i - 1) * step, bottom)
            close()
            drawing = false
        }
    }
}

private fun lineStroke(width: Float) = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round)

/** Round dots, as Revolut draws its reference lines: the dotted lines of the library's charts. */
internal fun DrawScope.rvDots() = PathEffect.dashPathEffect(floatArrayOf(DOT_LENGTH, RvChartSize.dottedPitch.toPx()))

private fun DrawScope.dottedAcross(color: Color, y: Float, alpha: Float = 1f) =
    drawLine(color, Offset(0f, y), Offset(size.width, y), RvChartSize.dotted.toPx(), StrokeCap.Round, rvDots(), alpha)

/** A dash this short with round caps draws as a dot. */
private const val DOT_LENGTH = 0.01f
