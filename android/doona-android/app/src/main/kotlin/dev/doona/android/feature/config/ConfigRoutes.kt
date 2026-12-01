package dev.doona.android.feature.config

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RV_NO_VALUE
import dev.doona.android.designsystem.rv.RvBannerSlot
import dev.doona.android.designsystem.rv.RvCard
import dev.doona.android.designsystem.rv.RvDiffKind
import dev.doona.android.designsystem.rv.RvListEdit
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvNoticeKind
import dev.doona.android.designsystem.rv.RvPrimaryButton
import dev.doona.android.designsystem.rv.RvRadioRow
import dev.doona.android.designsystem.rv.RvSearchField
import dev.doona.android.designsystem.rv.RvSettingsRadioCard
import dev.doona.android.designsystem.rv.RvSheet
import dev.doona.android.designsystem.rv.RvStatRow
import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.RvActionHaptic
import dev.doona.android.feature.RvRejectHaptic
import dev.doona.android.feature.messageRes
import dev.doona.android.feature.model.RvRuleSource
import dev.doona.android.feature.model.rvTemplate
import dev.doona.android.feature.policies.RvTemplateRow
import dev.doona.android.feature.policies.TemplateViewModel
import dev.doona.android.feature.readMessageRes
import dev.doona.android.feature.rereads
import dev.doona.android.feature.settings.changeBanner
import dev.doona.android.honk.NativeApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

internal val PRIMARY_TEMPLATE_IDS = listOf("cn-direct", "gfw", "global")
internal val MORE_TEMPLATE_IDS = listOf("single", "services", "regions", "homebound")

/** Where the configuration pages lead; each is a push of the app's back stack. */
internal class ConfigRoutes(
    val file: (String) -> Unit = {},
    val skipped: () -> Unit = {},
    val effective: () -> Unit = {},
    val history: () -> Unit = {},
    val revision: (Long) -> Unit = {},
    val template: () -> Unit = {},
)

@Composable
internal fun ConfigTemplateRoute(api: NativeApi, onBack: () -> Unit) {
    val vm: TemplateViewModel = viewModel(factory = TemplateViewModel.factory(api))
    val state by vm.uiState.collectAsStateWithLifecycle()
    val current = (state.source as? RvRuleSource.Template)?.template?.id
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var ads by rememberSaveable { mutableStateOf(false) }
    var quic by rememberSaveable { mutableStateOf(true) }
    // A template is a choice among rows: it ticks as a segment does when the choice moves.
    val haptic = LocalHapticFeedback.current
    val rows: @Composable (List<String>) -> Unit = { ids ->
        RvCard {
            ids.forEach { id ->
                val available = state.templates?.find { it.id == id }
                val pick = {
                    if (id != (selected ?: current)) haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    selected = id
                }
                RvTemplateRow(available ?: rvTemplate(id), id == (selected ?: current), id == current, kept = true, onSelect = pick.takeIf { available != null })
            }
        }
    }
    // honk-gap:config-template-create — no validated group preview or creation contract.
    RvConfigTemplateForm(
        onBack,
        R.string.rv_config_create,
        onNext = null,
        primary = {
            RvBannerSlot(readFailed(state.failure, vm::retry))
            rows(PRIMARY_TEMPLATE_IDS)
        },
        more = { rows(MORE_TEMPLATE_IDS) },
        ads = ads,
        quic = quic,
        onAds = { ads = it },
        onQuic = { quic = it },
    ) {
        RvCard { RvStatRow(stringResource(R.string.rv_policy_groups), RV_NO_VALUE) }
    }
}

/** A read that failed, with 重試; over what the page read before when it failed for a passing reason. */
@Composable
internal fun readFailed(failure: ErrorCode?, retry: () -> Unit): RvNotice? = failure?.let {
    RvNotice(RvNoticeKind.Error, stringResource(R.string.rv_config_read_failed), stringResource(it.readMessageRes()), stringResource(R.string.rv_retry), retry)
}

@Composable
internal fun ConfigOverviewRoute(api: NativeApi, onBack: () -> Unit, routes: ConfigRoutes) =
    ConfigOverviewRoute(viewModel<ConfigOverviewViewModel>(factory = ConfigOverviewViewModel.factory(api)), onBack, routes)

