package dev.doona.android.feature.config

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.TextFieldValue
import dev.doona.android.R
import dev.doona.android.designsystem.rv.LocalFrameInsets
import dev.doona.android.designsystem.rv.RV_NO_VALUE
import dev.doona.android.designsystem.rv.RvActionHint
import dev.doona.android.designsystem.rv.RvDiffAt
import dev.doona.android.designsystem.rv.RvEmptyCaption
import dev.doona.android.designsystem.rv.RvFilterChip
import dev.doona.android.designsystem.rv.RvFootnote
import dev.doona.android.designsystem.rv.RvGlassButton
import dev.doona.android.designsystem.rv.RvGutter
import dev.doona.android.designsystem.rv.RvLargeTitle
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvNoticeKind
import dev.doona.android.designsystem.rv.RvPageHeader
import dev.doona.android.designsystem.rv.RvPrimaryButton
import dev.doona.android.designsystem.rv.RvScrollPage
import dev.doona.android.designsystem.rv.RvSkeletonFade
import dev.doona.android.designsystem.rv.RvSourceDiff
import dev.doona.android.designsystem.rv.RvSourceField
import dev.doona.android.designsystem.rv.RvSourceMark
import dev.doona.android.designsystem.rv.rvKeepRuns
import dev.doona.android.designsystem.rv.rvKeepTail
import dev.doona.android.designsystem.rv.rvSourceSelection
import dev.doona.android.designsystem.rv.standsOn

/**
 * 原始碼: the large title, the file as a filter chip that picks the entry or an include, then the file in
 * [RvSourceField] over the revision the draft is based on. The caller owns the text ([value]); [draft] is the text honk last
 * validated, and its diagnostic is marked on its span only while [value] is still that text: an edit moves the spans,
 * so after one the mark goes and 檢視變更 validates the text again as it is. 搜尋 sits in the bar; 檢視變更 floats at
 * the foot and validates, then shows the diff; it waits while the diagnostic stands, with the diagnostic
 * and its line over it once the text was [edited], unless the field shows them at the cursor. Before the first read ([draft]
 * null) the page is its title over the read's [failure]; the file fades in under the same title, with 搜尋 and
 * 檢視變更, once read. Opened at a line ([atLine]) the file shows at once instead: the fade grows the page from no
 * height, so the field's scroll to that line would end at the top before the page could reach it.
 */
@Composable
internal fun RvConfigSourcePage(
    draft: RvSourceDraft?,
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    onBack: () -> Unit,
    onPickFile: () -> Unit = {},
    onSearch: () -> Unit = {},
    onReview: () -> Unit = {},
    failure: RvNotice? = null,
    searchRequest: Int = 0,
    atLine: Boolean = false,
    reviewing: Boolean = false,
    edited: Boolean = false,
) {
    val insets = LocalFrameInsets.current ?: WindowInsets.systemBars
    val title = stringResource(R.string.rv_config_source)
    val diagnostic = draft?.diagnostic?.takeIf { value.text == draft.text }
    val mark = diagnostic?.let {
        RvSourceMark(
            it.start,
            it.end,
            it.name?.let { name -> stringResource(R.string.rv_config_unknown_group, name) }
                ?: it.message?.takeIf { msg -> msg.isNotBlank() }
                ?: stringResource(R.string.rv_config_invalid_here),
        )
    }
    val hint = mark?.takeIf { edited }?.let {
        val span = rvSourceSelection(value.text, it)
        // With the cursor on the span the field says it already.
        if (value.standsOn(span)) null else stringResource(R.string.rv_source_line, value.text.take(span.start).count { c -> c == '\n' } + 1, it.message)
    }
    RvScrollPage(
        title,
        insets,
        onBack = onBack,
        actions = draft?.let { { glass -> RvGlassButton(glass, R.drawable.rv_sym_search, stringResource(R.string.rv_config_search), onSearch) } },
        bottomAction = draft?.let {
            {
                RvActionHint(hint)
                RvPrimaryButton(stringResource(R.string.rv_template_review), onReview, enabled = diagnostic == null, busy = reviewing)
            }
        },
    ) { titleBlock ->
        RvPageHeader(
            title,
            titleBlock,
            insets,
            control = draft?.let { { RvFilterChip(it.path, onPickFile) } },
        )
        RvGutter(banner = failure) {
            RvSkeletonFade(!atLine && draft == null && failure == null, {}) {
                if (draft != null) RvSourceField(value, onValueChange, draft.path, marks = listOfNotNull(mark), revealRequest = searchRequest)
            }
        }
        if (draft != null) RvFootnote(stringResource(R.string.rv_config_based_on, draft.baseRev ?: RV_NO_VALUE))
    }
}

/**
 * 檢視變更 before 套用: one [RvSourceDiff] card per changed file under the large title, a tap opening the file at that
 * line, the last card closed by the base revision, then the footnote that only new connections follow it. When another apply made a newer head, the draft is stale: a
 * banner says which revisions, offers 重新載入, and 套用 waits; another failed 套用 shows [failure] there. A draft
 * that changes nothing shows 無變更 in place of the cards, and 套用 waits.
 */
@Composable
internal fun RvConfigDiffPage(
    diff: RvConfigDiff,
    onBack: () -> Unit,
    onApply: () -> Unit = {},
    onReload: () -> Unit = {},
    onOpen: (String, RvDiffAt) -> Unit = { _, _ -> },
    failure: RvNotice? = null,
    applying: Boolean = false,
) {
    val insets = LocalFrameInsets.current ?: WindowInsets.systemBars
    val title = stringResource(R.string.rv_template_review)
    RvScrollPage(
        title,
        insets,
        onBack = onBack,
        bottomAction = { RvPrimaryButton(stringResource(R.string.rv_policy_apply), onApply, enabled = !diff.stale && !diff.files.isNullOrEmpty(), busy = applying) },
    ) { titleBlock ->
        RvLargeTitle(title, titleBlock, insets)
        val stale = if (diff.stale) {
            RvNotice(
                RvNoticeKind.Error,
                stringResource(R.string.rv_config_stale_title),
                rvKeepTail(rvKeepRuns(stringResource(R.string.rv_config_stale_reason, diff.baseRev ?: RV_NO_VALUE, diff.headRev ?: RV_NO_VALUE))),
                stringResource(R.string.rv_config_reload),
                onReload,
            )
        } else {
            null
        }
        val basedOn = stringResource(R.string.rv_config_based_on, diff.baseRev ?: RV_NO_VALUE)
        RvGutter(banner = stale ?: failure) {
            if (diff.files?.isEmpty() == true) RvEmptyCaption(stringResource(R.string.rv_config_no_changes), basedOn)
            diff.files?.forEachIndexed { i, file -> RvSourceDiff(file, onOpen = { onOpen(file.source, it) }, note = basedOn.takeIf { i == diff.files.lastIndex }) }
            if (diff.files == null) RvEmptyCaption(stringResource(R.string.rv_config_diff_limit_title), stringResource(R.string.rv_config_diff_limit))
        }
        // With no diff card there is nothing to apply, and no card that names the base revision but 無變更's.
        if (diff.files?.isEmpty() != true) RvFootnote(if (diff.files == null) basedOn else stringResource(R.string.rv_template_new_flows))
    }
}
