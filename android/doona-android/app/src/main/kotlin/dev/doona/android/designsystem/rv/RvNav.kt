package dev.doona.android.designsystem.rv

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.max
import dev.doona.android.R
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** A destination of the floating bottom bar: its id (one of the `RV_NAV_*` values), glyph and label. */
internal class RvNavItem(val id: Int, @DrawableRes val icon: Int, @StringRes val label: Int)

internal const val RV_NAV_ACTIVITY = 0
internal const val RV_NAV_POLICY = 1
internal const val RV_NAV_SETTINGS = 2
internal const val RV_NAV_CONNECTIONS = 3

/** The tab homes, the same four on every page that shows the bar: 活動, 策略, 連線 and 設定 (the owner, 2026-11-23). */
internal val RV_NAV = listOf(
    RvNavItem(RV_NAV_ACTIVITY, R.drawable.rv_sym_space_dashboard, R.string.hub_activity),
    RvNavItem(RV_NAV_POLICY, R.drawable.rv_sym_account_tree, R.string.nav_policies),
    RvNavItem(RV_NAV_CONNECTIONS, R.drawable.rv_sym_sync_alt, R.string.rv_nav_connections),
    RvNavItem(RV_NAV_SETTINGS, R.drawable.rv_sym_settings, R.string.hub_settings),
)

/** The tabs the bar shows: [RV_NAV]. */
internal val LocalRvNav = staticCompositionLocalOf { RV_NAV }

/**
 * How a tab switch carries the page a floating nav is on ([dev.doona.android.app.RvKept]): [shift] is how far right of
 * its place the page stands, in its widths, which the bar takes back so it holds still while the pages slide under it;
 * [pill] is where the selected pill stands, in tabs from the first, so it moves in step with the pages. Only the bar of
 * the page the switch brings in ([front]) is drawn: the leaving page's lies under it.
 */
internal class RvTabSlide(val shift: () -> Float, val pill: () -> Float, val front: () -> Boolean)

/** The tab switch that carries the page, or null on a page no tab switch moves. */
internal val LocalRvTabSlide = staticCompositionLocalOf<RvTabSlide?> { null }

/**
 * The floating bottom bar (measured §9): a glass capsule [RvChrome.navInset] in from the sides and [rvNavBottom] above
 * the screen's edge, a filled glyph over a label for each of [LocalRvNav]'s tabs, the one whose id is [selected] on a
 * flat opaque pill, which moves with a tab switch's pages ([LocalRvTabSlide]) while the bar holds still; a tab switch
 * ticks ([HapticFeedbackType.SegmentTick]). A larger font makes the label's line, and so the capsule, taller
 * ([rvNavLabelLine]), never cutting a glyph. [onSelect] gets a tab's id. While [scroll], the page's, moves its content up, it shrinks to icons
 * only, 336 x 52 dp, centred and almost opaque, as Revolut's bar does. Tapping the [selected] tab again first goes to
 * [onReselect], which returns true when it has handled the tap (the app pops back to the tab's root); otherwise the
 * bar glides [scroll] back to its top in [RvMotion.TOP_MS] (G6), at once with animations off, and does nothing for a
 * page without one (null).
 */
