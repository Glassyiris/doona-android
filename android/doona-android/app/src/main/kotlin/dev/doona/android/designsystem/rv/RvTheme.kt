package dev.doona.android.designsystem.rv

import android.content.Context
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import kotlin.math.max
import kotlin.math.min

/**
 * Colour roles of the sample. Every hue but the latency qualities is the dynamic scheme's: the surfaces are its neutral
 * roles, and the one tinted area of a screen, the activity header's dot map, is drawn in [dots] on the neutral page.
 * Light is Revolut's flat grey page with white cards (measured §1–2); dark is its black page with cards one step up.
 * Secondary ink and the marks of controls are computed against the surfaces they sit on, never assumed to pass.
 */
@Immutable
internal class RvColors(s: ColorScheme, val dark: Boolean) {
    val page = if (dark) s.surfaceContainerLowest else s.surfaceContainerLow
    val card = if (dark) s.surfaceContainerLow else s.surfaceContainerLowest

    /** The icon disc of a row: one step above the card. */
    val discOnCard = if (dark) s.surfaceContainerHighest else s.surfaceContainerHigh

    /** The round action's disc on the page's header, and the chart's tool discs on the page (measured §1: #ebebf0). */
    val discOnHeader = if (dark) s.surfaceContainerHighest else s.surfaceContainerHigh
    val text = s.onSurface

    /** The primary button's pill: the text colour in light, white in dark. */
    val primaryFill = if (dark) Color.White else text
    val positive = s.primary

    /** Selection: what is in use or ranked best (節點 detail's 使用中 and Score chips); the accent (owner q-item4 2026-11-26). */
    val selected = positive
    val onPositive = s.onPrimary

    /** The dot map and its marker while connected; neutral while not (S5-10). */
    val dots = s.primary
    val dotsIdle = s.outlineVariant

    /**
     * Glass over the content. The floating capsule's solid fill is white in light and white 11 % over the page in dark,
     * one step above the black page as Revolut's dark controls are (#232325 on #000000), with a rim of white 8 % (S5-20,
     * item 8). It shows that fill collapsed and where the platform cannot blur; over the blur it shows the fill at
     * [navGlass]'s alpha. The top bar's controls are a step darker in light, so they read on the light page; in dark they
     * are white 11 % over the blur with the same rim (L-02).
     */
    private val navSolid = if (dark) Color.White.copy(alpha = RvAlpha.NAV_DARK).compositeOver(page) else Color.White
    val navRim: Color? = if (dark) Color.White.copy(alpha = RvAlpha.NAV_RIM) else null
    val controlGlass = if (dark) {
        RvGlassTint(Color.White.copy(alpha = RvAlpha.NAV_DARK), navSolid.copy(alpha = RvAlpha.GLASS_SOLID))
    } else {
        RvGlassTint(s.surfaceContainerHigh.copy(alpha = RvAlpha.CONTROL_GLASS), s.surfaceContainerHigh)
    }
    val controlRim: Color? = navRim

    /** The strip behind any bar once content scrolls under it: the page at 85 % over the blur. */
    val barGlass = RvGlassTint(page.copy(alpha = RvAlpha.BAR_GLASS), page.copy(alpha = RvAlpha.GLASS_SOLID))

    /** The selected item's pill in the capsule: flat and opaque, the capsule's solid fill with the text colour at 8 %. */
    val navPill = s.onSurface.copy(alpha = RvAlpha.NAV_PILL).compositeOver(navSolid)

    /** A pushed page's back disc (measured §4): white with a faint ring in light, a raised container in dark. */
    val backDisc = if (dark) s.surfaceContainerHigh else s.surfaceContainerLowest
    val backRing: Color? = if (dark) null else s.onSurface.copy(alpha = RvAlpha.BACK_RING)

    /** Soft shadows under the capsule, the top bar's controls, raised controls and value pills: in light only. */
    val glassShadow = !dark
    val raisedShadow = !dark

