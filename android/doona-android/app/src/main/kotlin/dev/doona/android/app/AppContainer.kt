package dev.doona.android.app

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import dev.doona.android.data.network.ownAddresses
import dev.doona.android.data.settings.AppSettings
import dev.doona.android.data.settings.DebugCaptureStore
import dev.doona.android.data.settings.LogLevelController
import dev.doona.android.data.settings.NativeLogLevel
import dev.doona.android.engine.Engine
import dev.doona.android.engine.InstalledApps
import dev.doona.android.engine.Status
import dev.doona.android.feature.activity.ConnectRefusals
import dev.doona.android.feature.attempt
import dev.doona.android.feature.connections.AfterSwitch
import dev.doona.android.feature.connections.CloseSwitched
import dev.doona.android.feature.diagnostics.DiagStreams
import dev.doona.android.feature.localnetwork.LocalNetworkAccess
import dev.doona.android.feature.model.NodeListSettings
import dev.doona.android.feature.settings.RvLogLevel
import dev.doona.android.feature.subscriptions.SubscriptionImports
import dev.doona.android.honk.ColdSamples
import dev.doona.android.honk.HonkRuntimeMode
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeSettings
import dev.doona.android.honk.saved
import dev.doona.android.report.AppInfo
import dev.doona.android.report.AppReportExporter
import dev.doona.android.report.CrashFiles
import dev.doona.android.report.CrashOffer
import dev.doona.android.report.ExportTokens
import dev.doona.android.report.FlowEvents
import dev.doona.android.report.ReportExport
import dev.doona.android.report.ReportExporter
import dev.doona.android.report.VpnDeaths
import dev.doona.android.report.connectionOwnerUid
import dev.doona.android.report.reportDir
import dev.doona.android.vpn.GeoUpdateScheduler
import dev.doona.android.vpn.QuickTile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Process-wide objects, created once by [DoonaApplication] (manual dependency injection, ARCH D6). Activities,
 * ViewModel factories, the VPN service and the tile all take what they need from here.
 */