@Composable
internal fun RvFloatingNav(
    selected: Int,
    onSelect: (Int) -> Unit,
    glass: RvGlass,
    scroll: ScrollableState?,
    insets: WindowInsets,
    modifier: Modifier = Modifier,
    onReselect: () -> Boolean = { false },
) {
    val motion = Rv.motion
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val slide = LocalRvTabSlide.current
    val shrink = animateFloatAsState(if (rvCollapsedOnScroll(scroll)) 1f else 0f, motion.tween(RvMotion.NAV_MS), label = "nav")
    val pick: (Int) -> Unit = { i ->
        if (i != selected) {
            haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
            onSelect(i)
        } else if (!onReselect() && scroll != null) {
            scope.launch {
                RvFrames.begin(TO_TOP)
                try {
                    when (scroll) {
                        is ScrollState -> scroll.animateScrollTo(0, motion.tween(RvMotion.TOP_MS, RvMotion.Decelerate))
                        is LazyListState -> scroll.glideToTop(motion)
                    }
                } finally {
                    RvFrames.end(TO_TOP)
                }
            }
        }
    }
    val grow = rvNavLabelGrowth()
    // The selected tab's pill: with the pages a tab switch slides, or sliding itself if the selection changes under it.
    val items = LocalRvNav.current
    val at = items.indexOfFirst { it.id == selected }.toFloat()
    val pill = remember { Animatable(at) }
    LaunchedEffect(at) { pill.animateTo(at, motion.tween(RvMotion.AXIS_MS)) }
    BoxWithConstraints(modifier.rvHeld(slide).fillMaxWidth().padding(bottom = rvNavBottom(insets)), contentAlignment = Alignment.BottomCenter) {
        // The labels' one size, from the open capsule's tabs ([rvRowFit]); a label folding away may shrink alone.
        val tab = (maxWidth - RvChrome.navInset * 2 - RvChrome.navPillInset * 2) / items.size
        val labelStyle = rvRowFit(items.map { stringResource(it.label) }, Rv.type.navLabel, tab - RvNavSize.labelInset * 2)
        val open = maxWidth - RvChrome.navInset * 2
        val tall = RvChrome.navHeight + grow
        val colors = Rv.colors
        val tint = colors.navGlass
        val rim = colors.navRim?.let { Modifier.border(RvChrome.navRim, it, CircleShape) } ?: Modifier
        // The capsule folds as it is measured and drawn: shrink is read there, so a frame of the fold composes nothing.
        Row(
            Modifier
                .layout { measurable, constraints ->
                    val s = shrink.value
                    val w = lerp(open, RvChrome.navCollapsedWidth, s).roundToPx().coerceIn(constraints.minWidth, constraints.maxWidth)
                    val h = lerp(tall, RvChrome.navCollapsedHeight, s).roundToPx().coerceIn(constraints.minHeight, constraints.maxHeight)
                    val placeable = measurable.measure(Constraints.fixed(w, h))
                    layout(w, h) { placeable.placeRelative(0, 0) }
                }
                .rvSoftShadow(CircleShape, RvChrome.navShadow, RvChrome.navShadowDrop, RvChrome.NAV_SHADOW_ALPHA)
                .rvGlass(glass, CircleShape) { lerp(tint.over, tint.solid, shrink.value) }
                .then(rim)
                .padding(RvChrome.navPillInset)
                .drawBehind {
                    val w = size.width / items.size
                    translate(left = (slide?.pill?.invoke() ?: pill.value) * w) { drawOutline(CircleShape.createOutline(Size(w, size.height), layoutDirection, this), colors.navPill) }
                }
                .selectableGroup(),
        ) {
            items.forEach { item -> NavItem(item, item.id == selected, { shrink.value }, labelStyle, Modifier.weight(1f)) { pick(item.id) } }
        }
    }
}

/**
 * One destination: the glyph over its label, in the tabs' one [labelStyle], on the pill when [selected]; [shrink] fades
 * the label out and the glyph down.
 */
@Composable
private fun NavItem(item: RvNavItem, selected: Boolean, shrink: () -> Float, labelStyle: TextStyle, modifier: Modifier, onClick: () -> Unit) {
    val colors = Rv.colors
    val ink = if (selected) colors.text else colors.textSecondary
    val label = stringResource(item.label)
    Column(
        modifier
            .fillMaxHeight()
            .clip(CircleShape)
            .selectable(selected, interactionSource = null, indication = rvPressIndication(CircleShape), role = Role.Tab, onClick = onClick)
            // The tab's one name, whether or not its label is composed: a collapsed bar draws icons only. A content
            // description is read in place of the text it merges with, so the name is not read twice.
            .semantics { contentDescription = label },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        RvGlyph(item.icon, { lerp(RvChrome.navGlyph, RvChrome.navCollapsedGlyph, shrink()) }, ink)
        val line = rvNavLabelLine()
        val fit = rvShrinkToFit(labelStyle)
        // Folded, the gap and the label's box are 0 high and the label is clear: they stay composed and take no room.
        Spacer(Modifier.foldingHeight(RvChrome.navLabelGap, shrink))
        // The label keeps its line while the capsule folds, so only its width can make it smaller: a word too long
        // for the tab (Connections at 92 of 93 dp) shrinks to fit, whole, inside the pill's round ends.
        val box = Modifier.foldingHeight(line, shrink).graphicsLayer { alpha = (1 - 2 * shrink()).coerceAtLeast(0f) }.padding(horizontal = RvNavSize.labelInset)
        Box(box, contentAlignment = Alignment.TopCenter) {
            RvText(
                label,
                labelStyle,
                Modifier.wrapContentHeight(Alignment.Top, unbounded = true).height(line),
                color = ink,
                align = TextAlign.Center,
                autoSize = fit,
            )
        }
    }
}

/**
 * The bar held still while [slide] carries its page: placed back by as much as the page moved, in the page's width
 * (the bar's, which fills it), and drawn only on the page coming in. Both are read as the bar is placed and drawn.
 */