    /** The segmented control's track over whatever it sits on, and the raised segment or range chip on it (measured §8). */
    val segmentTrack = if (dark) Color.White.copy(alpha = RvAlpha.SEGMENT_DARK) else s.onSurface.copy(alpha = RvAlpha.SEGMENT_LIGHT)
    val raised = if (dark) s.surfaceContainerHighest else s.surfaceContainerLowest
    val raisedRim: Color? = if (dark) Color.White.copy(alpha = RvAlpha.RAISED_RIM) else null

    /** The one value pill, on charts, the median and 統計's chips: opaque, on a soft shadow in light (S5-26, T04). */
    val pill = if (dark) s.surfaceContainerHighest else s.surfaceContainerHigh

    /**
     * Every secondary text: subtitles, stat labels, captions, unselected chips and segments, nav labels, legends, pill
     * text. The lightest step from outline toward onSurfaceVariant with 4.6:1 on every surface it sits on (X-09).
     */
    val textSecondary = firstPassing(s.outline, s.onSurfaceVariant, RvContrast.TEXT, listOf(page, card, navSolid, pill, segmentTrack.compositeOver(page)))

    /** The marks of controls that are not text: chevrons, a switch's off track, a radio's ring; 3:1 on page and card. */
    val control = firstPassing(s.outlineVariant, s.outline, RvContrast.MARK, listOf(page, card))

    /**
     * The capsule over the blur: its solid fill at the lightest alpha from [RvAlpha.NAV_GLASS_MIN] up at which its labels
     * keep 4.5:1 even where the page's text colour lies under it at full strength, so no row shows through under the
     * labels while the capsule moves over the content (item 22). Collapsed it shows the solid fill.
     */
    val navGlass = RvGlassTint(navOver(navSolid, s.onSurface), navSolid.copy(alpha = RvAlpha.GLASS_SOLID))

    /** Latency qualities: the only fixed hues, darkened (light) or lightened (dark) until they read on the card and their chip. */
    val good = readableHue(if (dark) RvHue.goodDark else RvHue.goodLight)
    val fair = readableHue(if (dark) RvHue.fairDark else RvHue.fairLight)
    val slow = readableHue(if (dark) RvHue.slowDark else RvHue.slowLight)

    /** Completion: a step that finished (新增訂閱's done disc); the good latency's green, apart from [selected] (q-item4). */
    val done = good

    /** A progress bar's empty part. */
    val track = discOnCard

    /**
     * An error's glyph, message and field ring: the slow latency's red, the scheme's one red (Revolut's negative,
     * measured §1), already readable on page, card and its chip. A destructive row keeps its title in ink and only its
     * glyph in this hue (measured §13.2).
     */
    val error = slow

    /** The scrim under a modal sheet (measured §2), darker than a dialog's. */
    val sheetScrim = Color.Black.copy(alpha = RvAlpha.SHEET_SCRIM)

    /**
     * The switch (Addendum A, item 1): off, Revolut's light thumb (#fafafa in both themes) over the [control] track; on,
     * the accent thumb over a tint of it between the card and the accent. Each thumb keeps 3:1 against its track, and each
     * track, or its outline, 3:1 against the card. The on track is the first tint that passes both; where none does (a dark
     * accent on a white card), the deepest tint that keeps the thumb at 3:1, outlined in the accent.
     */
    val switchOnThumb = s.primary
    val switchOnTrack = switchTrack(s.primary)
    val switchOnRim: Color? = s.primary.takeIf { rvContrast(switchOnTrack, card) < RvContrast.MARK }
    val switchOffThumb = RvHue.switchOffThumb

    /** Categories that are not a direction (統計's quota ring, per subscription): ink and the control grey, never [down] or [up]. */
    val categories = listOf(s.onSurface, control)

    /** A flag's 1 dp ring (X-18), and the disc a country without artwork gets instead. */
    val flagRing = if (dark) Color.White.copy(alpha = RvAlpha.FLAG_RING_DARK) else Color.Black.copy(alpha = RvAlpha.FLAG_RING_LIGHT)
    val flagFallback = s.surfaceContainerHigh

