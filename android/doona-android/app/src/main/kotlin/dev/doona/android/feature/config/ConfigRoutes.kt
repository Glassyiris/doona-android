package dev.doona.android.feature.config

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RvConfirmSheet
import dev.doona.android.designsystem.rv.RvDiffKind
import dev.doona.android.designsystem.rv.RvFieldMessage
import dev.doona.android.designsystem.rv.RvListEdit
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvNoticeKind
import dev.doona.android.designsystem.rv.RvPrimaryButton
import dev.doona.android.designsystem.rv.RvRadioRow
import dev.doona.android.designsystem.rv.RvSearchField
import dev.doona.android.designsystem.rv.RvSettingsRadioCard
import dev.doona.android.designsystem.rv.RvSheet
import dev.doona.android.designsystem.rv.RvSheetBody
import dev.doona.android.designsystem.rv.RvSheetHead
import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.RvActionHaptic
import dev.doona.android.feature.RvRejectHaptic
import dev.doona.android.feature.messageRes
import dev.doona.android.feature.policies.RvReadOnReturn
import dev.doona.android.feature.readMessageRes
import dev.doona.android.feature.rereads
import dev.doona.android.feature.settings.changeBanner
import dev.doona.android.feature.subscriptions.SubscriptionHttpWarning
import dev.doona.android.honk.NativeApi

/** Where the configuration pages lead; each is a push of the app's back stack. */
internal class ConfigRoutes(
    val file: (String) -> Unit = {},
    val skipped: () -> Unit = {},
    val effective: () -> Unit = {},
    val history: () -> Unit = {},
    val revision: (Long) -> Unit = {},
    val template: () -> Unit = {},
)

/** A read that failed, with 重試; over what the page read before when it failed for a passing reason. */
@Composable
internal fun readFailed(failure: ErrorCode?, retry: () -> Unit, message: String? = null): RvNotice? = failure?.let {
    RvNotice(RvNoticeKind.Error, stringResource(R.string.rv_config_read_failed), message ?: stringResource(it.readMessageRes()), stringResource(R.string.rv_retry), retry)
}

@Composable
internal fun ConfigOverviewRoute(api: NativeApi, onBack: () -> Unit, routes: ConfigRoutes) =
    ConfigOverviewRoute(viewModel<ConfigOverviewViewModel>(factory = ConfigOverviewViewModel.factory(api)), onBack, routes)

/**
 * 設定檔 on a given [viewModel], for a caller (a test) that makes its own. 匯入設定檔 opens the system picker and hands
 * the picked file to [ConfigOverviewViewModel.import]; how it ended is the page's banner.
 */
@Composable
internal fun ConfigOverviewRoute(viewModel: ConfigOverviewViewModel, onBack: () -> Unit, routes: ConfigRoutes) {
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.retry() }
    // Back from a file's editor or 版本紀錄, which may have changed the files, it reads again.
    RvReadOnReturn(viewModel::retry)
    val imported by viewModel.imported.collectAsStateWithLifecycle()
    val writeFailure by viewModel.writeFailure.collectAsStateWithLifecycle()
    val notIncluded by viewModel.notIncluded.collectAsStateWithLifecycle()
    RvActionHaptic(imported) { _, now ->
        when (now) {
            RvConfigImport.Done -> HapticFeedbackType.Confirm
            is RvConfigImport.Failed, is RvConfigImport.Rejected -> HapticFeedbackType.Reject
            else -> null
        }
    }
    RvRejectHaptic(writeFailure)
    RvRejectHaptic(notIncluded)
    val resolver = LocalContext.current.contentResolver
    var newPath by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        viewModel.import { resolver.openInputStream(uri) }
    }
    // One page from the first wait on: before the read it is the title, the read's failure and 範本.
    val config = ui.value
    RvConfigOverviewPage(
        config,
        onBack,
        routes.file,
        routes.skipped,
        routes.effective,
        routes.history,
        onImport = { picker.launch(arrayOf("*/*")) },
        onTemplate = routes.template,
        edit = RvListEdit(onAdd = { newPath = "" }, onRemove = viewModel::removeFile),
        addFile = newPath?.takeIf { config != null }?.let { RvConfigAddFile(it, { path -> newPath = path }, viewModel::createFile.takeIf { config?.canCreate == true }) },
        banner = readFailed(ui.failure, viewModel::retry) ?: imported?.let { importBanner(it, { viewModel.importSeen(it) }) { picker.launch(arrayOf("*/*")) } }
            ?: notIncluded?.let { path ->
                val entry = config?.files?.firstOrNull { it.parent == null }?.path.orEmpty()
                notIncludedBanner(path, entry) {
                    viewModel.notIncludedSeen()
                    routes.file(entry)
                }
            }
            ?: writeFailure?.let { changeBanner(stringResource(R.string.rv_config_apply_failed), it, viewModel::retry) },
    )
    val pending = imported as? RvConfigImport.AwaitingHttpConsent
    SubscriptionHttpWarning(pending != null, { pending?.let(viewModel::confirmHttpImport) }, { pending?.let(viewModel::importSeen) })
}