/**
 * 設定檔 on a given [viewModel], for a caller (a test) that makes its own. 匯入設定檔 opens the system picker and hands
 * the picked file's text to [ConfigOverviewViewModel.import]; how it ended is the page's banner.
 */
@Composable
internal fun ConfigOverviewRoute(viewModel: ConfigOverviewViewModel, onBack: () -> Unit, routes: ConfigRoutes) {
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.retry() }
    val imported by viewModel.imported.collectAsStateWithLifecycle()
    val writeFailure by viewModel.writeFailure.collectAsStateWithLifecycle()
    // 匯入 is felt when honk answers; a file's add and delete confirmed on their sheets' yes, and reject when refused.
    RvActionHaptic(imported) { _, now -> now?.let { if (it == RvConfigImport.Done) HapticFeedbackType.Confirm else HapticFeedbackType.Reject } }
    RvRejectHaptic(writeFailure)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var newPath by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        val bytes = ByteArrayOutputStream()
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            if (bytes.size() + n > RvConfigLimits.BYTES) throw EngineException(ErrorCode.SourceLimit)
                            bytes.write(buffer, 0, n)
                        }
                        bytes.toString(Charsets.UTF_8.name())
                    }
                }
            }
            viewModel.import(result.getOrNull(), (result.exceptionOrNull() as? EngineException)?.code)
        }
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
        banner = readFailed(ui.failure, viewModel::retry) ?: imported?.let { importBanner(it, viewModel::importSeen) { picker.launch(arrayOf("*/*")) } }
            ?: writeFailure?.let { changeBanner(stringResource(R.string.rv_config_apply_failed), it, viewModel::retry) },
    )
}

/** How 匯入 ended: done (read, it closes), or rejected or failed with 選擇其他檔案. */
@Composable
private fun importBanner(imported: RvConfigImport, onSeen: () -> Unit, onPick: () -> Unit): RvNotice = when (imported) {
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
 * closes the diff once it has left. Back from the editor drops the draft.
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
    val failure = readFailed(ui.failure, if (draft == null) viewModel::reload else viewModel::review)
    RvConfigSourcePage(draft, ui.value, viewModel::onValueChange, onBack, { picking = true }, {
        query = ""
        searching = true
    }, viewModel::review, failure, searchRequest)
    if (draft == null) return
    // Opened once per review: the editor shows again under the diff while that leaves, the review still held.
    var diffShown by rememberSaveable(draft.path) { mutableStateOf(false) }
    val reviewed = ui.diff != null
    LaunchedEffect(reviewed) {
        if (reviewed && !diffShown) onDiff()
        diffShown = reviewed
    }
    RvSheet(picking, { picking = false }, stringResource(R.string.rv_config_files)) {
        RvSettingsRadioCard {
            ui.paths.forEach { path ->
                RvRadioRow(null, path, path == draft.path, onSelect = {
                    picking = false
                    onFile(path)
                })
            }
        }
    }
    val search = stringResource(R.string.rv_config_search)
    RvSheet(searching, { searching = false }, search) {
        val start = if (query.isEmpty()) -1 else ui.value.text.indexOf(query, ignoreCase = true)
        RvSearchField(null, query, { query = it }, hint = search)
        RvPrimaryButton(search, {
            viewModel.onValueChange(ui.value.copy(selection = TextRange(start, start + query.length)))
            searchRequest++
            searching = false
        }, enabled = start >= 0)
    }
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
    val failure = ui.failure?.let { RvNotice(RvNoticeKind.Error, stringResource(R.string.rv_config_apply_failed), stringResource(it.messageRes()), stringResource(R.string.rv_config_reload), viewModel::reload) }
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
    }, failure = failure)
}

@Composable
internal fun ConfigHistoryRoute(api: NativeApi, onBack: () -> Unit, routes: ConfigRoutes) =
    ConfigHistoryRoute(viewModel<ConfigHistoryViewModel>(factory = ConfigHistoryViewModel.factory(api)), onBack, routes)

