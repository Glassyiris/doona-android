package dev.doona.android.feature.config

import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.errorCode
import dev.doona.android.honk.HonkSource
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/**
 * The source editor and its diff: [draft] is the text honk last checked (with its diagnostic), [value] the
 * editor's buffer, [edited] while that differs from the file as read, [diff] the check's diff once it passed (the diff
 * page shows while it is set), [applied] once 套用 made a new head, [working] while 檢視變更 or 套用 runs, [failure] why
 * the last command failed.
 */
@Immutable
internal data class ConfigSourceUiState(
    val draft: RvSourceDraft? = null,
    val value: TextFieldValue = TextFieldValue(),
    val diff: RvConfigDiff? = null,
    val applied: Boolean = false,
    val failure: ErrorCode? = null,
    val failureMessage: String? = null,
    val restart: String? = null,
    val paths: List<String> = emptyList(),
    val edited: Boolean = false,
    val working: Boolean = false,
)

/**
 * 原始碼 of the file at [path] and 檢視變更, over honk's native API: the file's accepted text in the editor; 檢視變更
 * has honk check the buffer laid over the file (`POST /config/validate`, the entry first): a group honk does not know
 * in this file, or else its first error, marks its span; a check that failed elsewhere is a failure; otherwise the
 * diff of the file and today's revision, which makes the diff stale when the file changed since it was read. Only the
 * latest check publishes. 套用 replaces the file (`PUT /config/sources/{id}` with the hash read) and waits
 * for honk's reload; a file changed meanwhile turns the diff stale, and 重新載入 starts over from honk's text.
 */
