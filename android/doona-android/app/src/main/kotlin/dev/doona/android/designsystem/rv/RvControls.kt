package dev.doona.android.designsystem.rv

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.roundToIntRect
import dev.doona.android.R

// The sample's controls, one of each: range chip, segmented control, chart tool disc, value pill, primary button, text
// field, switch and radio.

/** The geometry of the switch and the radio (measured §13.4; Addendum A: a thinner track under the 19 dp thumb). */
internal object RvControlSize {
    val switchWidth = 50.dp
    val switchHeight = 27.dp
    val switchTrackWidth = 34.dp
    val switchTrackHeight = 14.dp
    val switchThumb = 19.dp
    val switchThumbShadow = 1.dp
    val switchThumbRing = 1.dp
    val switchTrackRim = 1.dp
    val radio = 24.dp
    val radioStroke = 2.dp
    val radioDot = 12.dp

    /** A tag or status chip (§8: Revolut's tag chips are 36 dp tall, full round, with a 16 dp leading glyph). */
    val tag = 36.dp
    val tagPad = 12.dp
    val tagGlyph = 16.dp

    /** A filter chip (§8 small action button): 40 dp tall, 16 dp before the label, 12 dp after the 16 dp chevron. */
    val chip = 40.dp
    val chipStart = 16.dp
    val chipEnd = 12.dp
    val chipGlyph = 16.dp

    /**
     * The primary button, node detail's approved floating pill moved here (§8, N06: 52 dp, over the 48 dp target), and
     * its soft shadow, cast from its own shape (S7-16).
     */
    val primary = 52.dp
    val primaryShadow = 12.dp
    val primaryShadowDrop = 4.dp

    /** The secondary button in a card or a sheet (revolut-ux3 §3: Revolut's in-card button, 40 dp, full round). */
    val secondary = 40.dp

    /**
     * The text field: the search pill's shape (measured §4, full round) at the primary button's 52 dp, its text 16 dp in
     * as a row's is, its label 8 dp above it as a round action's label sits under its disc (§6), and a 1 dp ring for
     * focus, as the switch's on track is outlined.
     */
    val field = 52.dp
    val fieldRing = 1.dp
    val fieldTrailing = 4.dp

    /** A field of several lines: its text this far from its top and bottom, so one line sits as in [field]: (52 − 26) / 2 for its 26 dp line. */
    val fieldInset = 13.dp
}

/**
 * A filter chip under a pushed page's large title, Revolut's small action button (`Personal ▾`, `This month ▾`): the
 * label on the segment track's fill and a chevron that says it opens a choice. The 40 dp pill is its layout box, so the
 * header measures from its visible edge (spacing audit row 3); its target reaches 48 dp (S7-07) through Compose's touch
 * target expansion, which does not move the layout.
 */
@Composable
internal fun RvFilterChip(label: String, onClick: (() -> Unit)?, modifier: Modifier = Modifier) {
    val size = RvControlSize
    val fill = Modifier.clip(CircleShape).background(Rv.colors.segmentTrack)
    val press = if (onClick != null) {
        Modifier.rvPress(CircleShape, Role.Button, onClick, fill = fill)
    } else {
        fill.graphicsLayer { alpha = RvAlpha.DISABLED }.semantics(mergeDescendants = true) {
            role = Role.Button
            disabled()
        }
    }
    Row(
        modifier
            .heightIn(min = size.chip)
            .then(press)
            .padding(start = size.chipStart, end = size.chipEnd, top = RvSpace.tight, bottom = RvSpace.tight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RvSpace.tight),
    ) {
        // A new choice fades its label through; the chip and its chevron stay.
        RvFadeThrough(label, "chip label", Modifier.weight(1f, fill = false), Alignment.CenterStart) { RvText(it, Rv.type.rowTitle) }
        RvGlyph(R.drawable.rv_sym_keyboard_arrow_down, size.chipGlyph, Rv.colors.text)
    }
}

/**
 * A row of Revolut's range chips (measured §8), [labels] in order, the [selected] one raised, [RvChartSize.rangeGap]
 * apart: under a chart it picks the range; under a node list's search it picks the order. The labels take one size, the
 * largest at which the whole row fits its width ([rvChipRowFit]), and every pill grows with that size's line, keeping
 * [RvChartSize.rangeInset] above and below it, so at a large font size no label is cut or runs past its pill. The chosen
 * chip's label is bold after a check ([RvChoiceLabel], [rvRangeFit]): every chip is as wide as its bold label, so the
 * weight moves nothing, and the chosen one is wider by the check's room, so a choice moves the pills between the old and
 * the new one by that room.
 */