/**
 * 版本紀錄; 匯出設定檔 asks first, since the file carries credentials, and which kind, then stages honk's export of that
 * kind; an export banner's action reopens the sheet. 重新命名 is there while honk names revisions; a rename honk refused
 * says so, and its action reopens the sheet on the name tried.
 */
@Composable
internal fun ConfigHistoryRoute(viewModel: ConfigHistoryViewModel, onBack: () -> Unit, routes: ConfigRoutes, confirmExport: Boolean = false) {
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.retry() }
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
    var tried by remember { mutableStateOf<RvRevisionRename?>(null) }
    // 匯出 and 重新命名 confirmed on their sheets' yes; each is felt again only when it is refused or fails.
    RvRejectHaptic(notice.failure ?: notice.value?.takeIf { it.refused })
    RvRejectHaptic(renameFailure)
    // One page from the first wait on; a failed read shows its banner over the page, or alone under the title before the first read.
    val history = ui.value
    val banner = readFailed(ui.failure, viewModel::retry)
        ?: notice.failure?.let { exportFailed(it) { asking = true } }
        ?: renameFailure?.let {
            renameFailed(it) {
                viewModel.renameSeen()
                rename = tried
            }
        }
        ?: rvExportBanner(
            notice.value,
            onArchive = {
                viewModel.exportNoticeSeen()
                asking = true
            },
            onSeen = viewModel::exportNoticeSeen,
        )
    RvConfigHistoryPage(
        history?.revisions,
        history?.headRev,
        history?.nowEpochMs ?: 0L,
        onBack,
        routes.revision,
        { asking = true },
        rename = rename.takeIf { history != null },
        onRename = if (history?.canRename == true) ({ rename = it }) else null,
        onSaveName = if (history?.canRename == true) {
            (
                { rev, name ->
                    tried = RvRevisionRename(rev, name.orEmpty())
                    viewModel.rename(rev, name)
                }
                )
        } else {
            null
        },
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
    var rename by remember { mutableStateOf<RvRevisionRename?>(null) }
    var tried by remember { mutableStateOf<RvRevisionRename?>(null) }
    LaunchedEffect(restored) { if (restored) onRestored() }
    // 還原 is felt when honk made the new head or refused it; 重新命名 confirmed on its sheet's yes.
    RvActionHaptic(restored) { _, now -> HapticFeedbackType.Confirm.takeIf { now } }
    RvRejectHaptic(restoreFailure)
    RvRejectHaptic(renameFailure)
    // One page from the first wait on: before the read it is the title over the read's failure.
    val view = ui.value
    val banner = readFailed(ui.failure, viewModel::retry)
        ?: restoreFailure?.let {
            changeBanner(stringResource(R.string.rv_config_restore_failed), it) {
                viewModel.restoreSeen()
                if (it.rereads) viewModel.retry() else viewModel.restore()
            }
        }
        ?: renameFailure?.let {
            renameFailed(it) {
                viewModel.renameSeen()
                rename = tried
            }
        }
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
        onSaveName = if (view?.canRename == true) {
            (
                { rev, name ->
                    tried = RvRevisionRename(rev, name.orEmpty())
                    viewModel.rename(name)
                }
                )
        } else {
            null
        },
        banner = banner,
    )
}

/** A rename honk refused; [onRetry] reopens the sheet on the name tried. */
@Composable
private fun renameFailed(code: ErrorCode, onRetry: () -> Unit): RvNotice = changeBanner(stringResource(R.string.rv_config_rename_failed), code, onRetry)

/** An export that failed; an archive honk keeps from a caller that has not signed in says so. [onRetry] reopens the sheet. */
@Composable
private fun exportFailed(code: ErrorCode, onRetry: () -> Unit): RvNotice = if (code == ErrorCode.SecretInContent) {
    RvNotice(RvNoticeKind.Error, stringResource(R.string.rv_config_export_failed), stringResource(R.string.rv_config_export_denied), stringResource(R.string.rv_retry), onRetry, titleKeepWords = false)
} else {
    changeBanner(stringResource(R.string.rv_config_export_failed), code, onRetry)
}
