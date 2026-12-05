package dev.doona.android.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.os.Process
import android.os.SystemClock
import dev.doona.android.data.network.followUnderlyingNetwork
import dev.doona.android.data.network.networkState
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException

class ServiceEngine internal constructor(
    private val core: EmbeddedCore,
    private val opener: CoreOpener,
    internal val controller: TunnelController,
    private val perAppSettings: PerAppSettings,
    override val network: StateFlow<NetworkState>,
    private val startService: (Long) -> Boolean,
    private val io: CoroutineDispatcher,
    private val scope: CoroutineScope,
    private val foreground: StateFlow<Boolean>,
    private val perAppRetryMs: Long = 5_000,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) : Engine {
    private val _ready = MutableStateFlow(false)
    override val ready = _ready.asStateFlow()
    override val status get() = controller.status
    private val _traffic = MutableStateFlow(Traffic())
    override val traffic = _traffic.asStateFlow()
    private val _settings = MutableStateFlow(Settings())
    override val settings = _settings.asStateFlow()
    private val _perAppLoaded = MutableStateFlow(false)
    override val perAppLoaded = _perAppLoaded.asStateFlow()
    override val warning = MutableStateFlow<ErrorCode?>(null).asStateFlow()
    private val perAppEdits = Mutex()
    private val runtime = NativeRuntime(core)
    internal val configRestore = ConfigRestore({ opener.state.value }, NativeRevisions(OpenedNativeApi(opener, core)), io)

    internal fun launch(lane: CoroutineDispatcher, connectivity: ConnectivityManager? = null) {
        scope.launch(lane) { controller.run() }
        scope.launch(io) {
            opener.ensureOpen()
            opener.state.collect { state ->
                _ready.value = state == CoreOpenState.Live
                if (state is CoreOpenState.Failed) controller.unavailable(if (state.incompatible) FailureReason.IncompatibleCore else FailureReason.StartFailed)
            }
        }
        if (connectivity != null) scope.launch(start = CoroutineStart.UNDISPATCHED) { connectivity.followUnderlyingNetwork(controller::networkChanged) }
        scope.launch { followPerApp() }
        scope.launch(io) { sampleTraffic() }
    }

    private suspend fun sampleTraffic() {
        controller.session.collectLatest { session ->
            if (session.status !is Status.Running) {
                _traffic.value = Traffic()
                return@collectLatest
            }
            var lastUsageAtMs = clock()
            foreground.collectLatest { visible ->
                while (true) {
                    val untilUsage = USAGE_MS - (clock() - lastUsageAtMs)
                    delay(if (visible) minOf(1_000L, untilUsage) else untilUsage)
                    if (controller.session.value != session) break
                    val now = clock()
                    val due = now - lastUsageAtMs >= USAGE_MS
                    if (due) lastUsageAtMs = now
                    sample(session, due, !visible || _traffic.subscriptionCount.value > 0)
                }
            }
        }
    }

    private fun sample(session: Session, usage: Boolean, readRates: Boolean) {
        try {
            core.sampleTraffic(usage)
            if (readRates) {
                val sample = runtime.traffic()
                val rates = Traffic(sample.upRate.bytes(), sample.downRate.bytes(), sample.upTotal.bytes(), sample.downTotal.bytes())
                if (controller.session.value == session) _traffic.value = rates
            }
        } catch (_: Exception) {
            VpnLog.warn("traffic sample unavailable")
        } catch (_: LinkageError) {
            opener.disable()
            controller.coreStopped(session, FailureReason.IncompatibleCore)
        }
    }

    private fun ULong?.bytes(): Long = this?.coerceAtMost(Long.MAX_VALUE.toULong())?.toLong() ?: 0

    private suspend fun followPerApp() {
        perAppSettings.perApp.retryWhen { _, _ ->
            _perAppLoaded.value = true
            delay(perAppRetryMs)
            true
        }.collect { policy ->
            _settings.update { it.copy(perApp = policy) }
            _perAppLoaded.value = true
        }
    }

    override fun connect() {
        val generation = controller.requestStart() ?: return
        var sent = false
        try {
            sent = startService(generation)
        } finally {
            if (!sent) controller.abandon(generation)
        }
    }

    override fun disconnect() = controller.stop()

    override suspend fun setPerApp(perApp: PerApp): Result<Unit> = scope.async { savePerApp(perApp) }.await()

    private suspend fun savePerApp(perApp: PerApp): Result<Unit> {
        val rebuild = try {
            perAppEdits.withLock {
                val saved = perAppSettings.update { perApp }
                _settings.update { it.copy(perApp = saved) }
                _perAppLoaded.value = true
                controller.rebuild()
            }
        } catch (_: IOException) {
            return Result.failure(EngineException(ErrorCode.Internal))
        } ?: return Result.success(Unit)
        val settled = controller.session.first { it.generation != rebuild || it.status != Status.Starting }
        val failure = settled.status as? Status.Failed
        return if (settled.generation == rebuild && failure != null) Result.failure(RebuildFailedException(failure.reason, failure.code)) else Result.success(Unit)
    }

    companion object {
        private const val USAGE_MS = 60_000L

        internal fun create(context: Context, core: EmbeddedCore, opener: CoreOpener, foreground: StateFlow<Boolean>, endDebugCapture: () -> Unit, expireDebugCapture: () -> Job?): ServiceEngine {
            val app = context.applicationContext
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val perApp = PerAppSettings.create(app)
            val controller = TunnelController(core, opener, { perApp.perApp.first() }, scope, { Process.killProcess(Process.myPid()) }, endDebugCapture, expireDebugCapture)
            return ServiceEngine(core, opener, controller, perApp, networkState(app, scope).state, { DoonaVpnService.start(app, it) }, Dispatchers.IO, scope, foreground).also {
                it.launch(Dispatchers.IO.limitedParallelism(1), app.getSystemService(ConnectivityManager::class.java))
            }
        }
    }
}
