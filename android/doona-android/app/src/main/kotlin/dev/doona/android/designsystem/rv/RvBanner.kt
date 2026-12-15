package dev.doona.android.designsystem.rv

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toSize
import dev.doona.android.R
import kotlinx.coroutines.flow.first

/**
 * What a banner says, by kind; the kind alone picks the glyph, so every banner of a kind looks the same. [Error]: an
 * action failed or a part stopped (a failed switch, save, export, import or update; the core stopped; every node failed).
 * [Warning]: something outside doona stops traffic (no network, another app's VPN). [Info]: nothing is broken now, the
 * banner offers something (the log of an earlier crash). The glyphs are the log levels'.
 */
internal enum class RvNoticeKind(@DrawableRes val glyph: Int) {
    Error(R.drawable.rv_sym_error),
    Warning(R.drawable.rv_nodes_ic_warning),
    Info(R.drawable.rv_sym_info),
}

/**
 * One banner: its [kind], the [title] over its [reason] (none when the title says all there is), and the one [action]
 * that [onAction] runs. [titleKeepWords] and
 * [reasonKeepWords] false for a title or reason that names something (a subscription, a file's path: [RvText]'s
 * `keepWords`). [reasonMaxLines] overrides the default reason limit of three lines. A not [actionEnabled] action is the
 * secondary pill's disabled form: a retry that waits for the read it started.
 */
@Immutable
internal class RvNotice(
    val kind: RvNoticeKind,
    val title: String,
    val reason: String?,
    val action: String,
    val onAction: () -> Unit,
    val titleKeepWords: Boolean = true,
    val reasonKeepWords: Boolean = true,
    val reasonMaxLines: Int? = null,
    val actionEnabled: Boolean = true,
)

/**
 * The one banner of the RV pages, as Revolut's notice card with a button (revolut-ux3 §3): 16 dp padding on every side;
 * a row's 40 dp disc with its kind's glyph in ink, its top on the title's line; the title over its reason (wrapping, in
 * secondary ink) 16 dp after the disc, or, with no reason, the title alone, centred on the disc as a row without a
 * subtitle (LAYOUT-RULES R8, D1); then, [RvSpace.noticeToAction] under the text, the one action as the full-width
 * secondary pill. No hue anywhere: Revolut's notice is neutral, and the owner ruled out a red glyph over a teal action
 * (2026-11-23). A screen reader announces it when it appears. A page places it with [RvBannerSlot] (or [RvGutter]'s
 * `banner`), never by itself.
 */
@Composable
internal fun RvBanner(notice: RvNotice, modifier: Modifier = Modifier) {
    RvCard(modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        // Another notice in its place fades its words through; the card stays.
        RvFadeThrough(RvNoticeWords(notice), "notice") { words ->
            Column(Modifier.fillMaxWidth().padding(RvSpace.rowPadding), verticalArrangement = Arrangement.spacedBy(RvSpace.noticeToAction)) {
                val alignment = if (words.reason == null) Alignment.CenterVertically else Alignment.Top
                Row(Modifier.fillMaxWidth().testTag(RvRowPart.NOTICE_ROW), verticalAlignment = alignment) {
                    RvIconDisc(words.kind.glyph, glyph = RvSize.noticeGlyph)
                    Spacer(Modifier.width(RvSpace.rowGap))
                    Column(Modifier.weight(1f)) {
                        RvText(words.title, Rv.type.rowTitle, maxLines = BANNER_TITLE_LINES, keepWords = words.titleKeepWords, lineBox = true)
                        words.reason?.let {
                            Spacer(Modifier.height(RvSpace.titleToSubtitle))
                            RvText(it, Rv.type.rowSub, color = Rv.colors.textSecondary, maxLines = words.reasonMaxLines ?: BANNER_REASON_LINES, keepWords = words.reasonKeepWords, lineBox = true)
                        }
                    }
                }
                RvSecondaryButton(words.action, notice.onAction, enabled = notice.actionEnabled)
            }
        }
    }
}

/** What a banner shows of its [RvNotice], to tell one notice from another by what is seen (never by its action's lambda). */
private data class RvNoticeWords(
    val kind: RvNoticeKind,
    val title: String,
    val reason: String?,
    val action: String,
    val titleKeepWords: Boolean,
    val reasonKeepWords: Boolean,
    val reasonMaxLines: Int?,
) {
    constructor(notice: RvNotice) : this(notice.kind, notice.title, notice.reason, notice.action, notice.titleKeepWords, notice.reasonKeepWords, notice.reasonMaxLines)
}

/**
 * The one banner a page shows when several want its place: the most serious by [RvNoticeKind]'s order (an error before
 * a warning before an info); between two of a kind, the one listed first. Null when every one is null.
 */
internal fun rvFirstNotice(vararg notices: RvNotice?): RvNotice? = notices.filterNotNull().minByOrNull { it.kind.ordinal }

/**
 * Where a page's banner sits, the same on every page: first in the page's body, right under its header (活動's hero
 * and actions, a large title, the tab's header, the picker's title and caption), so it takes the place of the first
 * card, on the gutter, [gapBelow] over what follows: [RvSpace.cardGap] before a card, [RvSpace.none] before a part that brings its
 * own gap above (a footnote's [RvSpace.noteApart], a section title's [RvSpace.sectionAbove]). Nothing without a
 * [banner]; one that comes or goes grows or shrinks in place, its gap with it, so what follows moves instead of jumping.
 * A new failure is scrolled into view ([RvShowNewFailure]).
 */
