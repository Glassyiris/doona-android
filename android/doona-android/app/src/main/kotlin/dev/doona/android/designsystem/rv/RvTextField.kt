package dev.doona.android.designsystem.rv

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation

/** The fields of one form, [RvSpace.fieldGap] apart, each with its label over it and its message under it. */
@Composable
internal fun RvFieldStack(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(RvSpace.fieldGap), content = content)
}

/**
 * A text field of one line, or of up to [lines] that wrap its value (a share link), then scroll inside the field. The
 * [label] sits over the field in secondary ink; it is null when the title right above
 * already names the field, and [name] then names it for a screen reader. The field is the search pill's shape
 * (measured §4) on the segmented control's track, which reads on the page, on a card and in a sheet, holding [value] in
 * 19 sp (the stat value, measured §11) or [placeholder] in secondary ink; under it [supporting] text, or [error] in the
 * error hue, which also marks it for a screen reader; no approved page outlines an error, so the message alone shows
 * it. Focused, the field is ringed in the accent and
 * the cursor is the accent. Label, field and message are one target, as Material's field is; [trailing] (a clear or
 * paste button) sits inside the field's end. Disabled, the whole field is at [RvAlpha.DISABLED] and takes no input.
 * Label, field and message are measured as one part of the page ([RvPart.FIELD]). A field of more than one line keeps the
 * pill's ends as rounded corners and its text [RvControlSize.fieldInset] from its top and bottom, so one line of it is as
 * tall as the single-line field.
 */
@Composable
internal fun RvTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String?,
    modifier: Modifier = Modifier,
    name: String? = null,
    placeholder: String? = null,
    supporting: String? = null,
    error: String? = null,
    enabled: Boolean = true,
    keyboard: KeyboardOptions = KeyboardOptions.Default,
    actions: KeyboardActions = KeyboardActions.Default,
    trailing: (@Composable () -> Unit)? = null,
    lines: Int = 1,
) {
    val colors = Rv.colors
    val size = RvControlSize
    val shape = if (lines == 1) CircleShape else RoundedCornerShape(size.field / 2)
    val inset = if (lines == 1) RvSpace.none else size.fieldInset
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val ring = if (focused && enabled) colors.positive else null
    BasicTextField(
        value,
        onValueChange,
        modifier
            .fillMaxWidth()
            .testTag(RvPart.FIELD)
            .graphicsLayer { alpha = if (enabled) 1f else RvAlpha.DISABLED }
            .semantics {
                if (label == null && name != null) contentDescription = name
                if (error != null) error(error)
            },
        enabled = enabled,
        textStyle = Rv.type.field.copy(color = colors.text),
        keyboardOptions = keyboard,
        keyboardActions = actions,
        singleLine = lines == 1,
        maxLines = lines,
        visualTransformation = RvScripted,
        interactionSource = source,
        cursorBrush = SolidColor(colors.positive),
        decorationBox = { field ->
            Column {
                if (label != null) {
                    RvText(label, Rv.type.rowSub, Modifier.padding(horizontal = RvSpace.rowPadding), color = colors.textSecondary)
                    Spacer(Modifier.height(RvSpace.discToLabel))
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = size.field)
                        .clip(shape)
                        .background(colors.segmentTrack)
                        .then(ring?.let { Modifier.border(size.fieldRing, it, shape) } ?: Modifier)
                        .padding(start = RvSpace.rowPadding, end = if (trailing != null) size.fieldTrailing else RvSpace.rowPadding, top = inset, bottom = inset),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (value.isEmpty() && placeholder != null) RvText(placeholder, Rv.type.field, color = colors.textSecondary)
                        field()
                    }
                    trailing?.invoke()
                }
                // A message comes and goes as a row does, its gap with it; another in its place fades through.
                RvItems(listOfNotNull((error ?: supporting)?.let { it to (error != null) }), { FIELD_MESSAGE }) { message ->
                    RvFadeThrough(message, "field message", alignment = Alignment.TopStart) { (text, isError) -> RvFieldMessage(text, error = isError) }
                }
            }
        },
    )
}

/**
 * The message under a field or a form's card: [text] in the row's 17 sp, on the card's content inset, [RvSpace.subGap]
 * under what it describes, in the error hue when it is an [error] (else in secondary ink), wrapping to as many lines as
 * it needs: a message is never cut, since an ellipsis drops the why or the example (DNS 自訂's at fs200, 2026-11-26).
 * [RvTextField] sets its supporting and error text with it; a form whose choice cannot be saved says why with it under
 * that choice's card (依 App's 至少要勾選一個 App). [keepWords] false for a message that quotes a name ([RvText]'s).
 */
@Composable
internal fun RvFieldMessage(text: String, modifier: Modifier = Modifier, error: Boolean = true, keepWords: Boolean = true) {
    val pad = Modifier.padding(start = RvSpace.rowPadding, end = RvSpace.rowPadding, top = RvSpace.subGap)
    RvText(text, Rv.type.rowSub, modifier.then(pad), color = if (error) Rv.colors.error else Rv.colors.textSecondary, maxLines = Int.MAX_VALUE, keepWords = keepWords)
}

/** [RvTextField]'s one message row. */
private val FIELD_MESSAGE = Any()

/** What the user types, with every run of CJK set in Noto as [RvText] sets it; the text itself is unchanged. */
private val RvScripted = VisualTransformation { TransformedText(scripted(it.text), OffsetMapping.Identity) }

/** A link field's placeholder: the scheme a subscription link starts with. */
internal const val RV_LINK_PLACEHOLDER = "https://"

/** A node link field's placeholder: the scheme most share links start with. */
internal const val RV_NODE_LINK_PLACEHOLDER = "vless://…"