/** 新增檔案 left [path] with no include loading it: the include to add to [entry], and 開啟設定檔 on it ([onOpen]). */
@Composable
private fun notIncludedBanner(path: String, entry: String, onOpen: () -> Unit) = RvNotice(
    RvNoticeKind.Error,
    stringResource(R.string.rv_list_create_failed_title, path),
    stringResource(R.string.rv_config_file_not_included, entry, path),
    stringResource(R.string.rv_config_open),
    onOpen,
    titleKeepWords = false,
    reasonKeepWords = false,
)

/** How 匯入 ended: done (read, it closes), or rejected or failed with 選擇其他檔案. */
@Composable
private fun importBanner(imported: RvConfigImport, onSeen: () -> Unit, onPick: () -> Unit): RvNotice? = when (imported) {
    is RvConfigImport.AwaitingHttpConsent -> null

    RvConfigImport.Done -> RvNotice(
        RvNoticeKind.Info,
        stringResource(R.string.rv_config_import_done),
        stringResource(R.string.rv_config_import_done_reason),
        stringResource(R.string.rv_done),
        onSeen,
    )

    is RvConfigImport.Rejected -> RvNotice(
        RvNoticeKind.Error,
        stringResource(R.string.rv_config_import_refused),
        imported.message ?: stringResource(R.string.rv_config_import_rejected_reason),
        stringResource(R.string.rv_config_pick_again),
        onPick,
        reasonKeepWords = false,
    )

    is RvConfigImport.Failed -> RvNotice(
        RvNoticeKind.Error,
        stringResource(if (imported.code == null) R.string.rv_config_read_failed else R.string.rv_config_import_refused),
        imported.code?.let { stringResource(it.messageRes()) },
        stringResource(R.string.rv_config_pick_again),
        onPick,
    )
}

@Composable
internal fun ConfigSkippedRoute(api: NativeApi, onBack: () -> Unit, onOpen: (String, Int) -> Unit) =
    ConfigSkippedRoute(viewModel<ConfigOverviewViewModel>(factory = ConfigOverviewViewModel.factory(api)), onBack, onOpen)

/** 已略過: a row opens its file ([onOpen] gets the path). */
@Composable
internal fun ConfigSkippedRoute(viewModel: ConfigOverviewViewModel, onBack: () -> Unit, onOpen: (String, Int) -> Unit) {
    LaunchedEffect(viewModel) { viewModel.retry() }
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    val config = ui.value
    RvConfigSkippedPage(config, onBack, readFailed(ui.failure, viewModel::retry)) { onOpen(checkNotNull(it.source), checkNotNull(it.line)) }
}

/** The source editor's ViewModel for the file at [path], open at [line]: the editor's and its diff's, which is a step of it. */
@Composable
internal fun configSource(api: NativeApi, path: String, line: Int): ConfigSourceViewModel =
    viewModel(key = path, factory = ConfigSourceViewModel.factory(api, path, line))

@Composable
internal fun ConfigSourceRoute(api: NativeApi, path: String, line: Int, onBack: () -> Unit, onDiff: () -> Unit, onFile: (String) -> Unit) =
    ConfigSourceRoute(configSource(api, path, line), onBack, onDiff, onFile)

/**
 * 原始碼; once 檢視變更 passed, its diff opens as a page of its own ([onDiff], [ConfigDiffRoute]) on the same draft, which
 * closes the diff once it has left. Back from the editor drops the draft, after asking while it holds edits.
 */
