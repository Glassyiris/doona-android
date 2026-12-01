package dev.doona.android.feature.config

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.doona.android.designsystem.rv.RvDiffFile
import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.errorCode
import dev.doona.android.feature.passing
import dev.doona.android.feature.policies.HonkPolicyRead
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeConfig
import dev.doona.android.honk.NativeRevisions
import dev.doona.android.honk.NativeRouting
import dev.doona.android.honk.daeCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A page of the configuration that reads once and again on 重試: its [value] once read, why the last read failed. */
@Immutable
internal data class ConfigRead<T>(val value: T? = null, val failure: ErrorCode? = null)

/**
 * Reads [load] on [reads] into [state] now and on every [retry], which cancels a read still running, so an older read
 * cannot land over a newer one; a read that failed for a passing reason ([ErrorCode.passing]) keeps what was read
 * before, any other leaves nothing.
 */
internal abstract class ConfigReadViewModel<T>(protected val reads: CoroutineDispatcher) : ViewModel() {
    protected val state = MutableStateFlow(ConfigRead<T>())
    val uiState: StateFlow<ConfigRead<T>> = state.asStateFlow()

    /** Blocking reads of honk. */
    protected abstract suspend fun load(): T

    private var reading: Job? = null

    fun retry() {
        reading?.cancel()
        reading = attempt(onFailure = { code -> state.update { if (code.passing) it.copy(failure = code) else ConfigRead(failure = code) } }) {
            state.value = ConfigRead(load())
        }
    }

    /** Runs [block] on [reads]; by default a failure keeps the previously loaded value. */
    protected fun attempt(onFailure: (ErrorCode) -> Unit = { code -> state.update { it.copy(failure = code) } }, block: suspend () -> Unit): Job =
        viewModelScope.launch(reads) {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                onFailure(error.errorCode())
            }
        }
}