@Composable
internal fun RvBannerSlot(banner: RvNotice?, gapBelow: Dp = RvSpace.cardGap) {
    val requester = remember { BringIntoViewRequester() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val shown = Modifier.bringIntoViewRequester(requester).onSizeChanged { size = it }
    RvShowNewFailure(banner, requester) { size }
    // It comes and goes as a row does ([RvItems]), with the gap under it; one notice taking another's place keeps the row.
    RvItems(listOfNotNull(banner), { BANNER }) { RvBanner(it, Modifier.padding(start = RvSpace.gutter, end = RvSpace.gutter, bottom = gapBelow).then(shown)) }
}

/**
 * Scrolls the page to an [RvNoticeKind.Error] banner that appears, or takes another's place, while its slot is on the
 * page, [RvSpace.cardGap] clear under the head: the action that failed may be far below it. Once for each: not as the
 * page opens or returns with the banner up, nor while the same words stay.
 */
@Composable
private fun RvShowNewFailure(banner: RvNotice?, requester: BringIntoViewRequester, size: () -> IntSize) {
    val failure = banner?.takeIf { it.kind == RvNoticeKind.Error }?.let { it.title to it.reason }
    var seen by remember { mutableStateOf(failure) }
    val above = with(LocalDensity.current) { RvSpace.cardGap.toPx() }
    LaunchedEffect(failure) {
        val new = failure != null && failure != seen
        seen = failure
        if (!new) return@LaunchedEffect
        // The row is laid out a frame after the notice arrives.
        withFrameNanos {}
        val shown = snapshotFlow(size).first { it != IntSize.Zero }.toSize()
        requester.bringIntoView(Rect(0f, -above, shown.width, shown.height))
    }
}

/** [RvBannerSlot]'s one row. */
private val BANNER = Any()

/**
 * An empty state where a section is not set up yet (活動 with no subscription), as Revolut's product that is not opened
 * (revolut-ux3 §4): no glyph and no disc, the [title] over one [line], centred in the room the page leaves, then 歡迎's
 * big button at the page's foot, where a bottom action stands (owner 2026-12-11, option C): [RvPrimaryButton], or, with a
 * [second] way in (新增節點 under 新增訂閱, owner q-p5d-empty 2026-11-26), 歡迎's [RvButtonPair]; with no [add] the page's
 * own 新增 adds (訂閱's bottom 新增, owner 2026-11-26 21:58) and there is no button. The title keeps the row title's step:
 * Revolut's 44 sp is the hero's, not a notice's. It ends a page's scrolling column, whose spare height it takes; with
 * none to spare the words and the buttons follow the content and scroll with it. While [shown] it fades in as a
 * skeleton's content does, and out as a row does; the page gives it the room of what it replaces ([rvYields]). For data
 * that is empty inside a card, [RvEmptyCaption].
 */
@Composable
internal fun ColumnScope.RvEmptyState(
    shown: Boolean,
    title: String,
    line: String,
    add: String?,
    onAdd: () -> Unit,
    second: RvAddEntry? = null,
) {
    val motion = Rv.motion
    val transition = updateTransition(shown, "empty")
    if (!transition.currentState && !transition.targetState) return
    val alpha = transition.animateFloat({ motion.tween(if (targetState) RvMotion.HERO_FADE_MS else RvMotion.ITEM_OUT_MS, LinearEasing) }, "alpha") { if (it) 1f else 0f }
    val part = Modifier.fillMaxWidth().graphicsLayer { this.alpha = alpha.value }.rvNoTouch(!shown).padding(horizontal = RvSpace.gutter - LocalRvColumnInset.current)
    Spacer(Modifier.weight(1f))
    Column(part, horizontalAlignment = Alignment.CenterHorizontally) {
        RvText(title, Rv.type.rowTitle, align = TextAlign.Center, maxLines = BANNER_TITLE_LINES)
        Spacer(Modifier.height(RvSpace.noteGap))
        RvText(line, Rv.type.rowSub, color = Rv.colors.textSecondary, align = TextAlign.Center, maxLines = BANNER_REASON_LINES)
    }
    Spacer(Modifier.weight(1f))
    if (add == null) return
    Column(part.padding(top = RvSpace.chartGap)) {
        if (second == null) RvPrimaryButton(add, onAdd) else RvButtonPair(add, onAdd, second.label, second.onClick)
    }
}

/** What an [RvEmptyState] takes the place of while it is [shown]: still drawn as it fades out, but with no room of its own. */
internal fun Modifier.rvYields(shown: Boolean): Modifier = if (shown) height(RvSpace.none).wrapContentHeight(Alignment.Top, unbounded = true) else this

/** [RvEmptyState]'s second button: its [label], and what a tap opens. */
internal class RvAddEntry(val label: String, val onClick: () -> Unit)

/**
 * An empty state inside a card (連線 with the tunnel off, a search that matches nothing), as Revolut's tile with no data
 * (revolut-ux3 §4): the card holds its [title] and a 17 sp [caption] under it, both at the start on the card's 16 dp
 * padding, and no glyph, disc or action.
 */
@Composable
internal fun RvEmptyCaption(title: String, caption: String, modifier: Modifier = Modifier) {
    RvCard(modifier) {
        Column(Modifier.fillMaxWidth().padding(RvSpace.rowPadding), verticalArrangement = Arrangement.spacedBy(RvSpace.titleToSubtitle)) {
            RvText(title, Rv.type.rowTitle, maxLines = BANNER_TITLE_LINES)
            RvText(caption, Rv.type.rowSub, color = Rv.colors.textSecondary, maxLines = BANNER_REASON_LINES)
        }
    }
}

/** Defaults for a banner's or empty state's title and supporting text. */
private const val BANNER_TITLE_LINES = 2
private const val BANNER_REASON_LINES = 3