    /** Traffic has no good or bad direction, so download and upload take two plain roles of the scheme. */
    val down = series(s.primary)
    val up = series(s.tertiary)

    /** A sparkline's dotted opening line: light grey on either page. A detail chart's reference line: secondary ink (measured §10.1). */
    val reference = if (dark) s.outline else s.outlineVariant
    val detailReference = textSecondary

    /** The detail chart's hairline grid, a tile's neutral fill and its ghost bars: the text colour, very faint. */
    val grid = s.onSurface.copy(alpha = if (dark) RvAlpha.GRID_DARK else RvAlpha.GRID_LIGHT)
    val tileFill = s.onSurface.copy(alpha = RvAlpha.TILE_FILL)
    val ghost = s.onSurface.copy(alpha = RvAlpha.GHOST)

    val roundButton = discOnHeader
    val stateLayer = s.onSurface

    /** What a round disc lightens toward while pressed (measured: Revolut's discs lighten): see [RvAlpha.DISC_LIT_LIGHT]. */
    val discLit = if (dark) s.onSurface.copy(alpha = RvAlpha.DISC_LIT_DARK) else s.surfaceContainerLowest.copy(alpha = RvAlpha.DISC_LIT_LIGHT)

    fun quality(tone: Tone): Color = when (tone) {
        Tone.Ok -> good
        Tone.Warn -> fair
        Tone.Err -> slow
        Tone.Neutral -> textSecondary
    }

    /** A direction's roles: its line, its tile's disc (the line at one alpha over the card), the detail fill and the band. */
    private fun series(line: Color) = RvSeries(
        line = line,
        disc = line.copy(alpha = RvAlpha.SERIES_DISC).compositeOver(card),
        area = line.copy(alpha = if (dark) RvAlpha.AREA_DARK else RvAlpha.AREA_LIGHT),
        band = line.copy(alpha = if (dark) RvAlpha.BAND_DARK else RvAlpha.BAND_LIGHT),
    )

    /** The on track for [thumb]: see [switchOnTrack]. */
    private fun switchTrack(thumb: Color): Color {
        val tints = (0..RvContrast.STEPS).map { lerp(card, thumb, it.toFloat() / RvContrast.STEPS) }
        val keepsThumb = tints.filter { rvContrast(thumb, it) >= RvContrast.MARK }
        return keepsThumb.firstOrNull { rvContrast(it, card) >= RvContrast.MARK } ?: keepsThumb.lastOrNull() ?: card
    }

    /**
     * [hue], or the first step from it toward black (light) or white (dark) that reads at 4.5:1 on page, card and its
     * chip on either (node detail's status chip sits on the page, N02).
     */
    internal fun readableHue(hue: Color): Color {
        val toward = if (dark) Color.White else Color.Black
        return (0..RvContrast.STEPS).map { lerp(hue, toward, it.toFloat() / RvContrast.STEPS) }.first { c ->
            val chip = c.copy(alpha = RvAlpha.STATUS_CHIP)
            listOf(page, card, chip.compositeOver(card), chip.compositeOver(page)).all { rvContrast(c, it) >= RvContrast.TEXT_MIN }
        }
    }
}

/** One traffic direction's colours: its chart line, its tile's disc, the detail chart's fill and 今日用量's band. */
@Immutable
internal class RvSeries(val line: Color, val disc: Color, val area: Color, val band: Color)

/** WCAG contrast targets: text with a margin, text at the minimum, and marks that are not text; [STEPS] of a ramp. */
internal object RvContrast {
    const val TEXT = 4.6f
    const val TEXT_MIN = 4.5f
    const val MARK = 3f
    const val STEPS = 20
}

