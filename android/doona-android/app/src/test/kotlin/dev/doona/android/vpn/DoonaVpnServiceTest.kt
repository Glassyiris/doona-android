package dev.doona.android.vpn

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import android.net.RouteInfo
import android.net.VpnService
import android.os.Looper
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.R
import dev.doona.android.app.DoonaTestApplication
import dev.doona.android.data.settings.AppSettings
import dev.doona.android.data.settings.PerAppSettings
import dev.doona.android.engine.AppPolicy
import dev.doona.android.engine.FailureReason
import dev.doona.android.engine.NetworkState
import dev.doona.android.engine.PerApp
import dev.doona.android.engine.Status
import dev.doona.android.honk.FakeHonk
import dev.doona.android.honk.HonkFixtures
import dev.doona.android.honk.NativeResponse
import dev.doona.android.testing.runBlockingWithMainLooper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowNetworkInfo
import org.robolectric.shadows.ShadowVpnService
import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.CountDownLatch

@RunWith(AndroidJUnit4::class)
@Config(application = DoonaVpnServiceTest.LifecycleApplication::class, shadows = [DoonaVpnServiceTest.VpnPolicy::class, DoonaVpnServiceTest.VpnBuilder::class])
class DoonaVpnServiceTest {
    @Before
    fun grantVpnConsent() = ShadowVpnService.setPrepareResult(null)

    @After
    fun stopEngine() {
        val app = ApplicationProvider.getApplicationContext<LifecycleApplication>()
        runBlocking { app.scope.coroutineContext.job.cancelAndJoin() }
    }

    @Test
    fun theTunRoutesThePublicSpaceOnly() {
        val service = Robolectric.buildService(DoonaVpnService::class.java).get()
        // No package: the builder checks each one with a package manager Robolectric leaves out of VpnService.
        val builder = service.tunBuilder(AppRouting.Allow(emptySet()), TunConfig.MTU)
        // The builder keeps its routes in a private field; the public API only hands them to the system.
        val field = builder.javaClass.getDeclaredField("mRoutes").apply { isAccessible = true }
        val routes = (field.get(builder) as List<*>).map { (it as RouteInfo).destination.toString() }
        assertEquals(TunRoutes.IPV4.map(Ipv4Prefix::toString), routes)
    }

    @Test
    fun aSystemStartWithNoAppExtrasOwnsTheSessionAndCanBeRedelivered() = withService { service, _, engine ->
        val info = service.packageManager.getServiceInfo(ComponentName(service, DoonaVpnService::class.java), PackageManager.GET_META_DATA)
        assertTrue(info.metaData?.getBoolean(VpnService.SERVICE_META_DATA_SUPPORTS_ALWAYS_ON) == true)

        val systemIntent = Intent(VpnService.SERVICE_INTERFACE).setPackage(service.packageName)
        assertEquals(Service.START_REDELIVER_INTENT, service.onStartCommand(systemIntent, 0, 1))
        engine.awaitSession { it.status is Status.Running }
        assertEquals(VpnNotifications.ID, shadowOf(service).lastForegroundNotificationId)

        engine.disconnect()
        engine.awaitSession { it.status == Status.Stopped }
        assertEquals(1, shadowOf(service).stopSelfId)
    }

    /** A stop the user asked for ends as [Status.Stopped] (above); Android taking the VPN away is a failure the UI explains. */
    @Test
    fun androidRevokingTheVpnEndsTheSessionAsRevoked() = withService { service, _, engine ->
        service.onStartCommand(Intent(VpnService.SERVICE_INTERFACE).setPackage(service.packageName), 0, 1)
        engine.awaitSession { it.status is Status.Running }

        service.onRevoke()
        assertEquals(Status.Failed(FailureReason.Revoked), engine.awaitSession { it.status is Status.Failed }.status)
    }

    @Test
    fun aSystemStartWithNoAppExtrasUsesTheSavedPerAppPolicy() = withService { service, app, engine ->
        runBlocking { engine.setPerApp(PerApp(AppPolicy.OnlyListed, setOf("test.not.installed"))).getOrThrow() }

        assertEquals(Service.START_REDELIVER_INTENT, service.onStartCommand(Intent(VpnService.SERVICE_INTERFACE), 0, 1))

        val ended = engine.awaitSession { it.status is Status.Failed }
        assertEquals(Status.Failed(FailureReason.NoAllowedApps), ended.status)
        assertTrue(app.core.configs.isEmpty())
    }