private fun Modifier.rvHeld(slide: RvTabSlide?): Modifier = if (slide == null) {
    this
} else {
    layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) { placeable.place(-(slide.shift() * placeable.width).roundToInt(), 0) }
    }.graphicsLayer { alpha = if (slide.front()) 1f else 0f }
}

/** [full] high, less the share [shrink] has folded away, read as it is measured. */
private fun Modifier.foldingHeight(full: Dp, shrink: () -> Float): Modifier = layout { measurable, constraints ->
    val h = (full * (1 - shrink())).roundToPx().coerceIn(constraints.minHeight, constraints.maxHeight)
    val placeable = measurable.measure(constraints.copy(minHeight = h, maxHeight = h))
    layout(placeable.width, h) { placeable.placeRelative(0, 0) }
}

/** How far the capsule's bottom sits above the screen's edge: 40 dp, or more above a taller system bar. */
@Composable
internal fun rvNavBottom(insets: WindowInsets): Dp {
    val bar = with(LocalDensity.current) { insets.getBottom(this).toDp() }
    return max(RvChrome.navBottom, bar + RvChrome.navAboveInset)
}

/**
 * The space every page with the capsule keeps free at its end: the capsule, as tall as the font size makes it, and
 * [RvChrome.navGap] between it and the last card once the page is scrolled to its end (item 3).
 */
@Composable
internal fun rvNavClearance(insets: WindowInsets): Dp = rvNavBottom(insets) + RvChrome.navHeight + rvNavLabelGrowth() + RvChrome.navGap

/** From the screen's edge to the open capsule's middle, as tall as the font size makes it: [RvNavFade]'s height. */
@Composable
internal fun rvNavMiddle(insets: WindowInsets): Dp = rvNavBottom(insets) + (RvChrome.navHeight + rvNavLabelGrowth()) / 2

/**
 * A label's line: the 15 sp label's line height at the phone's font size, never less than [RvChrome.navLabel], so a
 * larger font does not cut the glyphs' bottoms (ruler audit finding 1).
 */
@Composable
private fun rvNavLabelLine(): Dp = with(LocalDensity.current) { max(RvChrome.navLabel, Rv.type.navLabel.lineHeight.toDp()) }

/** What a larger font adds to the capsule's height: the label's line beyond [RvChrome.navLabel], 0 at the default size. */
@Composable
private fun rvNavLabelGrowth(): Dp = rvNavLabelLine() - RvChrome.navLabel

/**
 * Whether the capsule is collapsed: from the moment [scroll] moves the content up until it moves it back down or
 * reaches the top, as Revolut's bar follows the direction of the scroll. Without a scroll it stays open.
 */
@Composable
private fun rvCollapsedOnScroll(scroll: ScrollableState?): Boolean {
    var collapsed by remember { mutableStateOf(false) }
    LaunchedEffect(scroll) {
        if (scroll == null) return@LaunchedEffect
        var last = scroll.position()
        snapshotFlow { scroll.position() }.collect { now ->
            if (now <= 0 || now < last) {
                collapsed = false
            } else if (now > last) {
                collapsed = true
            }
            last = now
        }
    }
    return collapsed
}

/** How far [this] is scrolled, to compare two reads: a lazy list by its first visible item, then the offset in it. */
private fun ScrollableState.position(): Long = when (this) {
    is LazyListState -> (firstVisibleItemIndex.toLong() shl Int.SIZE_BITS) + firstVisibleItemScrollOffset
    is ScrollState -> value.toLong()
    else -> 0
}

/**
 * Brings a lazy list back to its first item as a column glides ([RvMotion.TOP_MS], decelerating), at once with animations
 * off. The rows above are not laid out, so the way back is reckoned from the rows in sight, and the list then lands on
 * its first item exactly; a finger on the list stops the glide where it is.
 */
private suspend fun LazyListState.glideToTop(motion: RvMotionScale) {
    val seen = layoutInfo.visibleItemsInfo
    if (!motion.instant && seen.isNotEmpty()) {
        val row = seen.sumOf { it.size }.toFloat() / seen.size + layoutInfo.mainAxisItemSpacing
        animateScrollBy(-(firstVisibleItemIndex * row + firstVisibleItemScrollOffset), motion.tween(RvMotion.TOP_MS, RvMotion.Decelerate))
    }
    scrollToItem(0)
}

private const val TO_TOP = "tab-to-top"

internal object RvNavSize {
    /** A label's room inside its tab: clear of the selected pill's round ends at the label's height. */
    val labelInset = 8.dp
}