class AppContainer(
    val application: Application,
    createEngine: () -> Engine,
    createInstalledApps: () -> InstalledApps,
    createNativeApi: () -> NativeApi,
    private val io: CoroutineDispatcher,
) {
    private val visible = MutableStateFlow(false)
    internal val foregroundActive = visible.asStateFlow()
    private var startedActivities = 0 // Activity callbacks run on the main thread.

    internal fun activityVisible(started: Boolean) {
        startedActivities += if (started) 1 else -1
        visible.value = startedActivities > 0
    }

    /** Created once: [startEngine] builds it with the process, which opens honk. */
    val engine: Engine by lazy(createEngine)

    /** honk's native API, the one instance every page reads and writes the catalog through. */
    val nativeApi: NativeApi by lazy(createNativeApi)

    /** The apps per-app routing can name; read on demand, so nothing queries the device until that page opens. */
    val installedApps: InstalledApps by lazy(createInstalledApps)

    /** Whether the quick settings tile is added; the tile reports it, and the settings page offers the tile until it is. */
    val quickTile: QuickTile by lazy { QuickTile.create(application) }

    /** Opens honk in Standby, restores debug capture, and attaches passive diagnostics listeners. */
    internal fun startEngine() {
        engine
        logLevels.restore()
        diagStreams
    }

    /** Posts 訂閱提醒 for the life of the process ([SubscriptionReminders]). */
    internal fun startSubscriptionReminders() {
        uiScope.launch { SubscriptionReminders(application, nativeApi, AppSettings.get(application), io).keepChecking(engine.ready) }
    }

    /** Starts [quickTile] with the process, so its state is read from the store before 設定 is first opened. */
    internal fun startQuickTile() {
        quickTile
    }

    /** Outlives every screen: imports and local network prompts that a page started go on when it is left. */
    internal val uiScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }

    /** Preference writes run in [uiScope] so they survive leaving a page. */
    internal val settingsStore: AppSettingsStore by lazy { AppSettingsStore(application, AppSettings.get(application), quickTile, uiScope, engine.appliedPerformanceMode) }

    /** What node, group and mode switches tell, so the connections they leave on the old route close. */
    internal val afterSwitch: AfterSwitch by lazy { CloseSwitched(nativeApi, AppSettings.get(application).closeOnSwitch, uiScope, io) }

    /** Keeps the mode the user chose, for honk's next start and configuration. A failed write keeps the one before. */
    internal val saveMode: (HonkRuntimeMode) -> Unit = { mode ->
        uiScope.launch { mode.saved()?.let { saved -> attempt { AppSettings.get(application).setRouteMode(saved) } } }
    }

    /** honk's GeoIP/GeoSite data and runtime settings, which 設定 and 日誌等級 read and set. */
    internal val nativeSettings: NativeSettings by lazy { NativeSettings(nativeApi, onGeoScheduleChanged = { geoUpdates.reschedule() }) }
    private val geoUpdates by lazy { GeoUpdateScheduler(nativeSettings) }

    internal fun scheduleGeoUpdates(status: StateFlow<Status>) {
        uiScope.launch(io) { geoUpdates.follow(status) }
    }

    internal val logLevels: LogLevelController by lazy {
        LogLevelController(NativeLogLevel(nativeSettings, io), uiScope, debugCaptures, clock = SystemClock::elapsedRealtime)
    }

    /** 除錯's saved end in [AppSettings], looked up at each read and write: the process builds [logLevels] at its start. */
    private val debugCaptures = object : DebugCaptureStore {
        override suspend fun debugUntil() = AppSettings.get(application).debugUntil()

        override suspend fun setDebugUntil(wallMs: Long?) = AppSettings.get(application).setDebugUntil(wallMs)

        override suspend fun level() = AppSettings.get(application).level()

        override suspend fun setLevel(level: RvLogLevel?) = AppSettings.get(application).setLevel(level)
    }

    /** 日誌檢視's and 事件's streams: leaving the page keeps what it read; 事件 keeps a passive socket-error stream only while the tunnel runs without local-network permission, 日誌檢視 when back within honk's minute. */
    private val diagStreamsLazy = lazy { DiagStreams(nativeApi, uiScope, logLevels.level, engine.status, localNetwork) }
    internal val diagStreams: DiagStreams by diagStreamsLazy

    /** Releases idle probe caches and hidden diagnostic ring buffers without disturbing debug capture. */
    internal fun trimMemory() {
        ColdSamples.clearIfIdle()
        if (diagStreamsLazy.isInitialized()) diagStreams.trimHidden()
    }

    /** What the user refused on the way to connecting, which [MainActivity] sets, and a VPN the system stopped; 活動 shows them. */
    val connectRefusals = ConnectRefusals(VpnDeaths.bySystem)

    /** The local network permission, asked for only when something on the local network failed (ARCH D26). */
    val localNetwork: LocalNetworkAccess by lazy { LocalNetworkAccess(::localNetworkGranted) }

    /** The subscription import in flight, above every screen that can start one: a slow fetch survives leaving the page. */
    internal val imports: SubscriptionImports by lazy { SubscriptionImports(nativeApi, localNetwork, uiScope, io) { AppSettings.get(application).subscriptionInterval.first() } }

    /**
     * The crash files of the core and the app: the core's `crash/` directory under the data directory it is given. The
     * directories are found on first use, off the main thread: asking for one makes it.
     */
    val crashFiles: CrashFiles by lazy { CrashFiles({ File(application.noBackupFilesDir, "crash") }) }

    /** The report offered after a crash, once per crash; the number it last offered is kept beside the crash files. */
    val crashOffer: CrashOffer by lazy { CrashOffer(crashFiles) { File(application.noBackupFilesDir, "crash-offered") } }

    private val flowEvents by lazy {
        val connectivity = checkNotNull(application.getSystemService(ConnectivityManager::class.java))
        val lookup = connectivity::getConnectionOwnerUid
        FlowEvents(
            nativeApi,
            Dispatchers.IO,
            { protocol, local, remote -> connectionOwnerUid(protocol, local, remote, lookup) },
            application.packageManager::getPackagesForUid,
        )
    }

    internal fun startFlowCapture() {
        uiScope.launch { flowEvents.followCapture(logLevels) }
    }

    /**
     * The diagnostic report export, process-wide. The exports a share sheet may still call back for are kept beside the
     * crash files, so a pick reaches them after a restart.
     */
    val reports: ReportExport by lazy {
        val tokens = ExportTokens { File(application.noBackupFilesDir, "report-exports.json") }
        ReportExport(
            engine,
            nativeApi,
            crashFiles,
            crashOffer,
            { reportDir(application) },
            tokens,
            { AppInfo.of(application) },
            uiScope,
            io,
            logLevels,
            ownAddresses = { ownAddresses(application) },
            flowEvents = flowEvents,
        )
    }

    /** The diagnostic report for a page to export and share, and the crash offer; no UI of its own. */
    val reportExporter: ReportExporter by lazy { AppReportExporter(application, reports, Dispatchers.IO) }

    private val launched = AtomicBoolean(false)

    /**
     * Looks for a crash to offer the report for, until a look in this process could read the crash files: one that could
     * not leaves it to the next call. Once per process, also removes what earlier runs left, parts of crash files and old
     * report zips, and sends again the clears of picks that did not succeed; not again for an activity created later,
     * whose share sheet may hold a zip. Reads the disk on another thread, the job returned.
     */
    fun checkCrashes(): Job {
        val first = launched.compareAndSet(false, true)
        return uiScope.launch(Dispatchers.IO) {
            crashOffer.check()
            if (first) {
                crashFiles.sweep()
                reports.sweep()
            }
        }
    }

    /** Below Android 17 no permission guards the local network. */
    private fun localNetworkGranted(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.CINNAMON_BUN ||
        application.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
}

/** [AppContainer.nativeApi] for a page: the one instance, from the application. */
@Composable
internal fun nativeApi(): NativeApi = (LocalContext.current.applicationContext as DoonaApplication).container.nativeApi

/** [AppContainer.afterSwitch] for a page. */
@Composable
internal fun afterSwitch(): AfterSwitch = (LocalContext.current.applicationContext as DoonaApplication).container.afterSwitch

/** [AppContainer.saveMode] for a page. */
@Composable
internal fun saveMode(): (HonkRuntimeMode) -> Unit = (LocalContext.current.applicationContext as DoonaApplication).container.saveMode

/** Where the node lists' 排序 and 隱藏測試失敗的節點 are kept. */
@Composable
internal fun nodeListSettings(): NodeListSettings = AppSettings.get(LocalContext.current)

/** [AppContainer.localNetwork] for a page. */
@Composable
internal fun localNetwork(): LocalNetworkAccess = (LocalContext.current.applicationContext as DoonaApplication).container.localNetwork

/** [AppContainer.diagStreams] for 日誌檢視 and 事件. */
@Composable
internal fun diagStreams(): DiagStreams = (LocalContext.current.applicationContext as DoonaApplication).container.diagStreams