@Composable
internal fun RvRangeRow(labels: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, disabledIndex: Int = -1) {
    var width by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val fit = rvRangeFit(labels, with(density) { width.toDp() })
    val height = maxOf(RvChartSize.range, with(density) { fit.style.lineHeight.toDp() } + RvChartSize.rangeInset * 2)
    val pick = rvPick(selected, onSelect)
    Row(modifier.fillMaxWidth().onSizeChanged { width = it.width }.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(RvChartSize.rangeGap)) {
        labels.forEachIndexed { i, label -> RvRangePill(label, i == selected, fit, height, i != disabledIndex) { pick(i) } }
    }
}

/**
 * One of a few choices in a row, Revolut's range chip: only the selected one has a fill, raised off the page; no track.
 * The pill ([height], 36 dp at the default size) is its layout box, so a row of them measures from its visible edge; its
 * target reaches 48 dp through Compose's touch target expansion, which does not move the layout.
 */
@Composable
private fun RvRangePill(label: String, selected: Boolean, fit: RvRangeFit, height: Dp, enabled: Boolean, onClick: () -> Unit) {
    val colors = Rv.colors
    val motion = Rv.motion
    val bold = rvBoldWidth(label, fit.style)
    // As the segmented control's pill: the raised fill, the ink and the check's room move in [RvMotion.SLIDE_MS].
    val lift by animateFloatAsState(if (selected) 1f else 0f, motion.tween(RvMotion.SLIDE_MS), label = "range fill")
    val room by animateDpAsState(fit.room(selected), motion.tween(RvMotion.SLIDE_MS), label = "range room")
    val shade = (if (selected) colors.text else colors.textSecondary).let { if (enabled) it else it.copy(alpha = RvAlpha.DISABLED) }
    val ink by animateColorAsState(shade, motion.tween(RvMotion.SLIDE_MS), label = "range ink")
    val source = remember { MutableInteractionSource() }
    // The raised fill shrinks with the label under the press.
    Box(Modifier.height(height).testTag(RvPart.FRAME).rvPressScale(source)) {
        if (lift > 0f) Box(Modifier.matchParentSize().then(if (lift < 1f) Modifier.graphicsLayer { alpha = lift } else Modifier).rvRaised(CircleShape))
        Box(
            Modifier
                .fillMaxHeight()
                .clip(CircleShape)
                .selectable(selected, enabled = enabled, interactionSource = source, indication = rvPressIndication(CircleShape), role = Role.Tab, onClick = onClick)
                .padding(horizontal = RvChartSize.rangePad),
            contentAlignment = Alignment.Center,
        ) { RvChoiceLabel(label, selected, fit.style, Rv.type.action, ink, Modifier.widthIn(min = bold + room), check = fit.check) }
    }
}

/** How far a raised chip's shadow reaches under it in this theme; dark draws no shadow (its pill is a lighter fill). */
internal val rvRaisedReach: Dp
    @Composable get() = if (Rv.colors.raisedShadow) RvChartSize.rangeShadowReach else 0.dp // literal: no shadow, so no reach

/** A raised control's fill in [shape]: a surface over a soft shadow in light, a lighter container in dark. */
@Composable
internal fun Modifier.rvRaised(shape: Shape): Modifier {
    val colors = Rv.colors
    val lift = if (colors.raisedShadow) Modifier.shadow(RvChartSize.rangeShadow, shape) else Modifier
    val rim = colors.raisedRim?.let { Modifier.border(RvChrome.ring, it, shape) } ?: Modifier
    return then(lift).clip(shape).background(colors.raised).then(rim)
}

