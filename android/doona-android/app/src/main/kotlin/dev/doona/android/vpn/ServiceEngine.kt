package dev.doona.android.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.os.Process
import dev.doona.android.data.geo.GeoAssets
import dev.doona.android.data.network.followBootstrapDns
import dev.doona.android.data.network.networkState
import dev.doona.android.data.settings.AppSettings
import dev.doona.android.data.settings.PerAppSettings
import dev.doona.android.engine.Engine
import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import dev.doona.android.engine.FailureReason
import dev.doona.android.engine.NetworkState
import dev.doona.android.engine.PerApp
import dev.doona.android.engine.RebuildFailedException
import dev.doona.android.engine.Settings
import dev.doona.android.engine.Status
import dev.doona.android.engine.Traffic
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeRevisions
import dev.doona.android.honk.NativeRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * The process-wide [Engine] behind the UI, the tile and the notification (ARCH D2). The tunnel status is the
 * [TunnelController]'s; honk opens at app start (plan D2), and its state is read every 5 s while running (health) and
 * its rates every second while running and someone collects [traffic].
 */
class ServiceEngine internal constructor(
    private val core: HonkCore,
    private val opener: CoreOpener,
    internal val controller: TunnelController,
    private val perAppSettings: PerAppSettings,
    override val network: StateFlow<NetworkState>,
    /** Starts the service with the generation of a requested start; false when the system finds no service to start. */
    private val startService: (Long) -> Boolean,
    /** honk's native API; asked for on IO only, as its first use loads the library. */
    private val api: () -> NativeApi,
    /** Shows 設定無法使用 for honk opened in recovery; true offers the restore. */
    private val notifyRecovery: (restorable: Boolean) -> Unit,
    private val io: CoroutineDispatcher,
    /** Owns the engine's own work: polling, and restores the user started. */
    private val scope: CoroutineScope,
    /** The pause before the settings read a per-app policy again after a read failed. */
    private val perAppRetryMs: Long = PER_APP_RETRY_MS,
    private val healthIntervalMs: Long = HEALTH_INTERVAL_MS,
) : Engine {
    private val _ready = MutableStateFlow(false)
    override val ready: StateFlow<Boolean> = _ready.asStateFlow()
    override val status: StateFlow<Status> get() = controller.status

    private val _traffic = MutableStateFlow<Traffic?>(null)
    override val traffic: StateFlow<Traffic?> = _traffic.asStateFlow()
    private val _settings = MutableStateFlow(Settings())
    private val perAppEdits = Mutex()
    override val settings: StateFlow<Settings> = _settings.asStateFlow()
    private val _perAppLoaded = MutableStateFlow(false)
    override val perAppLoaded: StateFlow<Boolean> = _perAppLoaded.asStateFlow()

    internal fun updateLockdown(enabled: Boolean) {
        _settings.update { if (it.lockdownEnabled == enabled) it else it.copy(lockdownEnabled = enabled) }
    }

    /** [lane] is the controller's single thread. */
    internal fun launch(lane: CoroutineDispatcher, connectivity: ConnectivityManager? = null) {
        scope.launch(lane) { controller.run() }
        scope.launch { open() }
        if (connectivity != null) {
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                connectivity.followBootstrapDns(controller::refreshBootstrapDns)
            }
        }
        scope.launch { followPerApp() }
        scope.launch { checkHealth() }
        scope.launch { sampleTraffic() }
    }

    /** Opens honk. One that cannot open is shown failed, so the UI does not wait for it; one in recovery says so. */
    private suspend fun open() {
        when (opener.open()) {
            CoreState.Ready -> Unit
            CoreState.Recovery -> notifyRecovery(restorable())
            is CoreState.Failed -> controller.unavailable(FailureReason.StartFailed)
        }
        _ready.value = true
    }

    /**
     * An unreadable policy fails each start on its own. Here the settings keep the policy shown last and read the file
     * again after a pause, so they follow it once it can be read, as after the save that repairs it.
     */
    private suspend fun followPerApp() {
        var failing = false
        perAppSettings.perApp
            .retryWhen { e, _ ->
                if (!failing) VpnLog.warn("per-app policy unreadable: ${e.javaClass.simpleName}")
                failing = true
                // An answer all the same: nothing readable is stored, so a save is what repairs the file.
                _perAppLoaded.value = true
                delay(perAppRetryMs)
                true
            }
            .collect { perApp ->
                failing = false
                _settings.update { it.copy(perApp = perApp) }
                _perAppLoaded.value = true
            }
    }

    override fun connect() {
        val generation = controller.requestStart() ?: return
        var sent = false
        try {
            sent = startService(generation)
        } finally {
            // The system refused the foreground service or found none, so nothing will take this start.
            if (!sent) {
                controller.abandon(generation)
                VpnLog.action("start", "dispatch", "failed", FailureReason.StartFailed.name)
            }
        }
    }

    override fun disconnect() = controller.stop()

    override suspend fun setPerApp(perApp: PerApp): Result<Unit> =
        // Stored, shown and rebuilt as one unit in the engine's scope: a caller that leaves the page cannot split them.
        scope.async { savePerApp(perApp) }.await()

    /** Whether honk holds a revision older than the active one to go back to; a failed read offers none. */
    internal suspend fun restorable(): Boolean = withContext(io) {
        try {
            NativeRevisions(api()).revisions().previous != null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            VpnLog.warn("revisions unreadable: ${e.javaClass.simpleName}")
            false
        }
    }

    /**
     * 還原上一版, from the notification's action only: activates the previous revision and reads honk's state again. The
     * session [failed] reconnects only while it is still the latest and failed, so a VPN the user had off, or stopped
     * since, stays off; 0 names no session.
     */
    internal fun restorePrevious(failed: Long) {
        scope.launch {
            val restored = try {
                withContext(io) { NativeRevisions(api()).restorePrevious() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                VpnLog.warn("restore failed: ${e.javaClass.simpleName}")
                false
            }
            VpnLog.action("restore", "complete", if (restored) "ok" else "failed", if (restored) "ok" else ErrorCode.Internal.name)
            if (!restored) return@launch
            opener.refresh()
            val session = controller.session.value
            if (failed != 0L && session.generation == failed && session.status is Status.Failed) connect()
        }
    }

    private suspend fun savePerApp(perApp: PerApp): Result<Unit> {
        val rebuild = try {
            // One save and its publication at a time, so an older save cannot show its policy after a newer one.
            perAppEdits.withLock {
                val saved = perAppSettings.update { perApp }
                // Shown at once: after a failed read the collector reads the file again only after a pause.
                _settings.update { it.copy(perApp = saved) }
                _perAppLoaded.value = true
            }
            controller.rebuild()
        } catch (e: IOException) {
            VpnLog.warn("setPerApp threw ${e.javaClass.simpleName}")
            return Result.failure(EngineException(ErrorCode.Internal))
        }
        return if (rebuild == null) Result.success(Unit) else awaitRebuilt(rebuild)
    }

    /** The outcome of the rebuild [generation]; a newer command that replaced it, such as a stop, is not its failure. */
    private suspend fun awaitRebuilt(generation: Long): Result<Unit> {
        val settled = controller.session.first { it.generation != generation || it.status != Status.Starting }
        val failed = settled.status as? Status.Failed
        return if (settled.generation == generation && failed != null) Result.failure(RebuildFailedException(failed.reason, failed.code)) else Result.success(Unit)
    }

    /** Runs whatever the screen does, so a data path that dies with the screen off is noticed (ARCH D10). */
    private suspend fun checkHealth() {
        controller.session.collectLatest { session ->
            if (session.status !is Status.Running) return@collectLatest
            while (true) {
                delay(healthIntervalMs)
                if (readState() == HonkState.FAILED) {
                    VpnLog.warn("health check: data path down")
                    controller.coreStopped(session)
                    return@collectLatest
                }
            }
        }
    }

    /** honk's state, or null when it could not be read. */
    private suspend fun readState(): String? = withContext(io) {
        try {
            core.state()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            VpnLog.warn("state threw ${e.javaClass.simpleName}")
            null
        } catch (e: LinkageError) {
            VpnLog.warn("state threw ${e.javaClass.simpleName}")
            null
        }
    }

    private suspend fun sampleTraffic() {
        combine(controller.status, _traffic.subscriptionCount) { status, watchers -> (status is Status.Running) to (watchers > 0) }
            .distinctUntilChanged()
            .collectLatest { (running, watched) ->
                when {
                    !running -> _traffic.value = null
                    watched -> sampleRates()
                }
            }
    }

    /** honk's `/runtime` rates, as 活動 reads them; a read that fails or has no rates shows none. */
    private suspend fun sampleRates() {
        while (true) {
            _traffic.value = withContext(io) {
                try {
                    val now = NativeRuntime(api()).traffic()
                    val up = now.upRate
                    val down = now.downRate
                    if (up != null && down != null) Traffic(up.toLong(), down.toLong()) else null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
            }
            delay(SAMPLE_INTERVAL_MS)
        }
    }

    companion object {
        private const val HEALTH_INTERVAL_MS = 5_000L
        private const val SAMPLE_INTERVAL_MS = 1_000L
        private const val PER_APP_RETRY_MS = 5_000L

        /** The process-wide engine. The app opens honk through it at start; the core library loads later, on IO. */
        fun create(context: Context, api: () -> NativeApi, endDebugCapture: () -> Unit, expireDebugCapture: () -> Job?): ServiceEngine {
            val app = context.applicationContext
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val core = DeferredCore { NativeCore }
            // noBackupFilesDir keeps honk's store, which holds subscription URLs with tokens, out of every backup. Asking
            // for it makes it, which is disk work: the opener asks on IO.
            val settings = AppSettings.get(app)
            val opener = CoreOpener(core, { app.noBackupFilesDir }, Dispatchers.IO, HonkFiles(GeoAssets(app))) { settings.performanceMode.first() }
            val perApp = PerAppSettings.create(app)
            val controller = TunnelController(
                core = core,
                opener = opener,
                perApp = { perApp.perApp.first() },
                scope = scope,
                killProcess = { Process.killProcess(Process.myPid()) },
                endDebugCapture = endDebugCapture,
                expireDebugCapture = expireDebugCapture,
            )
            val engine = ServiceEngine(
                core,
                opener,
                controller,
                perApp,
                networkState(app, scope).state,
                { DoonaVpnService.start(app, it) },
                api,
                { restorable -> VpnNotifications(app).showRecovery(restorable) },
                Dispatchers.IO,
                scope,
            )
            engine.launch(Dispatchers.IO.limitedParallelism(1), app.getSystemService(ConnectivityManager::class.java))
            return engine
        }
    }
}
