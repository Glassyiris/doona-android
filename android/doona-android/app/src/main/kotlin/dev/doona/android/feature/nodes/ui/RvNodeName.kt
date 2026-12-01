package dev.doona.android.feature.nodes.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RV_NO_VALUE
import dev.doona.android.designsystem.rv.RvFigure
import dev.doona.android.designsystem.rv.RvFlag
import dev.doona.android.designsystem.rv.RvIconDisc
import dev.doona.android.designsystem.rv.RvNameMark
import dev.doona.android.designsystem.rv.RvPlace
import dev.doona.android.designsystem.rv.rvMarkLabel
import dev.doona.android.designsystem.rv.rvMarkName
import dev.doona.android.designsystem.rv.rvShownName
import dev.doona.android.feature.model.RvNode

/*
 * A node's name as its row draws it (q-emoji1, 2026-11-25 14:35): a recognised emoji leaves the name and becomes the row's
 * disc, our flag or our mark; an unrecognised one stays in the name. Search, copying, the node's page and the profile keep
 * the raw name.
 */

/** The title of [node]'s row: its name without the emoji the disc draws, or, when nothing else is left, what the mark names. */
@Composable
internal fun rvNodeTitle(node: RvNode): String = rvNodeTitle(node.name, node.place)

@Composable
internal fun rvNodeTitle(name: String, place: RvPlace?): String {
    val shown = remember(name) { rvShownName(name) }
    return shown.text.ifEmpty { rvMarkName(shown.mark, place?.let { stringResource(it.label) } ?: name) }
}

/**
 * Every row's [rvNodeTitle] outside composition, for the lists' 依名稱 (decision 2026-11-25 19:25: the name the row
 * draws), read with the screen's strings.
 */
@Composable
internal fun rememberRvNodeTitles(): (RvNode) -> String {
    val resources = LocalResources.current
    val configuration = LocalConfiguration.current
    return remember(resources, configuration) {
        { node ->
            val shown = rvShownName(node.name)
            shown.text.ifEmpty { rvMarkLabel(shown.mark)?.let { resources.getString(it) } ?: (shown.mark as? RvNameMark.Flag)?.code ?: resources.getString(node.place.label) }
        }
    }
}

/** The disc of [node]'s row: the flag or mark its name's first recognised emoji became, else the flag of its place. */
@Composable
internal fun RvNodeDisc(node: RvNode, size: Dp, modifier: Modifier = Modifier, current: Boolean = false) {
    when (val mark = remember(node.name) { rvShownName(node.name) }.mark) {
        null -> RvFlag(node.place.flag, size, modifier, current = current)

        is RvNameMark.Flag -> RvFlag(mark.code, size, modifier, current = current)

        // The glyph disc takes [modifier] as the flag does, so its row shares its disc with the node page as a flag row does.
        is RvNameMark.Icon -> RvIconDisc(mark.glyph, modifier, size = size, current = current)
    }
}

/**
 * A node row's second line: its [parts] (a mark, the protocol, the place) joined by [NODE_SEPARATOR], the empty ones left
 * out, so a node whose details the core has not sent (no protocol yet) reads 其他, not 「 / 其他」.
 */
internal fun rvNodeLine(vararg parts: String?): String = parts.filterNot { it.isNullOrEmpty() }.joinToString(NODE_SEPARATOR)

/** The slash between a node's mark, protocol and place (owner, 2026-11-29; it replaced 「·」). */
internal const val NODE_SEPARATOR = " / "

/**
 * A latency of [ms] as a figure: the number `latency_ms` writes, then the rest of it (the unit) small; a dash for none.
 * A locale that writes the unit first keeps its whole text as the number.
 */
@Composable
internal fun rvLatencyFigure(ms: Int?): RvFigure {
    val text = ms?.let { stringResource(R.string.latency_ms, it) } ?: return RvFigure(RV_NO_VALUE, "")
    val number = ms.toString()
    return if (text.startsWith(number)) RvFigure(number, text.removePrefix(number)) else RvFigure(text, "")
}