/**
 * Revolut's segmented control (measured §8) in the owner's look E (rv-fix-4e), the one slider of every page: a 40 dp
 * pill track, visible on any surface, [options] in equal parts, each after its glyph when [glyphs] gives one drawable
 * per option, the [selected] one on a raised pill 2 dp inside it (a soft shadow in light, a rim in dark). The labels
 * take one size, bold as the chosen one is ([rvSegmentParts]), and the control grows with the line of the full size at a
 * large font size ([rvSegmentHeight]), so no label is cut; the labels' own fitted size, which a skeleton cannot know,
 * never changes its height. Where a label does not fit its equal part at the full size, the parts take the labels'
 * widths first (`TCP/UDP｜TCP｜UDP` at 200%, s1125c: they shrank), and only labels that do not fit even so shrink
 * together. The track is the control's layout box, so what is above and below it measures from its visible edge
 * (spacing audit row 4); each part's target reaches 48 dp through Compose's touch target expansion, which does not move
 * the layout. The press shrinks and lights only its part, not the sliding pill. [disabledIndex]'s part, or every part unless [enabled], dims and takes no tap.
 */
@Composable
internal fun RvSegmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, glyphs: List<Int> = emptyList(), disabledIndex: Int = -1, enabled: Boolean = true) {
    val colors = Rv.colors
    val motion = Rv.motion
    // Each segment's pill as the row lays it out; one raised pill rests there and slides to the next selection.
    val slots = remember(options.size) { mutableStateListOf<IntRect?>().apply { repeat(options.size) { add(null) } } }
    var width by remember { mutableIntStateOf(0) }
    val (style, weights) = rvSegmentParts(options, glyphs.isNotEmpty(), width)
    val pick = rvPick(selected, onSelect)
    Box(modifier.fillMaxWidth().height(rvSegmentHeight(Rv.type.segment)).onSizeChanged { width = it.width }.testTag(RvPart.SEGMENTED)) {
        Box(Modifier.matchParentSize().clip(CircleShape).background(colors.segmentTrack))
        slots.getOrNull(selected)?.let { slot ->
            // Its width moves with it, so between parts of unequal width its edges do not jump.
            val x by animateIntAsState(slot.left, motion.tween(RvMotion.SLIDE_MS), label = "segment")
            val w by animateIntAsState(slot.width, motion.tween(RvMotion.SLIDE_MS), label = "segment width")
            Box(Modifier.align(Alignment.TopStart).offset { IntOffset(x, slot.top) }.exactSize(w, slot.height).rvRaised(CircleShape))
        }
        Row(Modifier.fillMaxSize()) {
            options.forEachIndexed { i, label ->
                val source = remember { MutableInteractionSource() }
                val shade = (if (i == selected) colors.text else colors.textSecondary).let { if (enabled && i != disabledIndex) it else it.copy(alpha = RvAlpha.DISABLED) }
                val ink by animateColorAsState(shade, motion.tween(RvMotion.SLIDE_MS), label = "ink")
                Box(
                    Modifier
                        .weight(weights[i])
                        .fillMaxHeight()
                        .selectable(i == selected, enabled = enabled && i != disabledIndex, interactionSource = source, indication = null, role = Role.Tab) { pick(i) }
                        .padding(RvChartSize.segmentInset)
                        .onPlaced { placed -> placed.boundsInParent().roundToIntRect().let { if (slots[i] != it) slots[i] = it } }
                        // After onPlaced, so the raised pill's slot is the part's laid out bounds, not its shrinking ones.
                        .rvPressScale(source)
                        .clip(CircleShape)
                        .indication(source, rvPressIndication(CircleShape)),
                    contentAlignment = Alignment.Center,
                ) { RvSegmentLabel(label, glyphs.getOrNull(i), i == selected, style, ink) }
            }
        }
    }
}

/**
 * Labels' size, bold as the chosen one is set, and parts' weights: full size in equal parts, else in parts as wide as the
 * labels, else [rvRowFit]'s.
 */
@Composable
private fun rvSegmentParts(options: List<String>, glyph: Boolean, width: Int): Pair<TextStyle, List<Float>> {
    val style = Rv.type.segment.rvChosen()
    val density = LocalDensity.current
    // Each part keeps a check's room, as the chosen one is set, so a choice never cuts or wraps its label.
    val pad = with(density) { (RvChartSize.segmentInset + RvChartSize.rangePad) * 2 + rvCheckReserve + if (glyph) RvChartSize.segmentGlyph + RvChartSize.segmentGlyphGap else 0.dp } // literal: no glyph
    val fit = rvRowFit(options, style, maxOf(RvSpace.none, with(density) { (width / maxOf(1, options.size)).toDp() } - pad))
    val measurer = rememberTextMeasurer()
    val need = remember(options, style, measurer, pad, density) { options.map { measurer.measure(scripted(it), style, maxLines = 1).size.width + with(density) { pad.toPx() } } }
    return when {
        width == 0 || options.isEmpty() || fit == style -> style to options.map { 1f }
        need.sum() <= width -> style to need.map { it + (width - need.sum()) / options.size }
        else -> fit to options.map { 1f }
    }
}