@Composable
internal fun ConfigSourceRoute(viewModel: ConfigSourceViewModel, onBack: () -> Unit, onDiff: () -> Unit, onFile: (String) -> Unit) {
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    val draft = ui.draft
    val path = draft?.path
    var picking by rememberSaveable(path) { mutableStateOf(false) }
    // Open and the text typed apart, so the sheet keeps its text while it falls.
    var searching by remember(path) { mutableStateOf(false) }
    var query by remember(path) { mutableStateOf("") }
    var searchRequest by remember(path) { mutableIntStateOf(0) }
    // One page from the first wait on: before the read it is the title over the read's failure.
    val failure = readFailed(ui.failure, if (draft == null) viewModel::reload else viewModel::review, ui.failureMessage)
    val leave = discardBack(ui.edited && ui.diff == null, onBack)
    RvConfigSourcePage(draft, ui.value, viewModel::onValueChange, leave, { picking = true }, { searching = true }, viewModel::review, failure, searchRequest, atLine = viewModel.line > 1, reviewing = ui.working, edited = ui.edited)
    if (draft == null) return
    // Opened once per review: the editor shows again under the diff while that leaves, the review still held.
    var diffShown by rememberSaveable(draft.path) { mutableStateOf(false) }
    val reviewed = ui.diff != null
    LaunchedEffect(reviewed) {
        if (reviewed && !diffShown) onDiff()
        diffShown = reviewed
    }
    RvSheet(picking, { picking = false }, RvSheetHead(stringResource(R.string.rv_config_files))) {
        RvSheetBody(null, block = {
            RvSettingsRadioCard {
                ui.paths.forEach { path ->
                    RvRadioRow(null, path, path == draft.path, onSelect = {
                        picking = false
                        onFile(path)
                    })
                }
            }
        })
    }
    val search = stringResource(R.string.rv_config_search)
    // The query stays while the editor is open; the sheet opens with the cursor in it.
    RvSheet(searching, { searching = false }, RvSheetHead(search)) {
        val hit = remember(query, ui.value) { rvSourceFind(ui.value, query) }
        // The keyboard's search key does what the button does, while there is a hit to go to.
        val find = {
            hit?.let { viewModel.onValueChange(ui.value.copy(selection = it)) }
            searchRequest++
            searching = false
        }
        val focus = remember { FocusRequester() }
        LaunchedEffect(focus) {
            // One frame later the field is placed and can take the focus.
            withFrameNanos {}
            focus.requestFocus()
        }
        RvSheetBody(null, block = {
            RvSearchField(null, query, { query = it }, focus = focus, hint = search, onSearch = find.takeIf { hit != null })
            if (query.isNotEmpty() && hit == null) RvFieldMessage(stringResource(R.string.rv_config_search_none))
        }) {
            RvPrimaryButton(search, find, enabled = hit != null)
        }
    }
}

/**
 * Back, from the bar or the system, while the editor holds edits ([edited]) asks 捨棄變更？ first, and leaves ([onBack])
 * only on 捨棄; without edits it leaves at once. Returns what the bar's back runs.
 */
@Composable
private fun discardBack(edited: Boolean, onBack: () -> Unit): () -> Unit {
    var asking by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = edited && !asking) { asking = true }
    RvConfirmSheet(
        visible = asking,
        title = stringResource(R.string.rv_config_discard_title),
        body = stringResource(R.string.rv_config_discard_body),
        confirm = stringResource(R.string.rv_config_discard),
        dismiss = stringResource(R.string.rv_cancel),
        onConfirm = {
            asking = false
            onBack()
        },
        onDismiss = { asking = false },
    )
    return { if (edited) asking = true else onBack() }
}

/**
 * 檢視變更's diff over the source editor's draft ([viewModel], the editor's): Back returns to the editor with the draft
 * kept, a tapped line goes back there with that line selected, and [onApplied] runs once 套用 made a new head. Restored
 * without its review, it goes back to the editor.
 */