/** [solid] at the first alpha from [RvAlpha.NAV_GLASS_MIN] to [RvAlpha.GLASS_SOLID] whose labels read at 4.5:1 over [under]. */
private fun RvColors.navOver(solid: Color, under: Color): Color =
    (0..RvContrast.STEPS).map { solid.copy(alpha = RvAlpha.NAV_GLASS_MIN + (RvAlpha.GLASS_SOLID - RvAlpha.NAV_GLASS_MIN) * it / RvContrast.STEPS) }
        .firstOrNull { rvContrast(textSecondary, it.compositeOver(under)) >= RvContrast.TEXT_MIN } ?: solid.copy(alpha = RvAlpha.GLASS_SOLID)

/** The WCAG contrast ratio of two opaque colours. */
internal fun rvContrast(a: Color, b: Color): Float {
    val la = a.luminance()
    val lb = b.luminance()
    return (max(la, lb) + LUMINANCE_FLARE) / (min(la, lb) + LUMINANCE_FLARE)
}

/** The first of [from] to [to] in [RvContrast.STEPS] steps that reaches [ratio] on every one of [on]; [to] when none does. */
private fun firstPassing(from: Color, to: Color, ratio: Float, on: List<Color>): Color =
    (0..RvContrast.STEPS).map { lerp(from, to, it.toFloat() / RvContrast.STEPS) }.firstOrNull { c -> on.all { rvContrast(c, it) >= ratio } } ?: to

private const val LUMINANCE_FLARE = 0.05f

@Immutable
internal class RvType {
    val hero = RvTypeScale.hero.style(tabular = true)
    val heroSmall = RvTypeScale.heroSmall.style(tabular = true)
    val caption = RvTypeScale.caption.style()
    val sub = RvTypeScale.sub.style(tabular = true)
    val rowTitle = RvTypeScale.rowTitle.style()

    /** A figure in a row's title size: a trailing value or a legend's rate. */
    val rowValue = RvTypeScale.rowTitle.style(tabular = true)
    val rowSub = RvTypeScale.rowSub.style()
    val action = RvTypeScale.action.style()
    val segment = RvTypeScale.segment.style()
    val tileCaption = RvTypeScale.tileCaption.style()
    val tileValue = RvTypeScale.tileValue.style(tabular = true)
    val tileUnit = RvTypeScale.tileUnit.style()
    val cardValue = RvTypeScale.cardValue.style(tabular = true)
    val cardUnit = RvTypeScale.cardUnit.style()
    val pill = RvTypeScale.pill.style(tabular = true)
    val section = RvTypeScale.section.style()
    val statLabel = RvTypeScale.statLabel.style()
    val stat = RvTypeScale.stat.style(tabular = true)
    val field = RvTypeScale.field.style()
    val button = RvTypeScale.button.style()
    val largeTitle = RvTypeScale.largeTitle.style()
    val barTitle = RvTypeScale.barTitle.style()
    val navLabel = RvTypeScale.navLabel.style()
    val flagCode = RvTypeScale.flagCode.style()
    val search = RvTypeScale.search.style()
    val cardTitle = RvTypeScale.cardTitle.style()
    val seeAll = RvTypeScale.seeAll.style()

    // Tabular figures only where figures line up or change in place: Inter's tnum also widens the hyphen of a name.
    private fun RvTypeStep.style(tabular: Boolean = false): TextStyle {
        val fontSize = size.sp // literal: the type scale's own size, from RvTypeScale
        val lineHeight = line.sp // literal: and its line height
        return TextStyle(
            fontFamily = if (display) RvInterDisplay else RvInter,
            fontWeight = weight,
            fontSize = fontSize,
            lineHeight = lineHeight,
            fontFeatureSettings = if (tabular) RvTypeScale.TABULAR else null,
        )
    }
}

@Immutable
internal class RvTokens(val colors: RvColors, val type: RvType, val motion: RvMotionScale)

private val LocalRv = staticCompositionLocalOf<RvTokens> { error("RvTheme is not set") }

internal object Rv {
    val colors: RvColors
        @Composable @ReadOnlyComposable
        get() = LocalRv.current.colors
    val type: RvType
        @Composable @ReadOnlyComposable
        get() = LocalRv.current.type
    val motion: RvMotionScale
        @Composable @ReadOnlyComposable
        get() = LocalRv.current.motion

