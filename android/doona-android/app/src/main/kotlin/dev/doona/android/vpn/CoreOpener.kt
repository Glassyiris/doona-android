package dev.doona.android.vpn

import dev.doona.android.data.geo.GeoAssets
import dev.doona.android.engine.FailureReason
import dev.doona.android.feature.policies.HonkTemplates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** What opening honk left. */
internal sealed interface CoreState {
    data object Ready : CoreState

    /** honk found its active revision unusable and an earlier one to restore: only the revision routes answer. */
    data object Recovery : CoreState

    /** [error] is honk's `EmbedStartError` JSON; null when the library did not load or the call threw. */
    data class Failed(val error: String?, val incompatible: Boolean = false) : CoreState {
        val reason get() = if (incompatible) FailureReason.IncompatibleCore else FailureReason.StartFailed
    }
}

/**
 * Opens honk once per process, on [io] (plan D2): its data directory is `honk/` under [noBackupDir], beside the core's
 * `crash/`. [performanceMode] is read as honk opens, and counts as off when the read fails; honk keeps the thread count
 * it gave until the process ends. [restoreMode] runs once honk is ready and before anything can start the tunnel, and after
 * each configuration honk loads; honk stays in rule mode when it fails. [resolvers] are the network's DNS servers, which
 * honk gets as it opens: it downloads subscriptions before any tunnel runs, and Android has no resolv.conf for it.
 */
internal class CoreOpener(
    private val core: HonkCore,
    private val noBackupDir: () -> File,
    private val io: CoroutineDispatcher,
    private val files: HonkFiles,
    private val performanceMode: suspend () -> Boolean = { false },
    private val restoreMode: suspend () -> Unit = {},
    private val resolvers: () -> String? = { null },
    private val onRecovered: () -> Unit = {},
) {
    private val mutex = Mutex()
    private val _state = MutableStateFlow<CoreState?>(null)
    private val _appliedPerformanceMode = MutableStateFlow<Boolean?>(null)
    val appliedPerformanceMode = _appliedPerformanceMode.asStateFlow()

    /** Null until `open` returned. */
    val state: StateFlow<CoreState?> = _state.asStateFlow()

    suspend fun await(): CoreState = state.filterNotNull().first()

    fun disable() {
        _state.value = CoreState.Failed(null, incompatible = true)
    }

    private fun cached() = _state.value?.takeUnless { it is CoreState.Failed && !it.incompatible }

    /** Transient storage failures may clear; a broken JNI ABI cannot recover within this process. */
    suspend fun open(): CoreState = cached() ?: mutex.withLock { cached() ?: withContext(io) { openCore() }.also { _state.value = it } }

    /** Reads honk's state again, as after a restore took it out of recovery; an engine that never opened stays failed. */
    suspend fun refresh() {
        val recovered = mutex.withLock {
            if (_state.value !is CoreState.Recovery) return@withLock false
            val now = try {
                withContext(io) {
                    guarded("state", HonkState.RECOVERY) { core.state() }.also { if (it != HonkState.RECOVERY) guarded("mode", Unit) { restoreMode() } }
                }
            } catch (_: LinkageError) {
                disable()
                return@withLock false
            }
            if (now != HonkState.RECOVERY) {
                _state.value = CoreState.Ready
                true
            } else {
                false
            }
        }
        if (recovered) onRecovered()
    }

    /** Gives honk the saved mode again after it loaded a configuration. */
    suspend fun reloaded() = guarded("mode", Unit) { withContext(io) { restoreMode() } }

    private suspend fun openCore(): CoreState = try {
        val dir = noBackupDir()
        val dataDir = dir.resolve(DATA_DIR)
        val performance = storedPerformanceMode()
        val workers = if (performance) PERFORMANCE_WORKERS else WORKERS
        val opened = guarded("open", CoreState.Failed(null)) {
            val config = files.prepare(dataDir)
            val error = core.open(dataDir.path, dir.resolve(CRASH_DIR).path, config.path, workers)
            if (error == null) _appliedPerformanceMode.value = performance
            when {
                error != null -> CoreState.Failed(coreStartError(error))
                core.state() == HonkState.RECOVERY -> CoreState.Recovery
                else -> CoreState.Ready
            }
        }
        if (opened !is CoreState.Failed) resolvers()?.let { guarded("resolvers", Unit) { core.networkChanged(it) } }
        if (opened == CoreState.Ready) guarded("mode", Unit) { restoreMode() }
        if (opened != CoreState.Ready) VpnLog.warn("open: ${opened.javaClass.simpleName}")
        opened
    } catch (_: LinkageError) {
        CoreState.Failed(null, incompatible = true)
    } catch (e: CancellationException) {
        throw e
    } catch (_: IOException) {
        CoreState.Failed(null)
    }

    private suspend fun storedPerformanceMode(): Boolean = try {
        performanceMode()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        VpnLog.warn("performance mode unreadable: ${e.javaClass.simpleName}")
        false
    }

    /** [block]'s value, or [failed] when it throws: a missing library or a broken file is a failed open, not a crash. */
    private inline fun <T> guarded(name: String, failed: T, block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        VpnLog.warn("$name threw ${e.javaClass.simpleName}")
        failed
    }

    companion object {
        const val DATA_DIR = "honk"
        const val CRASH_DIR = "crash"

        /** honk's runtime threads (plan D10); performance mode takes effect at the next app start. */
        private const val WORKERS = 2
        private const val PERFORMANCE_WORKERS = 4
    }
}

/**
 * What honk finds in its data directory before each open (plan D3, D4): the APK's geo files, and `initial.dae`, which
 * honk imports as revision 1 only into an empty store and never reads again. That file is [head], the `global` block
 * with the data directory's path in place of `@DATA_DIR@`, followed by the `cn-direct` template.
 */
internal class HonkFiles(
    private val geo: GeoAssets,
    private val head: () -> String = { checkNotNull(HonkFiles::class.java.getResource(HEAD)) { "no $HEAD" }.readText() },
    private val template: () -> String = { HonkTemplates.text("cn-direct") },
) {
    /** Blocking. Returns `initial.dae`, written through a temporary file and a rename, so it is whole or absent. */
    suspend fun prepare(dataDir: File): File {
        Files.createDirectories(dataDir.toPath())
        geo.seed(dataDir)
        val config = dataDir.resolve(INITIAL)
        val temp = dataDir.resolve("$INITIAL.tmp")
        temp.writeText(head().replace("@DATA_DIR@", dataDir.path) + "\n" + template())
        Files.move(temp.toPath(), config.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        return config
    }

    private companion object {
        const val HEAD = "/dev/doona/android/honk/initial-head.dae"
        const val INITIAL = "initial.dae"
    }
}
