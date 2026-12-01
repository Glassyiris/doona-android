package dev.doona.android.prototype.rv.config

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RV_NO_VALUE
import dev.doona.android.designsystem.rv.RvCard
import dev.doona.android.designsystem.rv.RvListEdit
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvNoticeKind
import dev.doona.android.designsystem.rv.RvPrimaryButton
import dev.doona.android.designsystem.rv.RvRadioRow
import dev.doona.android.designsystem.rv.RvSearchField
import dev.doona.android.designsystem.rv.RvSettingsRadioCard
import dev.doona.android.designsystem.rv.RvSheet
import dev.doona.android.designsystem.rv.RvStatRow
import dev.doona.android.feature.config.ExportKind
import dev.doona.android.feature.config.MORE_TEMPLATE_IDS
import dev.doona.android.feature.config.PRIMARY_TEMPLATE_IDS
import dev.doona.android.feature.config.RvConfigAddFile
import dev.doona.android.feature.config.RvConfigData
import dev.doona.android.feature.config.RvConfigDiffPage
import dev.doona.android.feature.config.RvConfigExportSheet
import dev.doona.android.feature.config.RvConfigHistoryData
import dev.doona.android.feature.config.RvConfigHistoryPage
import dev.doona.android.feature.config.RvConfigOverviewPage
import dev.doona.android.feature.config.RvConfigRevisionPage
import dev.doona.android.feature.config.RvConfigSkippedPage
import dev.doona.android.feature.config.RvConfigSourceData
import dev.doona.android.feature.config.RvConfigSourcePage
import dev.doona.android.feature.config.RvConfigTemplateForm
import dev.doona.android.feature.config.RvRevisionRename
import dev.doona.android.feature.config.RvSourceDraft
import dev.doona.android.feature.model.rvTemplate
import dev.doona.android.feature.policies.RvTemplateRow
import dev.doona.android.prototype.rv.data.RV_NOW
import dev.doona.android.prototype.rv.policy.RvPolicyPreviewRoutes
import dev.doona.android.prototype.rv.policy.RvTemplateData

/**
 * 設定檔 and the pages it opens in the sample, as the app's config entries push them: the overview (`config`), 範本,
 * 已略過, a file's source editor (`config-file:<path>`, at a line after `#`) with its diff, 版本紀錄 and a revision
 * (`config-revision:<rev>`).
 */
internal object RvConfigPreviewRoutes {
    const val OVERVIEW = "config"
    const val TEMPLATE = "config-template"
    const val SKIPPED = "config-skipped"
    const val FILE = "config-file"
    const val DIFF = "config-diff"
    const val HISTORY = "config-history"
    const val REVISION = "config-revision"
    val all = setOf(OVERVIEW, TEMPLATE, SKIPPED, FILE, DIFF, HISTORY, REVISION)
}

/** The page at [route] on [RvConfigData] and its sample files; [push] opens a page over it and [pop] goes back. */
@Composable
internal fun RvConfigPreview(route: String, push: (String) -> Unit, pop: () -> Unit) {
    val r = RvConfigPreviewRoutes
    val file = { path: String, line: Int -> push("${r.FILE}:$path#$line") }
    when (route.substringBefore(':')) {
        r.TEMPLATE -> TemplatePage(pop)

        r.SKIPPED -> RvConfigSkippedPage(RvConfigData.overview, pop) { file(checkNotNull(it.source), checkNotNull(it.line)) }

        r.FILE -> SourcePage(route.substringAfter(':'), push, pop)

        // 套用 leaves the diff and the editor under it, as the app's does once honk took the change.
        r.DIFF -> RvConfigDiffPage(RvConfigSourceData.diff, pop, onApply = {
            pop()
            pop()
        }, onOpen = { _, _ -> pop() })

        r.HISTORY -> HistoryPage(push, pop)

        r.REVISION -> RevisionPage(route.substringAfter(':').toLong(), pop)

        else -> OverviewPage(push, pop)
    }
}