@Composable
internal fun ConfigDiffRoute(viewModel: ConfigSourceViewModel, onBack: () -> Unit, onApplied: () -> Unit) {
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(ui.applied) { if (ui.applied) onApplied() }
    RvActionHaptic(ui.applied) { _, now -> HapticFeedbackType.Confirm.takeIf { now } }
    RvRejectHaptic(ui.failure)
    val diff = ui.diff
    if (diff == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    // honk refused before writing: the setting cannot change while it runs, so the action returns to the draft, which reload would discard.
    val failure = ui.failure?.let { code ->
        val title = stringResource(R.string.rv_config_apply_failed)
        ui.restart?.let { RvNotice(RvNoticeKind.Error, title, stringResource(R.string.rv_config_restart_setting, it), stringResource(R.string.rv_config_edit_source), onBack) }
            ?: RvNotice(RvNoticeKind.Error, title, ui.failureMessage ?: stringResource(code.messageRes()), stringResource(R.string.rv_config_reload), viewModel::reload)
    }
    RvConfigDiffPage(diff, onBack, viewModel::apply, viewModel::reload, onOpen = { path, at ->
        val line = if (!at.base) {
            at.line
        } else {
            val hunk = diff.files.orEmpty().first { it.source == path }.hunks.first { rows -> rows.any { it.at == at } }
            val i = hunk.indexOfFirst { it.at == at }
            (i + 1..hunk.lastIndex).firstNotNullOfOrNull { n -> hunk[n].takeUnless { it.kind == RvDiffKind.Removed }?.line }
                ?: (i - 1 downTo 0).firstNotNullOfOrNull { n -> hunk[n].takeUnless { it.kind == RvDiffKind.Removed }?.line } ?: 1
        }
        val text = ui.value.text
        val breaks = charArrayOf('\r', '\n')
        var start = 0
        repeat(line - 1) {
            val end = text.indexOfAny(breaks, start)
            start = end + if (text.startsWith("\r\n", end)) 2 else 1
        }
        val end = text.indexOfAny(breaks, start)
        viewModel.onValueChange(ui.value.copy(selection = TextRange(start, if (end < 0) text.length else end)))
        onBack()
    }, failure = failure, applying = ui.working)
}

@Composable
internal fun ConfigHistoryRoute(api: NativeApi, onBack: () -> Unit, routes: ConfigRoutes) =
    ConfigHistoryRoute(viewModel<ConfigHistoryViewModel>(factory = ConfigHistoryViewModel.factory(api)), onBack, routes)

/**
 * 版本紀錄; 匯出設定檔 asks first, since the file carries credentials, and which kind, then stages honk's export of that
 * kind; a failed export's action reopens the sheet. 重新命名 is there while honk names revisions; a rename honk refused
 * says so, and its action reopens the sheet on the name tried. The list reads again whenever it shows again; back from
 * a revision's page with a new head that is a restore, it says that revision was restored.
 */
@Composable
internal fun ConfigHistoryRoute(viewModel: ConfigHistoryViewModel, onBack: () -> Unit, routes: ConfigRoutes, confirmExport: Boolean = false) {
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.retry() }
    RvReadOnReturn(viewModel::retry)
    val exported by viewModel.exported.collectAsStateWithLifecycle()
    val notice by viewModel.exportNotice.collectAsStateWithLifecycle()
    var asking by rememberSaveable { mutableStateOf(confirmExport) }
    var kind by rememberSaveable { mutableStateOf(ExportKind.Portable) }
    val resolver = LocalContext.current.contentResolver
    var pickerOpen by rememberSaveable { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        viewModel.exportHandled(uri?.let { { resolver.openOutputStream(it, "wt") } })
        pickerOpen = false
    }
    LaunchedEffect(exported) {
        if (exported != null && !pickerOpen) {
            pickerOpen = true
            picker.launch("honk.dae")
        }
    }
    val renameFailure by viewModel.renameFailure.collectAsStateWithLifecycle()
    var rename by remember { mutableStateOf<RvRevisionRename?>(null) }
    // 匯出 and 重新命名 confirmed on their sheets' yes; each is felt again only when it is refused or fails.
    RvRejectHaptic(notice.failure)
    RvRejectHaptic(renameFailure?.code)
    // One page from the first wait on; a failed read shows its banner over the page, or alone under the title before the first read.
    val history = ui.value
    val restore = remember { RestoreNotice() }
    LaunchedEffect(history?.headRev) { history?.let(restore::read) }
    val banner = readFailed(ui.failure, viewModel::retry)
        ?: notice.failure?.let { exportFailed(it) { asking = true } }
        ?: renameFailure?.let { failure -> renameFailed(failure, viewModel::renameSeen) { rename = it } }
        ?: restore.restored?.let { RvNotice(RvNoticeKind.Info, stringResource(R.string.rv_config_restored, it), null, stringResource(R.string.rv_done), { restore.restored = null }) }
        ?: notice.value?.let { RvNotice(RvNoticeKind.Info, stringResource(R.string.rv_config_export_done), null, stringResource(R.string.rv_done), viewModel::exportNoticeSeen) }
    RvConfigHistoryPage(
        history?.revisions,
        history?.headRev,
        history?.nowEpochMs ?: 0L,
        onBack,
        { restore.open(it, history?.headRev, routes.revision) },
        { asking = true },
        rename = rename.takeIf { history != null },
        onRename = if (history?.canRename == true) ({ rename = it }) else null,
        onSaveName = if (history?.canRename == true) viewModel::rename else null,
        banner = banner,
    )
    RvConfigExportSheet(
        visible = asking && history != null,
        kind = kind,
        onKind = { kind = it },
        onExport = {
            asking = false
            viewModel.export(it)
        },
        onDismiss = { asking = false },
    )
}

