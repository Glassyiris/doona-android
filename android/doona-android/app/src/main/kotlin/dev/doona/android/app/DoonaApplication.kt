package dev.doona.android.app

import android.app.Application
import android.content.ComponentCallbacks2
import dev.doona.android.data.apps.PackageInstalledApps
import dev.doona.android.data.settings.AppSettings
import dev.doona.android.engine.Engine
import dev.doona.android.engine.InstalledApps
import dev.doona.android.feature.settings.RvLogLevel
import dev.doona.android.honk.NativeApi
import dev.doona.android.report.AppEvents
import dev.doona.android.report.AppInfo
import dev.doona.android.report.CrashCapture
import dev.doona.android.vpn.NativeCore
import dev.doona.android.vpn.ServiceEngine
import dev.doona.android.vpn.VpnNotifications
import dev.doona.android.vpn.active
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.io.File

open class DoonaApplication : Application() {
    internal open val io: CoroutineDispatcher get() = Dispatchers.IO

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this, ::createEngine, ::createInstalledApps, ::createNativeApi, io)
        // First, so a crash anywhere later in the process leaves its file for the report.
        CrashCapture.install(container.crashFiles, AppInfo.of(this).crashVersion)
        AppEvents.install { File(noBackupFilesDir, "app-events.tsv") }
        container.startEngine()
        // Before any service of this process runs: a process killed with the VPN up cleaned nothing up.
        VpnNotifications(this).afterProcessStart({ AppSettings.get(this) }) { !container.engine.status.value.active }
        container.startFlowCapture()
        container.startQuickTile()
        startSubscriptionReminders()
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN && ::container.isInitialized) container.trimMemory()
    }

    @Suppress("DEPRECATION")
    override fun onLowMemory() {
        super.onLowMemory()
        if (::container.isInitialized) container.trimMemory()
    }

    /** Off in JVM tests, whose honk has fixed end dates that the real clock reaches. */
    protected open fun startSubscriptionReminders() = container.startSubscriptionReminders()

    /** The service-backed engine; JVM tests run the app with a fake one instead. */
    protected open fun createEngine(): Engine = ServiceEngine.create(
        this,
        api = { NativeCore },
        foreground = container.foregroundActive,
        endDebugCapture = { container.logLevels.endCapture() },
        expireDebugCapture = { container.logLevels.expireIfDue() },
        debugCaptureActive = { container.logLevels.level.value == RvLogLevel.Debug },
        onRecovered = { container.logLevels.restore() },
    ).also { container.scheduleGeoUpdates(it.status) }

    protected open fun createInstalledApps(): InstalledApps = PackageInstalledApps(this)

    /** The core's JNI entry, which JVM tests have no library for: a test that reaches it overrides this with a fake. */
    protected open fun createNativeApi(): NativeApi = (container.engine as ServiceEngine).openedApi
}