    @Test
    fun lockdownStopsTheSystemStartAndExplainsWhyEvenWithDropAlertsOff() = withService { service, app, engine ->
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        runBlockingWithMainLooper { AppSettings.get(app).setNotifyOnDrop(false) }
        Shadow.extract<VpnPolicy>(service).lockdown = true

        service.onStartCommand(Intent(VpnService.SERVICE_INTERFACE), 0, 1)

        val ended = engine.awaitSession { it.status is Status.Failed }
        assertEquals(Status.Failed(FailureReason.LockdownEnabled), ended.status)
        assertFalse(ended.recovering)
        assertEquals(0, app.establishCalls)
        assertStartBlocked(service, app, R.string.vpn_failure_lockdown_enabled)
    }

    @Test
    fun aSystemStartWithoutConsentStopsAndNotifiesWithoutPrompting() = withService { service, app, engine ->
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        runBlockingWithMainLooper { AppSettings.get(app).setNotifyOnDrop(false) }
        ShadowVpnService.setPrepareResult(Intent("dev.doona.test.CONSENT"))

        service.onStartCommand(Intent(VpnService.SERVICE_INTERFACE), 0, 1)

        val ended = engine.awaitSession { it.status is Status.Failed }
        assertEquals(Status.Failed(FailureReason.VpnNotEstablished), ended.status)
        assertFalse(ended.recovering)
        assertEquals(1, app.establishCalls)
        assertStartBlocked(service, app, R.string.vpn_failure_not_established)
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun aSystemIntentDoesNotTakeOverAnAppStartInProgress() = withService { service, app, engine ->
        val allowStart = CountDownLatch(1)
        app.core.onStart = { allowStart.await() }
        try {
            engine.connect()
            val intent = shadowOf(app).nextStartedService
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(intent, 0, 1))
            assertEquals(Status.Starting, engine.status.value)
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(Intent(VpnService.SERVICE_INTERFACE), 0, 2))
        } finally {
            allowStart.countDown()
        }
        engine.awaitSession { it.status is Status.Running }
        assertEquals(1, app.establishCalls)