/**
 * 版本紀錄's word on a restore: [open] notes the revision it opens and the head then; once a [read] shows the head moved
 * to a restore, [restored] is that revision, until its banner is read.
 */
@Stable
private class RestoreNotice {
    private var opened: Pair<Long, Long?>? = null
    var restored by mutableStateOf<Long?>(null)

    fun open(rev: Long, head: Long?, go: (Long) -> Unit) {
        opened = rev to head
        go(rev)
    }

    fun read(history: RvHistory) {
        val (rev, before) = opened ?: return
        val head = history.revisions.firstOrNull { it.rev == history.headRev } ?: return
        if (head.rev == before) return
        opened = null
        if (head.origin == RvRevisionOrigin.Restore) restored = rev
    }
}

@Composable
internal fun ConfigRevisionRoute(api: NativeApi, rev: Long, onBack: () -> Unit, onRestored: () -> Unit) =
    ConfigRevisionRoute(viewModel<ConfigRevisionViewModel>(key = "rev-$rev", factory = ConfigRevisionViewModel.factory(api, rev)), onBack, onRestored)

/** A revision's page; [onRestored] runs once 還原 made a new head. 重新命名 is as on 版本紀錄. */
@Composable
internal fun ConfigRevisionRoute(viewModel: ConfigRevisionViewModel, onBack: () -> Unit, onRestored: () -> Unit) {
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    val restored by viewModel.restored.collectAsStateWithLifecycle()
    val restoreFailure by viewModel.restoreFailure.collectAsStateWithLifecycle()
    val renameFailure by viewModel.renameFailure.collectAsStateWithLifecycle()
    val restoring by viewModel.restoring.collectAsStateWithLifecycle()
    var rename by remember { mutableStateOf<RvRevisionRename?>(null) }
    LaunchedEffect(restored) { if (restored) onRestored() }
    // 還原 is felt when honk made the new head or refused it; 重新命名 confirmed on its sheet's yes.
    RvActionHaptic(restored) { _, now -> HapticFeedbackType.Confirm.takeIf { now } }
    RvRejectHaptic(restoreFailure)
    RvRejectHaptic(renameFailure?.code)
    // One page from the first wait on: before the read it is the title over the read's failure.
    val view = ui.value
    val banner = readFailed(ui.failure, viewModel::retry)
        ?: restoreFailure?.let {
            changeBanner(stringResource(R.string.rv_config_restore_failed), it) {
                viewModel.restoreSeen()
                if (it.rereads) viewModel.retry() else viewModel.restore()
            }
        }
        ?: renameFailure?.let { failure -> renameFailed(failure, viewModel::renameSeen) { rename = it } }
    // Nothing to restore once its content is known to match the head; an unknown diff ([files] null) keeps 還原.
    val restore = if (view == null || view.files?.isEmpty() == true) null else viewModel::restore
    RvConfigRevisionPage(
        view?.revision,
        view?.files,
        view?.nowEpochMs ?: 0L,
        onBack,
        restore,
        rename = rename.takeIf { view != null },
        onRename = if (view?.canRename == true) ({ rename = it }) else null,
        onSaveName = if (view?.canRename == true) viewModel::rename else null,
        banner = banner,
        restoring = restoring,
    )
}

/** A rename honk refused; its action reads the banner ([onSeen]) and reopens the sheet ([reopen]) on the name tried. */
@Composable
private fun renameFailed(failure: RvRenameFailure, onSeen: () -> Unit, reopen: (RvRevisionRename) -> Unit): RvNotice =
    changeBanner(stringResource(R.string.rv_config_rename_failed), failure.code) {
        onSeen()
        reopen(failure.tried)
    }

/** An export that failed; an archive honk keeps from a caller that has not signed in says so. [onRetry] reopens the sheet. */
@Composable
private fun exportFailed(code: ErrorCode, onRetry: () -> Unit): RvNotice = if (code == ErrorCode.SecretInContent) {
    RvNotice(RvNoticeKind.Error, stringResource(R.string.rv_config_export_failed), stringResource(R.string.rv_config_export_denied), stringResource(R.string.rv_retry), onRetry, titleKeepWords = false)
} else {
    changeBanner(stringResource(R.string.rv_config_export_failed), code, onRetry)
}