/**
 * The control's height for labels in [style]: [RvChartSize.segment], or the labels' line and the pill's inset above and
 * below it where that is more, as at font scale 2.0, so a label is never cut at the top or the bottom. [RvSegmented] and
 * its skeleton pass the full [Rv.type.segment], not the fitted size, which the skeleton cannot know without the labels:
 * Android scales fonts non-linearly, so at 2.0 the full line is 36.5 dp and the control 40.5 dp, against 40.0 where the
 * fitted labels were a step smaller (fs200 of 依 App, 策略's flow and the rule editor); at 1.0 and 1.15 it is 40.0.
 */
@Composable
internal fun rvSegmentHeight(style: TextStyle): Dp {
    val line = with(LocalDensity.current) { style.lineHeight.toDp() }
    return maxOf(RvChartSize.segment, line + RvChartSize.segmentInset * 2)
}

/** A segment's label in [style] (the bold one) and [color], after its [glyph] when it has one; [chosen], bold after a check. */
@Composable
private fun RvSegmentLabel(text: String, @DrawableRes glyph: Int?, chosen: Boolean, style: TextStyle, color: Color) {
    RvChoiceLabel(text, chosen, style, Rv.type.segment, color, glyph = glyph)
}

/** [onSelect] with the tab bar's tick when the choice changes ([RvNav]): a choice of [RvSegmented] or [RvRangeRow]. */
@Composable
private fun rvPick(selected: Int, onSelect: (Int) -> Unit): (Int) -> Unit {
    val haptic = LocalHapticFeedback.current
    return { i ->
        if (i != selected) haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
        onSelect(i)
    }
}

/** Exactly [width] by [height] pixels, so a part placed from another's measured bounds matches it to the pixel. */
private fun Modifier.exactSize(width: Int, height: Int): Modifier = layout { measurable, _ ->
    val placeable = measurable.measure(Constraints.fixed(width, height))
    layout(width, height) { placeable.place(0, 0) }
}

/**
 * The page's one main action, Revolut's full-width pill (§8): node detail's approved 'Get started' pill, moved here. One
 * style, the ink's fill (white in dark, Addendum A) with the page's colour as its label, the soft shadow under it in
 * light. Pressed, it shrinks ([rvPressScale]) and the label's colour lies over the fill as the state layer, coming up in
 * [RvMotion.PRESS_MS] as a row's does;
 * disabled, the button stays flat at [RvAlpha.DISABLED] and takes no press, its fill and shadow turning to it and back
 * ([RvSpring.Fast], effects). At least [RvControlSize.primary] tall, so the whole pill is the target. [interactionSource]
 * lets a caller (or a test) observe or drive the press. While [busy] (its action runs) the label gives way to the busy
 * bar a round action shows, fading through as [RvAction]'s glyph does: the pill keeps its place, size and fill, reads as
 * busy rather than disabled, and ignores a tap, so nothing is sent twice.
 */
@Composable
internal fun RvPrimaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource? = null,
    busy: Boolean = false,
) {
    val colors = Rv.colors
    val size = RvControlSize
    val fill = if (colors.dark) Color.White else colors.text
    val source = interactionSource ?: remember { MutableInteractionSource() }
    val press = rvPressLevel(source)
    // Disabled, the pill is opaque in the colour its faded fill gives over the page, so a list scrolling under a floating
    // action never shows through it; its label in the page's colour looks as it did faded. Between the two its fill and
    // its shadow turn as the switch's track does.
    val on by animateFloatAsState(if (enabled) 1f else 0f, Rv.motion.effects(RvSpring.Fast), label = "primary enabled")
    val live = lerp(fill, colors.page.copy(alpha = RvAlpha.PRESSED).compositeOver(fill), press.value)
    val faded = fill.copy(alpha = RvAlpha.DISABLED).compositeOver(colors.page)
    val shown = when (on) {
        1f -> live
        0f -> faded
        else -> lerp(faded, live, on)
    }
    val lift = if (on > 0f) Modifier.rvSoftShadow(CircleShape, size.primaryShadow, size.primaryShadowDrop, RvAlpha.CTA_SHADOW * on) else Modifier
    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = size.primary)
            .rvPressScale(source)
            .then(lift)
            .clip(CircleShape)
            .background(shown)
            .clickable(interactionSource = source, indication = null, enabled = enabled, role = Role.Button) { if (!busy) onClick() }
            .indication(source, rvFocusIndication(CircleShape))
            .padding(horizontal = RvSpace.gutter, vertical = RvSpace.tight),
        contentAlignment = Alignment.Center,
    ) {
        RvFadeThrough(busy, "busy") { working ->
            // The label keeps its room under the bar, so the pill keeps its height at any font size, and is still read.
            Box(if (working == busy) Modifier else Modifier.clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                RvText(label, Rv.type.button, if (working) Modifier.alpha(0f) else Modifier, color = colors.page, align = TextAlign.Center)
                if (working) RvBusy(Modifier.width(RvSize.busy))
            }
        }
    }
}