/** 設定檔: its rows open their pages; 編輯 removes files and asks for a new one's path; 匯入 picks a file and says it was read. */
@Composable
private fun OverviewPage(push: (String) -> Unit, pop: () -> Unit) {
    val r = RvConfigPreviewRoutes
    var removed by remember { mutableStateOf(emptyList<String>()) }
    var newPath by rememberSaveable { mutableStateOf<String?>(null) }
    var imported by rememberSaveable { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { imported = it != null }
    val sample = RvConfigData.overview
    val state = sample.copy(files = sample.files.filterNot { it.path in removed })
    RvConfigOverviewPage(
        state,
        pop,
        onFile = { push("${r.FILE}:$it") },
        onSkipped = { push(r.SKIPPED) },
        onEffective = { push(RvPolicyPreviewRoutes.EFFECTIVE) },
        onHistory = { push(r.HISTORY) },
        onImport = { picker.launch(arrayOf("*/*")) },
        edit = RvListEdit({ newPath = "" }, onRemove = { removed = removed + it + state.includedUnder(it) }),
        // The sample's honk cannot create a file, as the app's says through `canCreate`.
        addFile = newPath?.let { RvConfigAddFile(it, { path -> newPath = path }, null) },
        banner = if (imported) importDone { imported = false } else null,
        onTemplate = { push(r.TEMPLATE) },
    )
}

/** 匯入 read the picked file: the banner the app shows, which 完成 closes. */
@Composable
private fun importDone(onSeen: () -> Unit) = RvNotice(
    RvNoticeKind.Info,
    stringResource(R.string.rv_config_import_done),
    stringResource(R.string.rv_config_import_done_reason),
    stringResource(R.string.rv_done),
    onSeen,
)

/** 範本 as the app's draws it: the templates the sample has, 策略's in use, and no group preview yet. */
@Composable
private fun TemplatePage(pop: () -> Unit) {
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var ads by rememberSaveable { mutableStateOf(false) }
    var quic by rememberSaveable { mutableStateOf(true) }
    val current = RvTemplateData.cnDirect.id
    val rows: @Composable (List<String>) -> Unit = { ids ->
        RvCard {
            ids.forEach { id ->
                val available = RvTemplateData.all.find { it.id == id }
                RvTemplateRow(available ?: rvTemplate(id), id == (selected ?: current), id == current, kept = true, onSelect = available?.let { { selected = id } })
            }
        }
    }
    RvConfigTemplateForm(
        pop,
        R.string.rv_config_create,
        onNext = null,
        primary = { rows(PRIMARY_TEMPLATE_IDS) },
        more = { rows(MORE_TEMPLATE_IDS) },
        ads = ads,
        quic = quic,
        onAds = { ads = it },
        onQuic = { quic = it },
    ) { RvCard { RvStatRow(stringResource(R.string.rv_policy_groups), RV_NO_VALUE) } }
}

/**
 * A file's source editor at [at] (`<path>#<line>`), the line selected: the file button picks another file, 搜尋 finds
 * text in it, and 檢視變更 opens the check's diff.
 */
@Composable
private fun SourcePage(at: String, push: (String) -> Unit, pop: () -> Unit) {
    val path = at.substringBefore('#')
    val text = rvConfigTexts[path].orEmpty()
    var value by remember(at) { mutableStateOf(TextFieldValue(text, lineRange(text, at.substringAfter('#', "0").toInt()))) }
    var picking by rememberSaveable(at) { mutableStateOf(false) }
    var searching by remember(at) { mutableStateOf(false) }
    var query by remember(at) { mutableStateOf("") }
    var searchRequest by remember(at) { mutableIntStateOf(0) }
    val draft = RvSourceDraft(path, text, RvConfigData.REV.toLong())
    RvConfigSourcePage(draft, value, { value = it }, pop, { picking = true }, {
        query = ""
        searching = true
    }, { push(RvConfigPreviewRoutes.DIFF) }, searchRequest = searchRequest)
    RvSheet(picking, { picking = false }, stringResource(R.string.rv_config_files)) {
        RvSettingsRadioCard {
            RvConfigData.files.forEach { file ->
                RvRadioRow(null, file.path, file.path == path, onSelect = {
                    picking = false
                    if (file.path != path) push("${RvConfigPreviewRoutes.FILE}:${file.path}")
                })
            }
        }
    }
    val search = stringResource(R.string.rv_config_search)
    RvSheet(searching, { searching = false }, search) {
        val start = if (query.isEmpty()) -1 else value.text.indexOf(query, ignoreCase = true)
        RvSearchField(null, query, { query = it }, hint = search)
        RvPrimaryButton(search, {
            value = value.copy(selection = TextRange(start, start + query.length))
            searchRequest++
            searching = false
        }, enabled = start >= 0)
    }
}

/** Line [line] of [text] (from 1) as a selection; 0 selects nothing. */
private fun lineRange(text: String, line: Int): TextRange {
    if (line < 1) return TextRange.Zero
    val start = text.lineSequence().take(line - 1).sumOf { it.length + 1 }.coerceAtMost(text.length)
    val end = text.indexOf('\n', start)
    return TextRange(start, if (end < 0) text.length else end)
}

/** 版本紀錄: a revision opens its page, 匯出 asks which kind, and 重新命名 names a revision. */
@Composable
private fun HistoryPage(push: (String) -> Unit, pop: () -> Unit) {
    var names by remember { mutableStateOf(emptyMap<Long, String?>()) }
    var rename by remember { mutableStateOf<RvRevisionRename?>(null) }
    var asking by rememberSaveable { mutableStateOf(false) }
    var kind by rememberSaveable { mutableStateOf(ExportKind.Portable) }
    val revisions = RvConfigHistoryData.named.map { if (it.rev in names) it.copy(name = names[it.rev]) else it }
    RvConfigHistoryPage(
        revisions,
        RvConfigHistoryData.HEAD,
        RV_NOW,
        pop,
        { push("${RvConfigPreviewRoutes.REVISION}:$it") },
        { asking = true },
        rename = rename,
        onRename = { rename = it },
        onSaveName = { rev, name ->
            names = names + (rev to name)
            rename = null
        },
    )
    // The app then stages honk's export and asks where to save it; the sample has no file to save.
    RvConfigExportSheet(asking, kind, { kind = it }, onExport = { asking = false }, onDismiss = { asking = false })
}

/** Revision [rev]'s page: the head has nothing to restore; another restores and goes back, as once honk made it the head. */
@Composable
private fun RevisionPage(rev: Long, pop: () -> Unit) {
    var revision by remember(rev) { mutableStateOf(RvConfigHistoryData.named.first { it.rev == rev }) }
    var rename by remember { mutableStateOf<RvRevisionRename?>(null) }
    val head = rev == RvConfigHistoryData.HEAD
    RvConfigRevisionPage(
        revision,
        if (head) emptyList() else listOf(RvConfigHistoryData.restoreDiff),
        RV_NOW,
        pop,
        onRestore = pop.takeUnless { head },
        rename = rename,
        onRename = { rename = it },
        onSaveName = { _, name ->
            revision = revision.copy(name = name)
            rename = null
        },
    )
}