        engine.disconnect()
        engine.awaitSession { it.status == Status.Stopped }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, shadowOf(service).stopSelfResultId)
    }

    @Test
    fun anAppStartIsNotRedeliveredAfterProcessDeath() = withService { service, app, engine ->
        engine.connect()
        val intent = shadowOf(app).nextStartedService
        assertEquals(Service.START_NOT_STICKY, service.onStartCommand(intent, 0, 1))
        engine.awaitSession { it.status is Status.Running }
    }

    @Test
    fun servicePassesItsMtuAndUsesVpnProtect() = withService { service, app, engine ->
        val policy = Shadow.extract<VpnPolicy>(service)
        service.onStartCommand(Intent(VpnService.SERVICE_INTERFACE), 0, 1)
        engine.awaitSession { it.status is Status.Running }
        assertEquals(1500, service.mtu)
        assertEquals(listOf(service.mtu), app.core.mtus)
        assertFalse(checkNotNull(app.core.protector).protect(9))
        assertEquals(9, policy.protectedFd)
    }

    @Test
    fun aBackgroundRestartDeniedForegroundPostsAnExplanationWithDropAlertsOff() = withService { service, app, engine ->
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        runBlockingWithMainLooper { AppSettings.get(app).setNotifyOnDrop(false) }
        shadowOf(service).setThrowInStartForeground(ForegroundServiceStartNotAllowedException("background start refused"))
        service.onStartCommand(Intent(VpnService.SERVICE_INTERFACE), Service.START_FLAG_REDELIVERY, 1)
        val failure = engine.awaitSession { it.status is Status.Failed }
        assertEquals(VpnStartBlock.ForegroundStartNotAllowed, failure.startBlock)

        assertStartBlocked(service, app, R.string.vpn_failure_foreground_refused)
    }

    @Test
    fun startWithAnActiveVpnUsesTheUnderlyingResolvers() = withService { service, app, engine ->
        val connectivity = app.getSystemService(ConnectivityManager::class.java)
        val manager = shadowOf(connectivity)
        val wifi = ShadowNetwork.newInstance(100)

        @Suppress("DEPRECATION") // Robolectric selects the active network by legacy type.
        val vpnInfo = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, ConnectivityManager.TYPE_VPN, 0, true, true)
        manager.setActiveNetworkInfo(vpnInfo)
        val vpn = checkNotNull(connectivity.activeNetwork)
        val virtual = internet(NetworkCapabilities.TRANSPORT_VPN)
        manager.setNetworkCapabilities(vpn, virtual)
        manager.setLinkProperties(vpn, dns("172.19.0.2"))

        manager.networkCallbacks.forEach {
            it.onAvailable(wifi)
            it.onLinkPropertiesChanged(wifi, dns("192.0.2.53"))
        }
        service.onStartCommand(Intent(VpnService.SERVICE_INTERFACE), 0, 1)
        engine.awaitSession { it.status is Status.Running }
        assertEquals(listOf("""["192.0.2.53:53"]"""), app.core.configs)
    }

    @Test
    fun handoffReplacesBootstrapDnsOnceWithoutRebuildingTheTunnel() {
        val app = ApplicationProvider.getApplicationContext<LifecycleApplication>()
        val connectivity = app.getSystemService(ConnectivityManager::class.java)
        val manager = shadowOf(connectivity)
        val cellular = checkNotNull(connectivity.activeNetwork)
        val cellCaps = internet(NetworkCapabilities.TRANSPORT_CELLULAR)
        val initial = dns("192.0.2.53")
        manager.setNetworkCapabilities(cellular, cellCaps)
        manager.setLinkProperties(cellular, initial)

        withService { service, _, engine ->
            var starts = 0
            app.core.onStart = { starts++ }
            service.onStartCommand(Intent(VpnService.SERVICE_INTERFACE), 0, 1)
            val session = engine.awaitSession { it.status is Status.Running }
            manager.networkCallbacks.forEach { it.onLinkPropertiesChanged(cellular, initial) }

            val wifi = ShadowNetwork.newInstance(100)
            val ipv6 = InetAddress.getByName("fe80::1")
            val next = LinkProperties().apply {
                interfaceName = "wlan0"
                setDnsServers(listOf(Inet6Address.getByAddress(null, ipv6.address, 17), InetAddress.getByName("198.51.100.53")))
            }
            val nextWifi = ShadowNetwork.newInstance(101)
            manager.setLinkProperties(wifi, next)
            manager.setLinkProperties(nextWifi, next)
            manager.networkCallbacks.forEach {
                it.onAvailable(wifi)
                it.onLinkPropertiesChanged(wifi, next)
                it.onLinkPropertiesChanged(wifi, next)
                it.onLinkPropertiesChanged(wifi, LinkProperties())
                it.onAvailable(nextWifi)
                it.onLinkPropertiesChanged(nextWifi, next)
            }

            runBlocking {
                withContext(app.lane) {
                    val args = """["[${ipv6.hostAddress}%17]:53","198.51.100.53:53"]"""
                    assertEquals(listOf(args, "[]", args), app.core.changes.takeLast(3))
                    assertEquals(1, starts)
                    assertEquals(session, engine.controller.session.value)
                }
            }
            engine.disconnect()
            engine.awaitSession { it.status == Status.Stopped }
        }
        manager.networkCallbacks.forEach {
            it.onAvailable(cellular)
            it.onLinkPropertiesChanged(cellular, initial)
        }
        runBlocking {
            withContext(app.lane) {
                assertEquals("""["192.0.2.53:53"]""", app.core.changes.last())
            }
        }
    }

    @Test
    fun recoveryNoticeRestoresThenReconnectsWithConsent() = exerciseRestore(consent = true)

    @Test
    fun restoringWithoutConsentCancelsTheNoticeButDoesNotStartAVpn() = exerciseRestore(consent = false)

    @Test
    fun foregroundStartDenialDoesNotUndoACompletedRestore() = exerciseRestore(true, ForegroundServiceStartNotAllowedException("private"))

    @Test
    fun illegalStateDuringReconnectDoesNotUndoACompletedRestore() = exerciseRestore(true, IllegalStateException("private"))

    @Test
    fun securityDenialDuringReconnectDoesNotUndoACompletedRestore() = exerciseRestore(true, SecurityException("private"))

    private fun exerciseRestore(consent: Boolean, startError: RuntimeException? = null) {
        val app = ApplicationProvider.getApplicationContext<LifecycleApplication>()
        app.core.opened = """{"mode":"recovery","error":{"code":"invalid_active_revision"}}"""
        app.revisions.on("GET", "/api/v1/x-honk/config/revisions", 200, HonkFixtures.body("revisions/list"))
        app.revisions.on("POST", "/api/v1/x-honk/config/revisions/2/activate", 202, HonkFixtures.body("config-replace/queued"))
        app.revisions.on("GET", "/api/v1/operations/op-config-01", 200, HonkFixtures.body("operations/reload-complete"))
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        runBlockingWithMainLooper { AppSettings.get(app).setNotifyOnDrop(false) }
        val manager = app.getSystemService(NotificationManager::class.java)
        withService { service, _, engine ->
            service.onStartCommand(Intent(VpnService.SERVICE_INTERFACE), 0, 1)
            val failed = engine.awaitSession { it.status is Status.Failed }
            assertFalse(failed.recovering)
            val notice = runBlockingWithMainLooper {
                while (manager.activeNotifications.none { it.notification.actions?.singleOrNull()?.title == app.getString(R.string.rv_config_restore) }) kotlinx.coroutines.delay(5)
                manager.activeNotifications.single { it.notification.actions?.singleOrNull()?.title == app.getString(R.string.rv_config_restore) }
            }
            if (!consent) ShadowVpnService.setPrepareResult(Intent("test.CONSENT"))
            app.reconnectError = startError
            service.onStartCommand(shadowOf(notice.notification.contentIntent).savedIntent, 0, 2)
            // Reconnecting may already have posted the new session's ongoing notification.
            runBlockingWithMainLooper { while (manager.activeNotifications.any { it.id == notice.id }) kotlinx.coroutines.delay(5) }
            val dispatched = shadowOf(app).nextStartedService
            if (startError != null) {
                assertNull(dispatched)
                engine.awaitSession { it.status == Status.Stopped }
                assertTrue(engine.ready.value)
            } else if (consent) {
                assertEquals(Status.Starting, engine.status.value)
                service.onStartCommand(checkNotNull(dispatched), 0, 3)
                engine.awaitSession { it.status is Status.Running }
            } else {
                assertNull(dispatched)
                assertEquals(failed, engine.controller.session.value)
            }
            assertEquals(1, app.revisions.calls.count { it.method == "POST" })
        }
    }

    private fun internet(transport: Int): NetworkCapabilities = ShadowNetworkCapabilities.newInstance().also { caps ->
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(caps).addTransportType(transport)
    }

    private fun dns(address: String) = LinkProperties().apply { setDnsServers(listOf(InetAddress.getByName(address))) }

    private fun assertStartBlocked(service: DoonaVpnService, app: LifecycleApplication, message: Int) {
        runBlocking { withContext(app.lane) {} }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, shadowOf(service).stopSelfResultId)
        val posted = app.getSystemService(NotificationManager::class.java).activeNotifications.single()
        assertEquals(app.getString(R.string.vpn_start_blocked_title), posted.notification.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(app.getString(message), posted.notification.extras.getString(Notification.EXTRA_BIG_TEXT))
    }

    private fun withService(test: (DoonaVpnService, LifecycleApplication, ServiceEngine) -> Unit) {
        val lifecycle = Robolectric.buildService(DoonaVpnService::class.java).create()
        val service = lifecycle.get()
        val app = service.application as LifecycleApplication
        try {
            test(service, app, app.container.engine as ServiceEngine)
        } finally {
            lifecycle.destroy()
        }
    }

    private fun ServiceEngine.awaitSession(ready: (Session) -> Boolean): Session = runBlocking {
        withTimeout(5_000) { controller.session.first(ready) }
    }

    @Implements(VpnService::class)
    class VpnPolicy : ShadowVpnService() {
        var lockdown = false
        var protectedFd: Int? = null

        @Implementation
        fun protect(fd: Int): Boolean {
            protectedFd = fd
            return false
        }

        @Implementation
        fun isLockdownEnabled() = lockdown
    }

    @Implements(VpnService.Builder::class)
    class VpnBuilder {
        @RealObject
        private lateinit var builder: VpnService.Builder

        @Implementation
        fun addDisallowedApplication(packageName: String): VpnService.Builder = builder

        @Implementation
        fun establish(): ParcelFileDescriptor? {
            val app = ApplicationProvider.getApplicationContext<LifecycleApplication>()
            app.establishCalls++
            if (VpnService.prepare(app) != null) return null
            val (input, output) = ParcelFileDescriptor.createPipe()
            output.close()
            return input
        }
    }

    class LifecycleApplication : DoonaTestApplication() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        internal val revisions = FakeHonk()
        internal val core = object : FakeCore() {
            override fun call(method: String, path: String, body: String?, headers: Map<String, String>): NativeResponse =
                if (path.startsWith("/api/v1/x-honk/config/revisions") || path.startsWith("/api/v1/operations/")) revisions.call(method, path, body, headers) else super.call(method, path, body, headers)
        }
        val lane = Dispatchers.IO.limitedParallelism(1)
        var establishCalls = 0
        var reconnectError: RuntimeException? = null

        override fun startForegroundService(service: Intent): ComponentName? {
            reconnectError?.let { throw it }
            return super.startForegroundService(service)
        }

        override fun createEngine(): ServiceEngine {
            val io = Dispatchers.IO
            val opener = testOpener(core, noBackupFilesDir, io)
            val perApp = PerAppSettings.create(this)
            val controller = TunnelController(core, opener, { perApp.perApp.first() }, scope, killProcess = {}, endDebugCapture = {}, expireDebugCapture = { null })
            return ServiceEngine(core, opener, controller, perApp, MutableStateFlow(NetworkState()), { DoonaVpnService.start(this, it) }, io, scope, container.foregroundActive)
                .also { it.launch(lane, getSystemService(ConnectivityManager::class.java)) }
        }
    }
}