/**
 * A card's or a sheet's secondary action, Revolut's in-card button (revolut-ux3 §3): a full-width pill at least
 * [RvControlSize.secondary] tall on the filter chip's neutral fill (the segment track, which reads on a card, a sheet
 * and the page), its 17 sp semibold [label] in ink, centred; pressed, the state layer. It never takes a hue, so it never
 * pairs a green or teal action with a red glyph. Its target reaches 48 dp through Compose's touch target expansion.
 * Disabled, the whole pill is at [RvAlpha.DISABLED] and takes no press. Floating where a page scrolls under it, it takes
 * the colour it stands on as [over] and, as [RvPrimaryButton], is opaque in the colours it shows there, faded or not,
 * so nothing under it shows through. In [RvButtonPair] it takes the main pill's [height] and [labelStyle].
 */
@Composable
internal fun RvSecondaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    over: Color? = null,
    height: Dp = RvControlSize.secondary,
    labelStyle: TextStyle = Rv.type.action,
) {
    val colors = Rv.colors
    val track = over?.let { colors.segmentTrack.compositeOver(it) } ?: colors.segmentTrack
    val faded = { color: Color -> if (enabled || over == null) color else color.copy(alpha = RvAlpha.DISABLED).compositeOver(over) }
    // A pill with nothing under it to hide fades as one layer.
    val layer = if (enabled || over != null) Modifier else Modifier.graphicsLayer { alpha = RvAlpha.DISABLED }
    val fill = Modifier.clip(CircleShape).background(faded(track))
    val press = if (enabled) {
        Modifier.rvPress(CircleShape, Role.Button, onClick, fill = fill)
    } else {
        fill.semantics(mergeDescendants = true) {
            role = Role.Button
            disabled()
        }
    }
    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = height)
            .then(layer)
            .then(press)
            .padding(horizontal = RvSpace.gutter, vertical = RvSpace.tight),
        contentAlignment = Alignment.Center,
    ) { RvText(label, labelStyle, color = faded(colors.text), align = TextAlign.Center) }
}

/**
 * A tag chip on a card's header (`v0.2`), Revolut's tag chip (measured §8, [RvControlSize.tag]): full round, the pill's
 * fill and ink, flat.
 * It is not the floating readout pill: tags cast no shadow (N-04).
 */
@Composable
internal fun RvTag(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier.heightIn(min = RvControlSize.tag).clip(CircleShape).background(Rv.colors.pill).padding(horizontal = RvControlSize.tagPad),
        contentAlignment = Alignment.Center,
    ) { RvText(text, Rv.type.pill, color = Rv.colors.textSecondary) }
}

/** The pill's look for a canvas: its fill, and whether it casts the soft shadow. */
internal class RvPillInk(val fill: Color, val shadow: Boolean)

/** The size of the value pill round [text]. */
internal fun DrawScope.rvPillSize(text: TextLayoutResult) = Size(text.size.width + 2 * RvChartSize.pillPadH.toPx(), RvChartSize.pill.toPx())

/**
 * The value pill drawn on a canvas at [topLeft], with [text] centred in it; the shadow is two soft steps under it. The
 * whole pill fades by [alpha], as a chart's series does while its range changes.
 */
