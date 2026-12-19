package dev.doona.android.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.Process
import android.os.SystemClock
import dev.doona.android.data.geo.GeoAssets
import dev.doona.android.data.network.activeBootstrapDns
import dev.doona.android.data.network.followBootstrapDns
import dev.doona.android.data.network.networkState
import dev.doona.android.data.settings.AppSettings
import dev.doona.android.data.settings.PerAppSettings
import dev.doona.android.engine.AppPolicy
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
import dev.doona.android.honk.RestoreOffer
import dev.doona.android.honk.RestoreOutcome
import dev.doona.android.honk.restoreMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * The process-wide [Engine] behind the UI, the tile and the notification (ARCH D2). The tunnel status is the
 * [TunnelController]'s; honk opens at app start and the controller observes each capture’s failure epoch. Only a running session
 * samples traffic, each second in the foreground or once per minute in the background.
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
    /** The notifications the engine posts itself, made for each post so that they follow the app's language. */
    private val notices: () -> EngineNotices,
    private val io: CoroutineDispatcher,
    /** Owns the engine's own work: polling, and restores the user started, one at a time. */
    private val scope: CoroutineScope,
    /** The pause before the settings read a per-app policy again after a read failed. */
    private val perAppRetryMs: Long = PER_APP_RETRY_MS,
    private val foreground: StateFlow<Boolean>,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val hasConsent: () -> Boolean,
    private val debugCaptureActive: () -> Boolean = { false },
) : Engine {
    internal val openedApi = OpenedNativeApi(opener, api)
    private val _ready = MutableStateFlow(false)
    override val ready: StateFlow<Boolean> = _ready.asStateFlow()
    override val appliedPerformanceMode = opener.appliedPerformanceMode
    override val status: StateFlow<Status> get() = controller.status

    private val _traffic = MutableStateFlow<Traffic?>(null)
    override val traffic: StateFlow<Traffic?> = _traffic.asStateFlow()
    private val _settings = MutableStateFlow(Settings())
    private val perAppEdits = Mutex()
    override val settings: StateFlow<Settings> = _settings.asStateFlow()
    private val _perAppLoaded = MutableStateFlow(false)
    override val perAppLoaded: StateFlow<Boolean> = _perAppLoaded.asStateFlow()
    private val restores = Mutex()

    /** [lane] is the controller's single thread. */
    internal fun launch(lane: CoroutineDispatcher, connectivity: ConnectivityManager? = null) {
        scope.launch(lane) { controller.run() }
        scope.launch { open() }
        if (connectivity != null) {
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                connectivity.followBootstrapDns(controller.networkEpoch, controller::refreshBootstrapDns)
            }
        }
        scope.launch { followPerApp() }
        scope.launch(io) { sampleTraffic() }
    }

    /**
     * Opens honk. One that cannot open is shown failed, so the UI does not wait for it; one in recovery says so and stays
     * not ready until a restore takes it out.
     */
    private suspend fun open() {
        val state = opener.open()
        when (state) {
            CoreState.Ready -> Unit
            CoreState.Recovery -> notices().showRecovery(restoreOffer())
            is CoreState.Failed -> Unit
        }
        opener.state.collect { opened ->
            _ready.value = opened == CoreState.Ready
            if (opened is CoreState.Failed) controller.unavailable(opened)
        }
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

    /** Reuses the foreground service during a held failure; dispatches only when a new start needs one. */
    override fun connect() {
        dispatch(controller.requestStart() ?: return)
    }

    override fun retryHeld(expected: Status.Failed) {
        controller.retryHeld(expected)
    }

    /** Sends the start [generation] to the service; a start the system refused or found no service for ends. */
    private fun dispatch(generation: Long) {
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

    internal suspend fun rebuildForInstalledPackage(name: String) {
        val perApp = try {
            perAppSettings.perApp.first()
        } catch (e: IOException) {
            VpnLog.warn("package added: per-app policy unreadable (${e.javaClass.simpleName})")
            return
        }
        if (perApp.policy != AppPolicy.All && name in perApp.packages) controller.rebuildForReinstall()
    }

    override suspend fun setPerApp(perApp: PerApp): Result<Unit> =
        // Stored, shown and rebuilt as one unit in the engine's scope: a caller that leaves the page cannot split them.
        scope.async { savePerApp(perApp) }.await()

    /** The restore to offer when honk holds a revision older than the active one; a failed read offers none. */
    internal suspend fun restoreOffer(): RestoreOffer? = withContext(io) {
        try {
            NativeRevisions(openedApi).restoreOffer()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            VpnLog.warn("revisions unreadable: ${e.javaClass.simpleName}")
            null
        }
    }

    /**
     * 還原上一版, from the notification's action only, once honk has opened: goes back as [offer] says, then reads
     * honk's state again and starts again the user's start [request] honk refused while it is still the last one asked
     * for (0 names none). A restore whose head moved since the offer only takes the notification away, as one that ran.
     */
    internal fun restore(offer: RestoreOffer, request: Long) {
        scope.launch {
            restores.withLock {
                if (opener.await() is CoreState.Failed) return@launch
                val outcome = try {
                    withContext(io) { NativeRevisions(openedApi).restore(offer) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    VpnLog.warn("restore failed: ${e.javaClass.simpleName}")
                    null
                }
                when (outcome) {
                    RestoreOutcome.Restored -> VpnLog.action("restore", "complete", "ok", "ok")
                    RestoreOutcome.Moved -> VpnLog.action("restore", "complete", "superseded", "ok")
                    RestoreOutcome.Refused, null -> VpnLog.action("restore", "complete", "failed", ErrorCode.Internal.name)
                }
                if (outcome == RestoreOutcome.Restored || outcome == RestoreOutcome.Moved) notices().dismissUnusable()
                if (outcome != RestoreOutcome.Restored) return@launch
                refreshReady()
                reconnect(request)
            }
        }
    }

    override fun revisionActivated() {
        scope.launch { refreshReady() }
    }

    private suspend fun refreshReady() {
        opener.refresh()
    }

    /** Reuses a held session, or dispatches a fresh start if the restored session had ended. */
    private fun reconnect(request: Long) {
        val generation = controller.restartAfterRestore(request) ?: return
        try {
            if (hasConsent()) {
                dispatch(generation)
            } else {
                controller.abandon(generation)
                notices().showStartRefused()
            }
        } catch (e: RuntimeException) {
            VpnLog.warn("restart after restore threw ${e.javaClass.simpleName}")
            notices().showStartRefused()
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

    /** Waits for the last rebuild of the same request; stopping or starting a new session is not a rebuild failure. */
    private suspend fun awaitRebuilt(generation: Long): Result<Unit> {
        val settled = controller.session.first { it.generation >= generation && (it.status != Status.Starting || it.request > generation) }
        if (settled.request == 0L || settled.request > generation) return Result.success(Unit)
        val failure = settled.status as? Status.Failed ?: (settled.status as? Status.Running)?.rebuildFailure
        return failure?.let { Result.failure(RebuildFailedException(it)) } ?: Result.success(Unit)
    }

    /** Whether a new flow needs Android's owner-UID lookup: foreground UI, Debug capture, or per-app routing. */
    internal fun needsOwnerLookup(): Boolean =
        foreground.value || debugCaptureActive() || settings.value.perApp.policy != AppPolicy.All

    private suspend fun sampleTraffic() {
        controller.session.collectLatest { session ->
            if (session.status !is Status.Running) {
                _traffic.value = null
                return@collectLatest
            }
            var lastUsageAtMs = clock()
            combine(foreground, _traffic.subscriptionCount.map { it > 0 }) { visible, observed -> visible to observed }
                .distinctUntilChanged()
                .collectLatest { (visible, observed) ->
                    // honk keeps usage only as of its last usage sample; foreground samples usage every 5 s, background every 60 s.
                    val usageEvery = if (visible) FOREGROUND_USAGE_MS else BACKGROUND_USAGE_MS
                    while (true) {
                        val remaining = (usageEvery - (clock() - lastUsageAtMs)).coerceAtLeast(0L)
                        delay(if (visible || observed) minOf(SAMPLE_INTERVAL_MS, remaining) else remaining)
                        if (session != controller.session.value) break
                        val now = clock()
                        val due = now - lastUsageAtMs >= usageEvery
                        if (due) lastUsageAtMs = now
                        sample(session, due, observed)
                    }
                }
        }
    }

    private fun sample(session: Session, usage: Boolean, readRates: Boolean) {
        try {
            core.sampleTraffic(usage)
            if (readRates) {
                val now = NativeRuntime(openedApi).traffic()
                val up = now.upRate
                val down = now.downRate
                if (session == controller.session.value) _traffic.value = if (up != null && down != null) Traffic(up.toLong(), down.toLong()) else null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (session == controller.session.value) _traffic.value = null
        } catch (_: LinkageError) {
            opener.disable()
            controller.coreStopped(session, FailureReason.IncompatibleCore)
        }
    }

    companion object {
        private const val BACKGROUND_USAGE_MS = 60_000L
        private const val FOREGROUND_USAGE_MS = 5_000L
        private const val SAMPLE_INTERVAL_MS = 1_000L
        private const val PER_APP_RETRY_MS = 5_000L

        /** The process-wide engine. The app opens honk through it at start; the core library loads later, on IO. */
        fun create(context: Context, api: () -> NativeApi, foreground: StateFlow<Boolean>, endDebugCapture: () -> Unit, expireDebugCapture: () -> Job?, debugCaptureActive: () -> Boolean = { false }, onRecovered: () -> Unit = {}): ServiceEngine {
            val app = context.applicationContext
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val core = DeferredCore { NativeCore }
            // noBackupFilesDir keeps honk's store, which holds subscription URLs with tokens, out of every backup. Asking
            // for it makes it, which is disk work: the opener asks on IO.
            val settings = AppSettings.get(app)
            val opener = CoreOpener(
                core,
                { app.noBackupFilesDir },
                Dispatchers.IO,
                HonkFiles(GeoAssets(app)),
                performanceMode = { settings.performanceMode.first() },
                // The raw API: the opened one waits for this open.
                restoreMode = { settings.routeMode()?.let { api().restoreMode(it) } },
                resolvers = { app.getSystemService(ConnectivityManager::class.java).activeBootstrapDns().servers.joinToString(",").ifEmpty { null } },
                onRecovered = onRecovered,
            )
            val perApp = PerAppSettings.create(app)
            val controller = TunnelController(
                core = core,
                opener = opener,
                perApp = { perApp.perApp.first() },
                scope = scope,
                killProcess = { Process.killProcess(Process.myPid()) },
                endDebugCapture = endDebugCapture,
                expireDebugCapture = expireDebugCapture,
                ipv6Off = { settings.ipv6Off.first() },
            )
            // A new IPv6 choice rebuilds a running or held tunnel, as a new per-app policy does.
            scope.launch { settings.ipv6Off.changesAfterRetry(PER_APP_RETRY_MS).collect { controller.rebuild() } }
            val engine = ServiceEngine(
                core,
                opener,
                controller,
                perApp,
                networkState(app, scope).state,
                { DoonaVpnService.start(app, it) },
                api,
                { VpnNotifications(app) },
                Dispatchers.IO,
                scope,
                foreground = foreground,
                hasConsent = { VpnService.prepare(app) == null },
                debugCaptureActive = debugCaptureActive,
            )
            engine.launch(Dispatchers.IO.limitedParallelism(1), app.getSystemService(ConnectivityManager::class.java))
            return engine
        }
    }
}

internal fun Flow<Boolean>.changesAfterRetry(delayMs: Long): Flow<Boolean> = retryWhen { cause, _ ->
    if (cause !is IOException) return@retryWhen false
    delay(delayMs)
    true
}.distinctUntilChanged().drop(1)