    /** Every card's corner: [RvSize.cardRadius] unless a preview sets [LocalRvCardRadius]. */
    val cardRadius: Dp
        @Composable @ReadOnlyComposable
        get() = LocalRvCardRadius.current

    /** A highlight inside a card: the card's corner less [RvSpace.tight], as Revolut's row press follows its card. */
    val highlightRadius: Dp
        @Composable @ReadOnlyComposable
        get() = LocalRvCardRadius.current - RvSpace.tight
}

/** Preview only: the card corner a sample is drawn at. No page sets it, so the token [RvSize.cardRadius] rules. */
internal val LocalRvCardRadius = staticCompositionLocalOf { RvSize.cardRadius }

/** The sample's tokens for [content]. Overscroll stays Compose's default, the platform's stretch (brief rv-gestures G9). */
@Composable
internal fun RvTheme(scheme: ColorScheme, dark: Boolean, content: @Composable () -> Unit) {
    val motion = rememberRvMotion()
    val tokens = remember(scheme, dark, motion) { RvTokens(RvColors(scheme, dark), RvType(), motion) }
    CompositionLocalProvider(LocalRv provides tokens, content = content)
}

/**
 * The wallpaper's scheme, kept per context and [dark]: a new scheme rebuilds [RvTheme]'s tokens and recomposes everything
 * under it.
 */
@Composable
internal fun rvSystemScheme(dark: Boolean): ColorScheme {
    val context = LocalContext.current
    return remember(context, dark) { rvSystemScheme(context, dark) }
}

/** [rvSystemScheme] for [context], outside composition, where a caller keeps the scheme it builds. */
internal fun rvSystemScheme(context: Context, dark: Boolean): ColorScheme =
    if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)

/**
 * Insets of the status bar and the gesture bar. The app reads the window's; a screenshot frame that draws its own
 * bars provides fixed ones.
 */
val LocalFrameInsets = compositionLocalOf<WindowInsets?> { null }

/**
 * Material's theme as plumbing under RV content where a Material part draws (a screenshot frame's clock): [scheme] for
 * Material's roles, and [ColorScheme.onSurface], RV's text colour, as the content colour. RV parts read [Rv], not this;
 * the app's own RV screens run without it.
 */
@Composable
internal fun RvMaterialPlumbing(scheme: ColorScheme, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(LocalContentColor provides scheme.onSurface, content = content)
    }
}

/**
 * [text] with every run of CJK set in Noto Sans TC; the rest keeps the style's Inter. A space stays in the run it falls
 * in, and so does a word joiner between two CJK letters ([rvKeepWords]): set in Inter, it would make the line a mixed
 * one, its line box Noto's ascent over Inter's descent, 1 px taller than the Han alone.
 */
internal fun scripted(text: String): AnnotatedString = buildAnnotatedString {
    var start = 0
    while (start < text.length) {
        val cjk = text[start].rvCjk()
        var end = start + 1
        while (end < text.length && (text[end].rvCjk() == cjk || text[end] == ' ' || (cjk && text.joinsHan(end)))) end++
        if (cjk) withStyle(SpanStyle(fontFamily = RvNoto)) { append(text, start, end) } else append(text, start, end)
        start = end
    }
}

internal fun Char.rvCjk() = code >= CJK_START

/** Whether the char at [at] is a word joiner between two CJK letters. */
private fun String.joinsHan(at: Int) = this[at] == '\u2060' && getOrNull(at + 1)?.rvCjk() == true

/** CJK Radicals Supplement: everything from here up is set in Noto. */
private const val CJK_START = 0x2E80

/**
 * The value pill's step for a name in a chart's chip: [RvType.pill] without tabular figures, which would widen the hyphen
 * of `hk-01`. A variant of a role, not a role, so the production theme has no twin of it.
 */
internal val RvType.pillName: TextStyle get() = pill.copy(fontFeatureSettings = null)