/** 設定檔 and 已略過: honk's accepted files (`GET /config`) and what it runs from them. */
internal class ConfigOverviewViewModel(
    private val api: NativeApi,
    private val now: () -> Long = System::currentTimeMillis,
    reads: CoroutineDispatcher = Dispatchers.IO,
) : ConfigReadViewModel<RvConfigState>(reads) {
    private val _imported = MutableStateFlow<RvConfigImport?>(null)

    /** How the last 匯入 ended, until its banner is read. */
    val imported: StateFlow<RvConfigImport?> = _imported.asStateFlow()

    override suspend fun load(): RvConfigState {
        val native = NativeConfig(api)
        return rvConfigState(native.config(), HonkPolicyRead.read(api), NativeRouting(api).dnsRules(), now()).copy(canCreate = native.capabilities().create)
    }

    /**
     * 匯入: honk checks [text] as the entry file ([NativeConfig.validate]); a file it accepts replaces the entry file and
     * the page reads again, one it rejects changes nothing and says honk's first error (owner, q-import 2026-11-26).
     * A null [text] means the chosen file could not be read.
     */
    fun import(text: String?, readError: ErrorCode? = null) {
        if (text == null) {
            _imported.value = RvConfigImport.Failed(readError)
            return
        }
        _imported.value = null
        viewModelScope.launch(reads) {
            _imported.value = try {
                val native = NativeConfig(api)
                val main = native.config().main
                val check = native.validate(listOf(main.path to text))
                if (check.valid) {
                    native.replace(main, text)
                    retry()
                    RvConfigImport.Done
                } else {
                    RvConfigImport.Rejected(check.diagnostics.firstOrNull { it.level == "error" }?.message ?: check.diagnostics.firstOrNull()?.message)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                RvConfigImport.Failed(error.errorCode())
            }
        }
    }

    /** The import's banner was read. */
    fun importSeen() {
        _imported.value = null
    }

    private val _writeFailure = MutableStateFlow<ErrorCode?>(null)

    /** Why the last removal did not land. */
    val writeFailure: StateFlow<ErrorCode?> = _writeFailure.asStateFlow()

    /**
     * The files card's remove control (owner, q-edit-wire 2026-11-26): deletes the line of the `include { }` block that
     * names [path] in the file that includes it, so the file and what it includes leave the configuration; honk checks
     * the file before it takes it. The entry file cannot go.
     */
    fun removeFile(path: String) {
        val parent = state.value.value?.files?.firstOrNull { it.path == path }?.parent ?: return
        _writeFailure.value = null
        viewModelScope.launch(reads) {
            try {
                val native = NativeConfig(api)
                val source = native.config().files.firstOrNull { it.path == parent } ?: throw EngineException(ErrorCode.NotFound)
                val lines = source.content.lines()
                val at = includeLine(lines, path) ?: throw EngineException(ErrorCode.NotFound)
                native.replace(source, lines.filterIndexed { i, _ -> i != at }.joinToString("\n"))
                retry()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _writeFailure.value = error.errorCode()
            }
        }
    }

    /**
     * 新增檔案: honk adds the empty file at [path] where an include of the files already loads it, and reloads; the page
     * then reads again.
     */
    fun createFile(path: String) {
        _writeFailure.value = null
        viewModelScope.launch(reads) {
            try {
                NativeConfig(api).create(path, "")
                retry()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _writeFailure.value = error.errorCode()
            }
        }
    }

    companion object {
        fun factory(api: NativeApi): ViewModelProvider.Factory = viewModelFactory { initializer { ConfigOverviewViewModel(api) } }
    }
}

/** The 0-based line of an `include { }` block in [lines] that names [path] (quotes aside), or null. */
internal fun includeLine(lines: List<String>, path: String): Int? {
    var inside = false
    lines.forEachIndexed { i, line ->
        val code = daeCode(line)
        when {
            !inside && INCLUDE_OPEN.matches(code) -> inside = true
            inside && code == "}" -> inside = false
            inside && code.trim('\'', '"', ',', ' ') == path -> return i
        }
    }
    return null
}

private val INCLUDE_OPEN = Regex("""include\s*\{""")

/** How 匯入 ended: the file replaced the entry file, honk rejected it, or the read or write failed. */
internal sealed interface RvConfigImport {
    data object Done : RvConfigImport

    data class Rejected(val message: String?) : RvConfigImport

    data class Failed(val code: ErrorCode?) : RvConfigImport
}

/** 版本紀錄's content: the revisions newest first and the active one; [canRename], honk names revisions. */
@Immutable
internal data class RvHistory(val revisions: List<RvRevision>, val headRev: Long?, val nowEpochMs: Long, val canRename: Boolean = false)

/**
 * 版本紀錄: honk's configuration db (`GET /x-honk/config/revisions`). 匯出設定檔 hands honk's export of the accepted
 * files ([exported], one inlined document of the kind the sheet chose) on for the picker to write.
 */
internal class ConfigHistoryViewModel(
    private val api: NativeApi,
    private val now: () -> Long = System::currentTimeMillis,
    reads: CoroutineDispatcher = Dispatchers.IO,
) : ConfigReadViewModel<RvHistory>(reads) {
    private val _exported = MutableStateFlow<String?>(null)
    val exported: StateFlow<String?> = _exported.asStateFlow()
    private val _exportNotice = MutableStateFlow(ConfigRead<RvExportNotice>())
    val exportNotice = _exportNotice.asStateFlow()

    override suspend fun load(): RvHistory {
        val history = try {
            NativeRevisions(api).revisions()
        } catch (error: EngineException) {
            if (error.code != ErrorCode.Unsupported) throw error
            return RvHistory(emptyList(), null, now())
        }
        return RvHistory(history.revisions.map(::rvRevision), history.active, now(), NativeConfig(api).capabilities().rename)
    }

    fun export(kind: ExportKind = ExportKind.Portable) {
        exportNoticeSeen()
        attempt(onFailure = { _exportNotice.value = ConfigRead(failure = it) }) { _exported.value = NativeConfig(api).export(kind == ExportKind.Archive) }
    }

    private val _renameFailure = MutableStateFlow<ErrorCode?>(null)

    /** Why the last 重新命名 did not land, until its banner is read. */
    val renameFailure: StateFlow<ErrorCode?> = _renameFailure.asStateFlow()

    /** 重新命名: names revision [rev] [name], or takes its name away for null; the list then reads again, a read of its own. */
    fun rename(rev: Long, name: String?) {
        _renameFailure.value = null
        attempt(onFailure = { _renameFailure.value = it }) {
            NativeRevisions(api).rename(rev, name)
            retry()
        }
    }

    fun renameSeen() {
        _renameFailure.value = null
    }

    /** The export's banner was read. */
    fun exportNoticeSeen() {
        _exportNotice.value = ConfigRead()
    }

    fun exportHandled(open: (() -> java.io.OutputStream?)?) {
        val text = _exported.value
        _exported.value = null
        if (open != null) {
            attempt(onFailure = { _exportNotice.value = ConfigRead(failure = ErrorCode.WriteFailed) }) {
                checkNotNull(text)
                checkNotNull(open()).bufferedWriter().use { it.write(text) }
                _exportNotice.value = ConfigRead(RvExportNotice(false, emptyList()))
            }
        }
    }

    companion object {
        fun factory(api: NativeApi): ViewModelProvider.Factory = viewModelFactory { initializer { ConfigHistoryViewModel(api) } }
    }
}

/**
 * One revision's page: the revision and the files restoring it changes against the active one, line by line (null when
 * honk could not hand their text over); [canRename], honk names revisions.
 */
@Immutable
internal data class RvRevisionView(val revision: RvRevision, val files: List<RvDiffFile>?, val nowEpochMs: Long, val headRev: Long?, val canRename: Boolean = false)

/**
 * honk lists revisions without their text; the page reads the stored files of this one and of the head when it opens,
 * and keeps only their diff. Restoring activates the revision as a new head.
 */
internal class ConfigRevisionViewModel(
    private val api: NativeApi,
    private val rev: Long,
    private val now: () -> Long = System::currentTimeMillis,
    reads: CoroutineDispatcher = Dispatchers.IO,
) : ConfigReadViewModel<RvRevisionView>(reads) {
    private val _restored = MutableStateFlow(false)
    val restored: StateFlow<Boolean> = _restored.asStateFlow()

    init {
        retry()
    }

    override suspend fun load(): RvRevisionView {
        val native = NativeRevisions(api)
        val history = native.revisions()
        val revision = history.revisions.firstOrNull { it.revision == rev } ?: throw EngineException(ErrorCode.NotFound)
        val head = history.active
        val files = when (head) {
            rev -> emptyList()

            null -> null

            // A diff honk cannot hand over leaves 「—」, and 還原 still works.
            else -> try {
                rvRestoreDiff(native.revision(head).files, native.revision(rev).files)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
        return RvRevisionView(rvRevision(revision), files, now(), head, NativeConfig(api).capabilities().rename)
    }

    private val _renameFailure = MutableStateFlow<ErrorCode?>(null)

    /** Why the last 重新命名 did not land, until its banner is read. */
    val renameFailure: StateFlow<ErrorCode?> = _renameFailure.asStateFlow()

    /** 重新命名: names this revision [name], or takes its name away for null; the page then reads again, a read of its own. */
    fun rename(name: String?) {
        _renameFailure.value = null
        attempt(onFailure = { _renameFailure.value = it }) {
            NativeRevisions(api).rename(rev, name)
            retry()
        }
    }

    fun renameSeen() {
        _renameFailure.value = null
    }

    private val _restoreFailure = MutableStateFlow<ErrorCode?>(null)

    /** Why the last 還原 did not land, apart from the page's read ([uiState]'s failure), until its banner is read. */
    val restoreFailure: StateFlow<ErrorCode?> = _restoreFailure.asStateFlow()

    private var restoring: Job? = null

    /** 還原; a tap while one runs, or once it landed, does nothing. */
    fun restore() {
        if (restoring?.isActive == true || _restored.value) return
        _restoreFailure.value = null
        restoring = attempt(onFailure = { _restoreFailure.value = it }) {
            NativeRevisions(api).activate(rev)
            _restored.value = true
        }
    }

    fun restoreSeen() {
        _restoreFailure.value = null
    }

    companion object {
        fun factory(api: NativeApi, rev: Long): ViewModelProvider.Factory = viewModelFactory { initializer { ConfigRevisionViewModel(api, rev) } }
    }
}