internal class ConfigSourceViewModel(
    private val api: NativeApi,
    private val path: String,
    private val reads: CoroutineDispatcher = Dispatchers.IO,
    /** The 1-based line the editor opens at; 0 or 1 opens at the top. */
    val line: Int = 0,
) : ViewModel() {
    private val state = MutableStateFlow(ConfigSourceUiState())
    val uiState: StateFlow<ConfigSourceUiState> = state.asStateFlow()
    private var base: HonkSource? = null

    /** The latest 檢視變更 or 重新載入; an earlier check that answers after it is dropped. */
    private val checks = AtomicInteger()

    init {
        reload()
    }

    fun onValueChange(value: TextFieldValue) {
        val read = base?.content
        state.update { it.copy(value = value, edited = read != null && read != value.text) }
    }

    /** The file's text as honk accepted it, in the editor; opened at a [line], that line selected, as a search hit is. */
    fun reload() {
        checks.incrementAndGet()
        launchRead {
            val config = NativeConfig(api).config()
            val source = config.files.firstOrNull { it.path == path } ?: throw EngineException(ErrorCode.NotFound)
            base = source
            val text = source.content
            val at = if (line > 1) rvLineSelection(text, line) else TextRange.Zero
            state.value = ConfigSourceUiState(RvSourceDraft(path, text, config.revision), TextFieldValue(text, at), paths = config.files.map { it.path })
        }
    }

    /** 檢視變更: honk's check of the buffer, then the diff. */
    fun review() {
        val source = base ?: return
        val baseRev = state.value.draft?.baseRev
        val text = state.value.value.text
        val request = checks.incrementAndGet()
        val latest = { _: ConfigSourceUiState -> request == checks.get() }
        launchWork(latest) {
            val native = NativeConfig(api)
            val entry = native.config().main
            val candidates = if (entry.path == path) listOf(path to text) else listOf(entry.path to entry.content, path to text)
            val candidate = "candidate-${candidates.lastIndex}"
            val check = native.validate(candidates)
            val located = check.diagnostics.filter { it.sourceId == candidate && it.span != null }
            val mark = located.firstOrNull { it.code == UNKNOWN_TARGET } ?: located.firstOrNull { it.level == "error" }
            if (mark != null) {
                val (start, end) = checkNotNull(mark.span).bytes(text)
                val name = rvSpanText(text, start, end).takeIf { mark.code == UNKNOWN_TARGET }
                val message = mark.message.takeIf { name == null && it.isNotBlank() }
                state.update {
                    if (latest(it)) {
                        it.copy(draft = RvSourceDraft(path, text, baseRev, RvConfigDiagnostic(start, end, name, message)), diff = null, failure = null, failureMessage = null)
                    } else {
                        it
                    }
                }
                return@launchWork
            }
            if (!check.valid) {
                val message = check.diagnostics.firstOrNull { it.level == "error" }?.message?.takeIf { it.isNotBlank() }
                throw EngineException(ErrorCode.InvalidArgument, nativeMessage = message)
            }
            val files = rvLineDiff(path, source.content, text)
            val head = native.config()
            val stale = head.files.firstOrNull { it.path == path }?.sha256 != source.sha256
            val diff = RvConfigDiff(files, baseRev, if (stale) head.revision else baseRev, stale)
            state.update { if (latest(it)) it.copy(draft = RvSourceDraft(path, text, baseRev), diff = diff, failure = null, failureMessage = null) else it }
        }
    }

    /** 套用; a file changed since it was read turns the diff stale against today's revision. */
    fun apply() {
        val preview = state.value.diff
        launchWork({ preview == null || it.diff === preview }) {
            val source = base ?: return@launchWork
            val text = state.value.draft?.text ?: return@launchWork
            try {
                NativeConfig(api).replace(source, text)
                base = null
                state.update { it.copy(applied = true, failure = null, failureMessage = null) }
            } catch (error: EngineException) {
                if (error.code != ErrorCode.Busy) throw error
                val head = NativeConfig(api).config()
                if (head.files.firstOrNull { it.path == path }?.sha256 == source.sha256) throw error
                state.update { it.copy(diff = it.diff?.copy(headRev = head.revision, stale = true), failure = null, failureMessage = null) }
            }
        }
    }

    /** Back from the diff to the editor, the text kept. */
    fun closeDiff() {
        state.update { it.copy(diff = null, failure = null, failureMessage = null) }
    }

    /** [launchRead], the page's button busy meanwhile. */
    private fun launchWork(shown: (ConfigSourceUiState) -> Boolean, block: suspend () -> Unit) {
        state.update { it.copy(working = true) }
        launchRead(shown) {
            try {
                block()
            } finally {
                state.update { it.copy(working = false) }
            }
        }
    }

    /** Runs [block]; its failure shows while [shown] still holds of the page. */
    private fun launchRead(shown: (ConfigSourceUiState) -> Boolean = { true }, block: suspend () -> Unit) {
        viewModelScope.launch(reads) {
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val engineError = error as? EngineException
                state.update { if (shown(it)) it.copy(failure = error.errorCode(), failureMessage = engineError?.nativeMessage, restart = engineError?.restartSetting) else it }
            }
        }
    }

    companion object {
        fun factory(api: NativeApi, path: String, line: Int): ViewModelProvider.Factory = viewModelFactory { initializer { ConfigSourceViewModel(api, path, line = line) } }
    }
}

/** The 1-based [line] of [text] selected, its line feed left out; past the last line, the first. */
internal fun rvLineSelection(text: String, line: Int): TextRange {
    val start = generateSequence(0) { offset -> text.indexOf('\n', offset).takeIf { it >= 0 }?.plus(1) }.elementAtOrNull(line - 1) ?: 0
    val end = text.indexOfAny(charArrayOf('\r', '\n'), start).let { if (it < 0) text.length else it }
    return TextRange(start, end)
}

/**
 * Where 搜尋檔案 goes for [query] in [value]: a bare number is that line, selected as opening at a line selects it, and
 * nothing past the last line; other text is its next hit, ignoring case, after the selection (so searching again goes
 * on to the next), from the top again past the last; null when there is none.
 */
internal fun rvSourceFind(value: TextFieldValue, query: String): TextRange? {
    val text = value.text
    val number = query.trim()
    if (number.isNotEmpty() && number.all { it in '0'..'9' }) {
        val line = number.toIntOrNull() ?: return null
        return rvLineSelection(text, line).takeIf { line in 1..text.count { it == '\n' } + 1 }
    }
    if (query.isEmpty()) return null
    val at = text.indexOf(query, value.selection.max, ignoreCase = true).takeIf { it >= 0 } ?: text.indexOf(query, ignoreCase = true)
    return if (at < 0) null else TextRange(at, at + query.length)
}

/** honk's code for a rule or setting naming a group or outbound it does not know. */
private const val UNKNOWN_TARGET = "unknown-routing-target"
