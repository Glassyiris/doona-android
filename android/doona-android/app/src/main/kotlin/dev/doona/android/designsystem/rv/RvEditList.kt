package dev.doona.android.designsystem.rv

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import dev.doona.android.R
import kotlin.math.roundToInt

// The add and remove controls of an editable list (owner 2026-11-26: 「要加要減的按鈕我都要看到」; on the right, 13:53).

/**
 * A page's editable list: each row that can go ends with [RvRemoveButton], whose sheet runs [onRemove] with the row's id
 * once confirmed, and [onAdd] is the [RvAddRow] that ends the list. With [onMove] its rows reorder by drag
 * ([rvReorder]): a row dropped runs it with its id and the id of the last row it passed. A page given none is its
 * approved self.
 */
@Immutable
internal class RvListEdit(val onAdd: () -> Unit, val onRemove: (String) -> Unit, val onMove: ((id: String, past: String) -> Unit)? = null)

/**
 * The remove control at a row's end: the red minus on the card's disc. Its 48 dp target overhangs the row's end padding
 * by its slack, so the disc's edge sits on the card's grid.
 */
@Composable
internal fun RvRemoveButton(description: String, onClick: (() -> Unit)?) {
    Box(
        Modifier
            .rvTouchOverhang()
            .size(RvSize.touch)
            .testTag(RvEditPart.REMOVE)
            .then(if (onClick == null) Modifier.semantics { disabled() } else Modifier.rvPress(CircleShape, Role.Button, onClick))
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(RvSize.removeDisc).testTag(RvEditPart.REMOVE_DISC).clip(CircleShape).background(Rv.colors.discOnCard), contentAlignment = Alignment.Center) {
            RvGlyph(R.drawable.rv_sym_remove, RvSize.removeGlyph, if (onClick == null) Rv.colors.textSecondary else Rv.colors.error)
        }
    }
}

/**
 * A row's trailing slot in an editable list: [RvRemoveButton], or on a row the list keeps (a null [RvRowRemove.onRemove])
 * the control's place left empty, so the line ends stay in one column; outside an editable list (a null [remove]) the
 * row's own [trailing]. Entering or leaving edit mode, the control grows in from the row's end, or shrinks back into it,
 * fading with its width over [RvMotion.MOVE_MS], while [trailing] gives way or comes back beside it the same way, so
 * what stands before them moves aside instead of jumping; a row first drawn in either mode stands at rest, and at
 * animator scale 0 the change is at once.
 */
@Composable
internal fun rvRemoveTrailing(remove: RvRowRemove?, description: String, trailing: (@Composable () -> Unit)? = null): (@Composable () -> Unit)? {
    val motion = Rv.motion
    val editing = remove != null
    val grown = remember { Animatable(if (editing) 1f else 0f) }
    // The mode the row last came to rest in; until then the control and [trailing] are both in the row.
    var settled by remember { mutableStateOf(editing) }
    LaunchedEffect(editing) {
        grown.animateTo(if (editing) 1f else 0f, motion.tween(RvMotion.MOVE_MS))
        settled = editing
    }
    val last = rememberRvLast(remove)
    if (last == null || (!editing && !settled)) return trailing
    val control = rvRemoveControl(last, description)
    if (editing && settled) return control
    val share = { if (motion.instant) (if (editing) 1f else 0f) else grown.value }
    return {
        Row(verticalAlignment = Alignment.CenterVertically) {
            trailing?.let { Box(Modifier.rvShare({ 1f - share() }, end = false)) { it() } }
            Box(Modifier.rvShare(share, end = true).rvNoTouch(!editing)) { control() }
        }
    }
}

/** [RvRemoveButton] for [remove], or the control's place left empty on a row the list keeps. */
private fun rvRemoveControl(remove: RvRowRemove, description: String): @Composable () -> Unit {
    val onRemove = remove.onRemove ?: return { Spacer(Modifier.width(RvSize.touch - RvEditGap.slack)) }
    return { RvRemoveButton(description, onRemove) }
}

/**
 * [share] of the content's width, faded by it: the content stands at the box's [end] (sliding in from the row's end as
 * the box grows), or at its start, and is cut where the box is narrower.
 */
private fun Modifier.rvShare(share: () -> Float, end: Boolean): Modifier = graphicsLayer {
    alpha = share()
    clip = share() < 1f
}.layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    val width = (placeable.width * share()).roundToInt()
    layout(width, placeable.height) { placeable.placeRelative(if (end) width - placeable.width else 0, 0) }
}

/** A row's remove control in an editable list; a null [onRemove] marks a row the list keeps (the rules' last row). */
internal class RvRowRemove(val onRemove: (() -> Unit)?)

/**
 * Every 新增 X entry (owner 2026-11-26: one add component for list cards): a list row like its siblings,
 * the plus on the card's disc in the leading visual's place, the label, and the chevron; a tap opens the add form. A
 * [subtitle] says what adding takes, under the label.
 */
@Composable
internal fun RvAddRow(label: String, onClick: (() -> Unit)?, subtitle: String? = null) {
    val modifier = Modifier.testTag(RvEditPart.ADD)
    RvRow({ RvIconDisc(R.drawable.rv_sym_add) }, label, subtitle, modifier, onClick = onClick, enabled = onClick != null) {
        if (onClick != null) RvChevron()
    }
}

/**
 * [RvAddRow] in a card of settings rows: the settings row, with the plus on the card's disc when the rows above lead with
 * one ([disc]: the DNS lists) and none when they do not (a configuration's files), so the label stands on the rows' text
 * column (LAYOUT-RULES.md R7), and the chevron. Not [enabled], the row is faded and takes no press.
 */
@Composable
internal fun RvSettingsAddRow(label: String, onClick: () -> Unit, disc: Boolean, enabled: Boolean = true) {
    val press = Modifier.testTag(RvEditPart.ADD).let { if (enabled) it.rvRowPress(Role.Button, onClick) else it }
    RvSettingsRow(label, press, if (disc) R.drawable.rv_sym_add else null, enabled = enabled) { RvNavEnd(null) }
}

/**
 * The remove control's 48 dp target, overhanging the row's end padding by its slack, so the 24 dp disc's edge sits on
 * the row's padding: it reports its width less that slack, and the leading disc's height, centred, so the row's height
 * stays its own (LAYOUT-RULES.md R9).
 */
private fun Modifier.rvTouchOverhang(): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    val slack = RvEditGap.slack.roundToPx()
    val height = RvSize.rowDisc.roundToPx()
    layout(placeable.width - slack, height) { placeable.placeRelative(0, (height - placeable.height) / 2) }
}

/** The slack between [RvSize.touch] and [RvSize.removeDisc] on one side. */
internal object RvEditGap {
    val slack = (RvSize.touch - RvSize.removeDisc) / 2
}

internal object RvEditPart {
    const val REMOVE = "rv-remove"
    const val ADD = "rv-add"

    /** The 24 dp disc inside [REMOVE]'s 48 dp target, which the row rules gate measures (LAYOUT-RULES.md R5, R16). */
    const val REMOVE_DISC = "rv-remove-disc"
}