internal fun DrawScope.rvValuePill(text: TextLayoutResult, topLeft: Offset, ink: RvPillInk, alpha: Float = 1f) {
    val size = rvPillSize(text)
    val radius = CornerRadius(size.height / 2)
    if (ink.shadow) {
        val step = RvChartSize.pillShadow.toPx() / 2
        drawRoundRect(Color.Black.copy(alpha = RvAlpha.PILL_SHADOW_FAR), topLeft + Offset(0f, step * 2), size, radius, alpha = alpha)
        drawRoundRect(Color.Black.copy(alpha = RvAlpha.PILL_SHADOW_NEAR), topLeft + Offset(0f, step), size, radius, alpha = alpha)
    }
    drawRoundRect(ink.fill, topLeft, size, radius, alpha = alpha)
    // NaN leaves the text's own colour as it is; only a fading pill changes it.
    val center = topLeft + Offset((size.width - text.size.width) / 2, (size.height - text.size.height) / 2)
    drawText(text, topLeft = center, alpha = if (alpha < 1f) alpha else Float.NaN)
}

/**
 * Revolut's switch (§13.4, Addendum A): a 34 dp track, a 19 dp thumb, in its 50 × 27 dp node less the room left of the
 * track, so the text stands 12 dp from the track that shows (owner, q-s1125c-switchgap; that room made it 20). On, the accent thumb
 * over its tint (outlined where needed); off, a light thumb on [RvColors.control]. A change slides the thumb ([RvSpring.Fast], spatial)
 * while the track, its rim (fading, never at once) and the thumb turn colour ([RvSpring.Fast], effects). The row owns the toggle.
 */
@Composable
internal fun RvSwitch(checked: Boolean, modifier: Modifier = Modifier) {
    val colors = Rv.colors
    val size = RvControlSize
    val room = (size.switchWidth - size.switchTrackWidth) / 2
    val off = -(size.switchThumb - size.switchTrackHeight) / 2
    val x by animateDpAsState(if (checked) off + size.switchTrackWidth - size.switchTrackHeight else off, Rv.motion.spatial(RvSpring.Fast), label = "thumb")
    val track by animateColorAsState(if (checked) colors.switchOnTrack else colors.control, Rv.motion.effects(RvSpring.Fast), label = "track")
    val thumb by animateColorAsState(if (checked) colors.switchOnThumb else colors.switchOffThumb, Rv.motion.effects(RvSpring.Fast), label = "thumb colour")
    val rim = colors.switchOnRim?.let { on -> animateColorAsState(if (checked) on else on.copy(alpha = 0f), Rv.motion.effects(RvSpring.Fast), label = "rim").value } // literal: the rim fades out to transparent
    Box(modifier.size(size.switchWidth - room, size.switchHeight).clearAndSetSemantics { testTag = RvRowPart.SWITCH }) {
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .size(size.switchTrackWidth, size.switchTrackHeight)
                .clip(CircleShape)
                .background(track)
                .then(rim?.let { Modifier.border(size.switchTrackRim, it, CircleShape) } ?: Modifier),
        )
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .offset(x = x)
                .size(size.switchThumb)
                .shadow(size.switchThumbShadow, CircleShape)
                .background(thumb, CircleShape)
                // Off, the light thumb keeps an edge of the track's grey, so it does not melt into the card (L-10).
                .then(if (checked) Modifier else Modifier.border(size.switchThumbRing, colors.control, CircleShape)),
        )
    }
}

/**
 * A radio: a 2 dp ring in [RvColors.control], in the accent with a dot inside once selected. The ring turns colour as the
 * switch's track does ([RvSpring.Fast], effects) and the dot grows in and shrinks out as the current node's check does
 * ([RvMotion.FADE_MS]).
 */
@Composable
internal fun RvRadio(selected: Boolean, modifier: Modifier = Modifier) {
    val motion = Rv.motion
    val ring by animateColorAsState(if (selected) Rv.colors.positive else Rv.colors.control, motion.effects(RvSpring.Fast), label = "radio ring")
    val dot by animateFloatAsState(if (selected) 1f else 0f, motion.tween(RvMotion.FADE_MS), label = "radio dot")
    Canvas(modifier.size(RvControlSize.radio).clearAndSetSemantics { testTag = RvRowPart.RADIO }) {
        val stroke = RvControlSize.radioStroke.toPx()
        drawCircle(ring, radius = (size.minDimension - stroke) / 2, style = Stroke(stroke))
        if (dot > 0f) drawCircle(ring, radius = RvControlSize.radioDot.toPx() / 2 * dot)
    }
}
