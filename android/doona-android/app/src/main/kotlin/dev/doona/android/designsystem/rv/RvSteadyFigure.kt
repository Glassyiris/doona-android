package dev.doona.android.designsystem.rv

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth

/**
 * The 活動 hero's live rate ([RvHero]'s sizes: the integer at 44 sp, the decimal and unit at 32 sp), laid out on its own
 * width: see [RvSteadyFigure]. Where its place is centred and a digit or the unit changes its width, it glides to its
 * new centre ([rvMoves]). A screen reader hears [description].
 */
@Composable
internal fun RvSteadyHero(amount: RvAmount, description: String, modifier: Modifier = Modifier) {
    val (whole, decimals) = rvSplitDecimals(amount.number, LocalConfiguration.current.locales[0])
    RvSteadyFigure(whole, decimals, amount.unit, Rv.type.hero, Rv.type.heroSmall, rvLine(modifier.rvMoves(), description))
}

/** A card's live rate ([RvFigureText]'s card sizes), laid out on its own width: see [RvSteadyFigure]. */
@Composable
internal fun RvSteadyCardFigure(amount: RvAmount, description: String, modifier: Modifier = Modifier) {
    RvSteadyFigure(amount.number, "", amount.unit, Rv.type.cardValue, Rv.type.cardUnit, rvLine(modifier, description))
}

/**
 * A tile's live rate ([RvSparkTile]'s sizes), the unit right after the number. Where the widest of [widest] does not fit
 * the tile's width (a large font size), number and unit shrink together to the largest step at which it does
 * ([rvFitSize]), so the two tiles side by side, fitting the same widest, take one size, and the size holds as the rate
 * moves.
 */
@Composable
internal fun RvSteadyTileFigure(figure: RvFigure, widest: List<RvFigure>, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val type = Rv.type
    val leadStyle = type.tileValue.copy(color = Rv.colors.text)
    val unitStyle = type.tileUnit.copy(color = Rv.colors.text)
    // Its number and unit read as two texts of the tile, a button that merges them. The widest line at full size, in px; the layout shrinks the figure to fit it. Measured in composition, so the
    // tile's intrinsic height (a [RvTileRow] asks for it) needs no subcomposition.
    val total = remember(widest, leadStyle, unitStyle, measurer) {
        widest.maxOf { measurer.measure(it.whole, leadStyle).size.width } + widest.maxOf { measurer.measure(it.unit, unitStyle).size.width }
    }
    Layout(
        {
            BasicText(figure.whole, style = leadStyle, maxLines = 1, autoSize = RvShare(leadStyle.fontSize, total))
            BasicText(figure.unit, style = unitStyle, maxLines = 1, autoSize = RvShare(unitStyle.fontSize, total))
        },
        modifier.testTag(RvPart.TEXT_LINE),
    ) { measurables, constraints ->
        val free = constraints.copy(minWidth = 0, minHeight = 0)
        val lead = measurables[0].measure(free)
        val unit = measurables[1].measure(free)
        val base = maxOf(lead[FirstBaseline], unit[FirstBaseline])
        val height = maxOf(base - lead[FirstBaseline] + lead.height, base - unit[FirstBaseline] + unit.height)
        layout(constraints.constrainWidth(lead.width + unit.width), constraints.constrainHeight(height)) {
            lead.place(0, base - lead[FirstBaseline])
            unit.place(lead.width, base - unit[FirstBaseline])
        }
    }
}

/** [size] shrunk as a line [width] px wide at it shrinks to fit the width given ([rvFitSize]): a tile figure's parts, one share. */
private class RvShare(private val size: TextUnit, private val width: Int) : TextAutoSize {
    override fun TextAutoSizeLayoutScope.getFontSize(constraints: Constraints, text: AnnotatedString): TextUnit =
        size * (rvFitSize(size.value, width.toFloat(), constraints.maxWidth.toFloat()) / size.value)

    override fun equals(other: Any?) = other is RvShare && other.size == size && other.width == width

    override fun hashCode() = 31 * size.hashCode() + width
}

/**
 * The 活動 hero's second line: [icon] tight before the live rate [amount] in [style] and [color]. Centred, it glides to
 * its new centre ([rvMoves]) when the rate's width changes. A screen reader hears [description].
 */
@Composable
internal fun RvSteadyInline(@DrawableRes icon: Int, amount: RvAmount, color: Color, style: TextStyle, description: String, modifier: Modifier = Modifier) {
    Row(rvLine(modifier.rvMoves(), description), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(RvSpace.tight)) {
        RvGlyph(icon, RvSize.inlineGlyph, color)
        RvSteadyFigure(amount.number, "", amount.unit, style, style, Modifier, color)
    }
}

/** One stop for a screen reader, which hears [description], measured as one line ([RvPart.TEXT_LINE]). */
private fun rvLine(modifier: Modifier, description: String): Modifier =
    modifier.testTag(RvPart.TEXT_LINE).clearAndSetSemantics { contentDescription = description }

/**
 * A live figure on its own width: [lead], then [tail] (the decimal, one digit), then [unit], on one baseline, in tabular
 * digits ([Rv.type]), so a change that keeps the number of digits and the unit keeps the width and moves nothing.
 */
@Composable
private fun RvSteadyFigure(lead: String, tail: String, unit: String, leadStyle: TextStyle, tailStyle: TextStyle, modifier: Modifier, color: Color = Rv.colors.text) {
    Row(modifier) {
        BasicText(lead, Modifier.alignByBaseline(), leadStyle.copy(color = color), maxLines = 1)
        if (tail.isNotEmpty()) BasicText(tail, Modifier.alignByBaseline(), tailStyle.copy(color = color), maxLines = 1)
        BasicText(unit, Modifier.alignByBaseline(), tailStyle.copy(color = color), maxLines = 1)
    }
}
