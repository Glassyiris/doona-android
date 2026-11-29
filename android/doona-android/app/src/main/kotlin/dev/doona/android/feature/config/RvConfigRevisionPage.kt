package dev.doona.android.feature.config

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.systemBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import dev.doona.android.R
import dev.doona.android.designsystem.rv.LocalFrameInsets
import dev.doona.android.designsystem.rv.RV_NO_VALUE
import dev.doona.android.designsystem.rv.RvBannerSlot
import dev.doona.android.designsystem.rv.RvCaption
import dev.doona.android.designsystem.rv.RvCard
import dev.doona.android.designsystem.rv.RvChevron
import dev.doona.android.designsystem.rv.RvConfirmSheet
import dev.doona.android.designsystem.rv.RvDiffAt
import dev.doona.android.designsystem.rv.RvDiffFile
import dev.doona.android.designsystem.rv.RvFootnote
import dev.doona.android.designsystem.rv.RvGutter
import dev.doona.android.designsystem.rv.RvIconDisc
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvPageHeader
import dev.doona.android.designsystem.rv.RvPrimaryButton
import dev.doona.android.designsystem.rv.RvRow
import dev.doona.android.designsystem.rv.RvScrollPage
import dev.doona.android.designsystem.rv.RvSkeletonFade
import dev.doona.android.designsystem.rv.RvSourceDiff
import dev.doona.android.designsystem.rv.RvTextField
import dev.doona.android.designsystem.rv.RvWhole
import dev.doona.android.honk.revisionNameAccepted

/**
 * One revision, opened from its 版本紀錄 row: its number as the
 * large title over when it was applied and how, a caption line each, then its 名稱 row (the name, or 未命名), which opens the rename sheet
 * as 訂閱's name row does, so naming needs no long press. Under 檔案, what restoring it changes against the head, one
 * [RvSourceDiff] per file, a tap opening the file at that line; 還原 applies it as a new revision. The head, or a
 * revision whose files match the head's, has nothing to restore: no files, no 還原. Before the first read ([revision]
 * null) the page is 版本紀錄's title over the read's failure in [banner]; the revision fades in once read.
 */
@Composable
internal fun RvConfigRevisionPage(
    revision: RvRevision?,
    files: List<RvDiffFile>?,
    nowEpochMs: Long,
    onBack: () -> Unit,
    onRestore: (() -> Unit)? = null,
    onOpen: (String, RvDiffAt) -> Unit = { _, _ -> },
    rename: RvRevisionRename? = null,
    onRename: ((RvRevisionRename?) -> Unit)? = null,
    onSaveName: ((Long, String?) -> Unit)? = null,
    banner: RvNotice? = null,
) {
    val insets = LocalFrameInsets.current ?: WindowInsets.systemBars
    val title = revision?.let { stringResource(R.string.rv_config_revision, it.rev) } ?: stringResource(R.string.rv_config_history)
    val restore: (@Composable () -> Unit)? = if (onRestore == null || revision == null) null else ({ RvPrimaryButton(stringResource(R.string.rv_config_restore), onRestore) })
    RvScrollPage(title, insets, onBack = onBack, bottomAction = restore, actionScrim = true) { titleBlock ->
        // Two caption lines, as a group's page has: one line cut 還原自第 6 版 short at a large font size.
        // honk-gap:rev-restored-from
        val origin = revision?.let { stringResource(it.origin.label, it.restored?.toString() ?: RV_NO_VALUE) }.orEmpty()
        val caption: (@Composable ColumnScope.() -> Unit)? = if (revision == null) {
            null
        } else {
            {
                RvCaption(rvConfigWhen(revision.appliedAtEpochMs, nowEpochMs))
                RvCaption(origin)
            }
        }
        RvPageHeader(title, titleBlock, insets, caption = caption)
        // Before the first read the title stands over the read's failure; the revision fades in under it once read.
        if (revision == null) RvBannerSlot(banner)
        RvSkeletonFade(revision == null && banner == null, {}) {
            Column(Modifier.fillMaxWidth()) { if (revision != null) RevisionBody(revision, files, onOpen, onRename, banner) }
        }
    }
    RvRevisionRenameSheet(rename, onRename, onSaveName)
}

/** A read revision under its title: its name under [banner], then the files it changes against the head. */
@Composable
private fun RevisionBody(revision: RvRevision, files: List<RvDiffFile>?, onOpen: (String, RvDiffAt) -> Unit, onRename: ((RvRevisionRename?) -> Unit)?, banner: RvNotice?) {
    RvGutter(banner = banner) {
        RvCard {
            RvRow(
                { RvIconDisc(R.drawable.rv_sym_edit) },
                stringResource(R.string.rv_sub_name),
                revision.name ?: stringResource(R.string.rv_config_unnamed),
                onClick = onRename?.let { { it(RvRevisionRename(revision.rev, revision.name.orEmpty())) } },
                subtitleKeepWords = false,
                // The user's own name is shown whole (owner, q-s1125c-vname).
                subtitleLines = Int.MAX_VALUE,
                subtitleWhole = RvWhole.RevisionName,
                trailing = if (onRename == null) null else ({ RvChevron() }),
            )
        }
    }
    if (files == null || files.isNotEmpty()) {
        RvConfigSection(R.string.rv_config_files) {
            if (files == null) {
                RvCard { RvRow(null, RV_NO_VALUE, null) }
            } else {
                files.forEach { file -> RvSourceDiff(file, onOpen = { onOpen(file.source, it) }) }
            }
        }
        RvFootnote(stringResource(R.string.rv_template_new_flows))
    }
}

/**
 * The rename sheet over 版本紀錄 and a revision's page: open while [rename] is set ([onRename] types into and closes
 * it); 儲存 gives [onSaveName] the name trimmed, or null for an empty field, which takes the name away. 儲存 waits for a
 * name honk takes ([revisionNameAccepted]).
 */
@Composable
internal fun RvRevisionRenameSheet(rename: RvRevisionRename?, onRename: ((RvRevisionRename?) -> Unit)?, onSaveName: ((Long, String?) -> Unit)?) {
    // The sheet keeps drawing the last name typed while it falls; visible reads [rename] itself. A plain holder, since
    // only an open sheet changes it.
    val last = remember { arrayOfNulls<RvRevisionRename>(1) }
    if (rename != null) last[0] = rename
    val form = rename ?: last[0]
    RvConfirmSheet(
        visible = rename != null,
        title = stringResource(R.string.rv_sub_rename),
        body = null,
        confirm = stringResource(R.string.rv_save),
        dismiss = stringResource(R.string.rv_cancel),
        onConfirm = {
            rename?.let { onSaveName?.invoke(it.rev, it.name.trim().ifEmpty { null }) }
            onRename?.invoke(null)
        },
        onDismiss = { onRename?.invoke(null) },
        confirmEnabled = onSaveName != null && form?.name?.trim()?.let { it.isEmpty() || revisionNameAccepted(it) } == true,
    ) { form?.let { RvRevisionNameField(it) { name -> onRename?.invoke(it.copy(name = name)) } } }
}

/**
 * The rename sheet's field: the sheet's title names it, so it has no label of its own; empty, it shows the revision's
 * number, which is what the list row says while the revision has no name (the placeholder is that value, not a hint).
 */
@Composable
internal fun RvRevisionNameField(rename: RvRevisionRename, onName: (String) -> Unit) {
    RvTextField(rename.name, onName, label = null, name = stringResource(R.string.rv_sub_rename), placeholder = stringResource(R.string.rv_config_revision, rename.rev))
}
