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
import android.net.IpPrefix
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
import dev.doona.android.data.network.route
import dev.doona.android.data.settings.AppSettings
import dev.doona.android.data.settings.PerAppSettings
import dev.doona.android.engine.FailureReason
import dev.doona.android.engine.NetworkState
import dev.doona.android.engine.Status
import dev.doona.android.engine.trafficHeld
import dev.doona.android.engine.vpnTrafficPaused
import dev.doona.android.honk.FakeHonk
import dev.doona.android.honk.HonkFixtures
import dev.doona.android.honk.RestoreOffer
import dev.doona.android.report.AppEvents
import dev.doona.android.report.lastVpnStopCause
import dev.doona.android.testing.runBlockingWithMainLooper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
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
        // The builder keeps its routes in a private field; the public API only hands them to the system.
        fun routes(ipv6Off: Boolean): List<String> {
            val builder = service.tunBuilder(AppRouting.Allow(emptySet()), ipv6Off, TunRoutes.MTU)
            val field = builder.javaClass.getDeclaredField("mRoutes").apply { isAccessible = true }
            return (field.get(builder) as List<*>).map { (it as RouteInfo).destination.toString() }
        }
        assertEquals(TunRoutes.IPV4.map(Ipv4Prefix::toString) + TunRoutes.IPV6.map(Ipv6Prefix::toString), routes(false))
        // 關閉 IPv6: no IPv6 route, so Android blocks IPv6 for the apps in the tunnel.
        assertEquals(TunRoutes.IPV4.map(Ipv4Prefix::toString), routes(true))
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
        assertEquals("InApp", lastVpnStopCause(AppEvents.snapshot()))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, shadowOf(service).stopSelfResultId)
    }

    @Test
    fun disconnectCancelsSystemRedeliveryBeforeNativeStopReturns() = withService { service, app, engine ->
        assertEquals(Service.START_REDELIVER_INTENT, service.onStartCommand(Intent(VpnService.SERVICE_INTERFACE), 0, 7))
        engine.awaitSession { it.status is Status.Running }
        val release = CountDownLatch(1)
        app.core.stopGate = release
        try {
            engine.disconnect()
            assertEquals(Status.Stopping, engine.status.value)
            assertEquals(7, shadowOf(service).stopSelfResultId)
        } finally {
            release.countDown()
        }
        engine.awaitSession { it.status == Status.Stopped }
    }

    @Test
    fun notificationStopDuringDisconnectCancelsItsOwnStartId() = withService { service, app, engine ->
        service.onStartCommand(Intent(VpnService.SERVICE_INTERFACE), 0, 7)
        val stop = DoonaVpnService.stopIntent(service, engine.awaitSession { it.status is Status.Running }.request)
        val release = CountDownLatch(1)
        app.core.stopGate = release
        try {
            engine.disconnect()
            assertEquals(Status.Stopping, engine.status.value)
            val restart = service.onStartCommand(stop, 0, 8)
            assertEquals(Service.START_NOT_STICKY, restart)
            assertEquals(8, shadowOf(service).stopSelfResultId)
        } finally {
            release.countDown()
        }
        engine.awaitSession { it.status == Status.Stopped }
    }

    @Test
    fun notificationStopFromPreviousSessionLeavesCurrentTunnelRunning() = withService { service, _, engine ->
        val start = Intent(VpnService.SERVICE_INTERFACE)
        service.onStartCommand(start, 0, 1)
        engine.awaitSession { it.status is Status.Running }
        val firstStop = shadowOf(service).lastForegroundNotification.actions.single().actionIntent
        engine.disconnect()
        engine.awaitSession { it.status == Status.Stopped }
        shadowOf(Looper.getMainLooper()).idle()
        service.onStartCommand(start, 0, 2)
        val current = engine.awaitSession { it.status is Status.Running }
        val currentStop = shadowOf(service).lastForegroundNotification.actions.single().actionIntent

        service.onStartCommand(shadowOf(firstStop).savedIntent, 0, 3)
        assertEquals(current, engine.controller.session.value)
        service.onStartCommand(shadowOf(currentStop).savedIntent, 0, 4)
        engine.awaitSession { it.status == Status.Stopped }
        assertEquals("Notification", lastVpnStopCause(AppEvents.snapshot()))
    }

    @Test
    @Config(shadows = [LockedTile::class])
    fun tileConnectBeforeUnlockDoesNotDisconnectARecoveredVpn() = withService { service, app, engine ->
        val tile = Robolectric.buildService(ToggleTileService::class.java).get()
        val lock = Shadow.extract<LockedTile>(tile)
        service.onStartCommand(Intent(VpnService.SERVICE_INTERFACE), 0, 1)
        engine.awaitSession { it.status is Status.Running }
        app.core.failure.complete("""{"epoch":1,"reason":"tunnel I/O failed"}""")
        engine.awaitSession { it.recovering }
        tile.onClick()
        val running = engine.awaitSession { it.status is Status.Running }
        lock.afterUnlock.run()
        assertEquals(running, engine.controller.session.value)

        tile.onClick()
        assertEquals(running, engine.controller.session.value)
        lock.afterUnlock.run()
        engine.awaitSession { it.status == Status.Stopped }
        assertEquals("QuickTile", lastVpnStopCause(AppEvents.snapshot()))
    }

    @Test
    fun restoreDeliveredAfterDisconnectCannotMakeTheServiceSticky() = withService { service, app, engine ->
        service.onStartCommand(Intent(VpnService.SERVICE_INTERFACE), 0, 7)
        val running = engine.awaitSession { it.status is Status.Running }
        val restore = DoonaVpnService.restoreIntent(service, RestoreOffer(3, 2), running.request)
        val release = CountDownLatch(1)
        app.core.stopGate = release
        try {
            engine.disconnect()
            assertEquals(Status.Stopping, engine.status.value)
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(restore, 0, 8))
            assertEquals(8, shadowOf(service).stopSelfResultId)
        } finally {
            release.countDown()
        }
        engine.awaitSession { it.status == Status.Stopped }
        assertEquals(Service.START_NOT_STICKY, service.onStartCommand(restore, 0, 9))
        assertEquals(1, app.establishCalls)
    }

    @Test
    fun queuedLinkCallbackCannotRestoreCoverageAfterAnUnestablishedRetry() = withService { service, app, engine ->
        val connectivity = app.getSystemService(ConnectivityManager::class.java)
        val manager = shadowOf(connectivity)
        val network = checkNotNull(connectivity.activeNetwork)
        // The first tun must carry IPv6 for a NAT64 prefix it lacks to leave a route uncovered: the link has an IPv6 default route.
        val old = withIpv6Route(dns("192.0.2.53"))
        manager.setNetworkCapabilities(network, internet(NetworkCapabilities.TRANSPORT_WIFI))
        manager.setLinkProperties(network, old)
        val callbacks = manager.networkCallbacks.toList()
        assertTrue(callbacks.isNotEmpty())
        callbacks.forEach { it.onAvailable(network) }
        service.onStartCommand(Intent(VpnService.SERVICE_INTERFACE), 0, 1)
        engine.awaitSession { it.status is Status.Running }
        app.core.startError = """{"kind":"config_invalid","diagnostics":[]}"""
        engine.controller.rebuild()
        val held = engine.awaitSession { it.status.vpnTrafficPaused }
        val tun = checkNotNull(app.lastTun)
        manager.setLinkProperties(network, withIpv6Route(dns("192.0.2.53")).apply { nat64Prefix = IpPrefix(ipv6("fd00:64::"), 96) })
        ShadowVpnService.setPrepareResult(Intent("consent"))
        engine.retryHeld(held.status as Status.Failed)
        val missed = engine.awaitSession { it.generation > held.generation && it.status.trafficHeld }
        assertFalse(missed.status.vpnTrafficPaused)
        callbacks.forEach { it.onLinkPropertiesChanged(network, old) }
        assertFalse(engine.status.value.vpnTrafficPaused)
        assertTrue(tun.fileDescriptor.valid())
    }

    /** A stop the user asked for ends as [Status.Stopped] (above); another VPN taking over is a failure the UI explains. */
    @Test
    fun aRevokeForAnotherVpnEndsTheSessionAsRevoked() = assertRevokeOutcome(notificationStop = false)

    @Test
    fun notificationStopWaitsForTheRevokeOutcome() = assertRevokeOutcome(notificationStop = true)

    private fun assertRevokeOutcome(notificationStop: Boolean) = withService { service, app, engine ->
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        runBlockingWithMainLooper { AppSettings.get(app).setNotifyOnDrop(true) }
        service.onStartCommand(Intent(VpnService.SERVICE_INTERFACE).setPackage(service.packageName), 0, 1)
        val stop = DoonaVpnService.stopIntent(service, engine.awaitSession { it.status is Status.Running }.request)
        service.onRevoke()
        assertEquals(Status.Stopping, engine.status.value)
        if (notificationStop) assertEquals(Service.START_NOT_STICKY, service.onStartCommand(stop, 0, 2))
        assertEquals(0, shadowOf(service).stopSelfId)
        assertEquals(0, shadowOf(service).stopSelfResultId)
        assertEquals(listOf("start"), app.core.events)

        val manager = shadowOf(app.getSystemService(ConnectivityManager::class.java))
        val other = ShadowNetwork.newInstance(200)
        @Suppress("DEPRECATION") // Robolectric adds a network with its legacy info.
        manager.addNetwork(other, ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, ConnectivityManager.TYPE_VPN, 0, true, true))
        manager.setNetworkCapabilities(other, internet(NetworkCapabilities.TRANSPORT_VPN))

        assertEquals(Status.Failed(FailureReason.Revoked), engine.awaitSession { it.status is Status.Failed }.status)
        assertEquals("OtherVpn", lastVpnStopCause(AppEvents.snapshot()))
        runBlockingWithMainLooper {
            withTimeout(2_000) {
                val notifications = app.getSystemService(NotificationManager::class.java)
                val message = app.getString(R.string.vpn_drop_revoked)
                while (notifications.activeNotifications.none { it.notification.extras.getString(Notification.EXTRA_BIG_TEXT) == message }) delay(10)
            }
        }
        assertEquals(listOf("start", "stop"), app.core.events)
        assertEquals(if (notificationStop) 2 else 1, shadowOf(service).stopSelfResultId)
    }

    @Test
    fun aRevokeWithNoOtherVpnIsAPlainDisconnect() = withService { service, _, engine ->
        service.onStartCommand(Intent(VpnService.SERVICE_INTERFACE).setPackage(service.packageName), 0, 1)
        engine.awaitSession { it.status is Status.Running }

        service.onRevoke()
        assertEquals(Status.Stopped, engine.awaitSession { it.status.ended }.status)
        assertEquals("SystemRevoked", lastVpnStopCause(AppEvents.snapshot()))
    }

    @Test
    fun serviceDestructionClosesTheOriginalTunHeldAfterCoreDeath() {
        val app = ApplicationProvider.getApplicationContext<LifecycleApplication>()
        val engine = app.container.engine as ServiceEngine
        val lifecycle = Robolectric.buildService(DoonaVpnService::class.java).create()
        val held = try {
            lifecycle.get().onStartCommand(Intent(VpnService.SERVICE_INTERFACE), 0, 1)
            engine.awaitSession { it.status is Status.Running }
            val original = checkNotNull(app.lastTun)
            app.core.failure.complete("""{"epoch":1}""")
            engine.awaitSession { it.status.trafficHeld }
            assertTrue(original.fileDescriptor.valid())
            original
        } finally {
            lifecycle.destroy()
        }
        engine.awaitSession { it.status == Status.Stopped }
        assertEquals("ServiceDestroyed", lastVpnStopCause(AppEvents.snapshot()))
        assertFalse(held.fileDescriptor.valid())
    }

    @Test
    fun destroyingTheServiceRemovesItsHeldRestoreAction() {
        val app = ApplicationProvider.getApplicationContext<LifecycleApplication>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        app.honk.on("GET", "/api/v1/x-honk/config/revisions", 200, HonkFixtures.body("revisions/list"))
        val engine = app.container.engine as ServiceEngine
        val manager = app.getSystemService(NotificationManager::class.java)
        fun offersRestore() = manager.activeNotifications.any { notice ->
            notice.notification.actions.orEmpty().any { it.title == app.getString(R.string.vpn_action_restore) }
        }
        val lifecycle = Robolectric.buildService(DoonaVpnService::class.java).create()
        try {
            lifecycle.get().onStartCommand(Intent(VpnService.SERVICE_INTERFACE), 0, 1)
            engine.awaitSession { it.status is Status.Running }
            app.core.startError = """{"kind":"config_invalid","diagnostics":[]}"""
            engine.controller.rebuild()
            runBlockingWithMainLooper { withTimeout(5_000) { while (!offersRestore()) delay(10) } }
        } finally {
            lifecycle.destroy()
        }
        engine.awaitSession { it.status == Status.Stopped }
        assertFalse(offersRestore())
    }

    @Test
    fun aSystemStartCanStopAfterAlwaysOnOrLockdownChanges() {
        for (locked in listOf(false, true)) withService { service, app, engine ->
            AppEvents.clear()
            val policy = Shadow.extract<VpnPolicy>(service).apply {
                alwaysOn = true
                lockdown = locked
            }
            val before = app.establishCalls
            assertEquals(Service.START_REDELIVER_INTENT, service.onStartCommand(Intent(VpnService.SERVICE_INTERFACE), 0, 1))
            engine.awaitSession { it.status is Status.Running }
            assertEquals(before + 1, app.establishCalls)
            if (locked) policy.lockdown = false else policy.alwaysOn = false
            service.onRevoke()
            engine.awaitSession { it.status == Status.Stopped }
            assertEquals("VpnPolicyChanged", lastVpnStopCause(AppEvents.snapshot()))
        }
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
        app.core.startGate = allowStart
        try {
            engine.connect()
            val intent = shadowOf(app).nextStartedService
            assertEquals(Service.START_STICKY, service.onStartCommand(intent, 0, 1))
            assertEquals(Status.Starting, engine.status.value)
            // The latest answer is the one Android keeps: the app start's restart must survive this start.
            assertEquals(Service.START_STICKY, service.onStartCommand(Intent(VpnService.SERVICE_INTERFACE), 0, 2))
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

    /** The intent is not redelivered: its generation belonged to the dead process. The restart comes with none. */
    @Test
    fun anAppStartIsRestartedWithNoIntentAfterProcessDeath() = withService { service, app, engine ->
        engine.connect()
        val intent = shadowOf(app).nextStartedService
        assertEquals(Service.START_STICKY, service.onStartCommand(intent, 0, 1))
        engine.awaitSession { it.status is Status.Running }
    }

    @Test
    fun theRestartAfterProcessDeathConnectsAgain() = withService { service, app, engine ->
        assertEquals(Service.START_STICKY, service.onStartCommand(null, 0, 1))
        engine.awaitSession { it.status is Status.Running }
        assertEquals(VpnNotifications.ID, shadowOf(service).lastForegroundNotificationId)
        assertEquals(1, app.establishCalls)
    }

    @Test
    fun theRestartAfterProcessDeathWithoutConsentConnectsNothing() = withService { service, app, _ ->
        ShadowVpnService.setPrepareResult(Intent("dev.doona.test.CONSENT"))

        assertEquals(Service.START_NOT_STICKY, service.onStartCommand(null, 0, 1))
        assertEquals(0, app.establishCalls)
        assertEquals(1, shadowOf(service).stopSelfResultId)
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
        assertEquals("192.0.2.53:53", app.core.starts.single().dns)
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
            service.onStartCommand(Intent(VpnService.SERVICE_INTERFACE), 0, 1)
            val session = engine.awaitSession { it.status is Status.Running }
            manager.networkCallbacks.forEach {
                it.onAvailable(cellular)
                it.onLinkPropertiesChanged(cellular, initial)
            }

            val wifi = ShadowNetwork.newInstance(100)
            val ipv6 = InetAddress.getByName("fe80::1")
            val next = LinkProperties().apply {
                interfaceName = "wlan0"
                setDnsServers(listOf(Inet6Address.getByAddress(null, ipv6.address, 17), InetAddress.getByName("198.51.100.53")))
            }
            val nextWifi = ShadowNetwork.newInstance(101)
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
                    // The same list from the network the start read stays put; another network hears it again.
                    val next = "[${ipv6.hostAddress}%17]:53,198.51.100.53:53"
                    assertEquals(listOf(next, next), app.core.networks)
                    assertEquals(1, app.core.starts.size)
                    assertEquals(session, engine.controller.session.value)
                }
            }
            engine.disconnect()
            engine.awaitSession { it.status == Status.Stopped }
        }
        // With no tunnel running honk still hears of a new network: it downloads subscriptions then too.
        manager.networkCallbacks.forEach {
            it.onAvailable(cellular)
            it.onLinkPropertiesChanged(cellular, initial)
        }
        runBlocking {
            withContext(app.lane) {
                assertEquals("192.0.2.53:53", app.core.networks.last())
                assertEquals(3, app.core.networks.size)
            }
        }
    }

    private fun internet(transport: Int): NetworkCapabilities = ShadowNetworkCapabilities.newInstance().also { caps ->
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(caps).addTransportType(transport)
    }

    private fun dns(address: String) = LinkProperties().apply { setDnsServers(listOf(InetAddress.getByName(address))) }

    private fun withIpv6Route(link: LinkProperties) = link.apply {
        addRoute(route("::", 0, "fe80::1"))
    }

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
        var alwaysOn = false
        var lockdown = false

        @Implementation
        fun isLockdownEnabled() = lockdown

        @Implementation
        fun isAlwaysOn() = alwaysOn
    }

    @Implements(VpnService.Builder::class)
    class VpnBuilder {
        @RealObject
        private lateinit var builder: VpnService.Builder

        @Implementation
        fun addDisallowedApplication(packageName: String): VpnService.Builder = builder

        @Implementation
        fun addAllowedApplication(packageName: String): VpnService.Builder = builder

        @Implementation
        fun establish(): ParcelFileDescriptor? {
            val app = ApplicationProvider.getApplicationContext<LifecycleApplication>()
            app.establishCalls++
            if (VpnService.prepare(app) != null) return null
            val (input, output) = ParcelFileDescriptor.createPipe()
            output.close()
            return input.also { app.lastTun = it }
        }
    }

    class LifecycleApplication : DoonaTestApplication() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        internal val core = FakeCore()
        internal val honk = FakeHonk()
        val lane = Dispatchers.IO.limitedParallelism(1)
        var establishCalls = 0
        var lastTun: ParcelFileDescriptor? = null

        override fun createEngine(): ServiceEngine {
            val io = Dispatchers.IO
            val opener = CoreOpener(core, { noBackupFilesDir }, io, testHonkFiles())
            val perApp = PerAppSettings.create(this)
            val controller = TunnelController(core, opener, { perApp.perApp.first() }, scope, killProcess = {}, endDebugCapture = {}, expireDebugCapture = { null })
            return ServiceEngine(core, opener, controller, perApp, MutableStateFlow(NetworkState()), { DoonaVpnService.start(this, it) }, { honk }, { NoNotices }, io, scope, foreground = MutableStateFlow(false), hasConsent = { VpnService.prepare(this) == null })
                .also { it.launch(lane, getSystemService(ConnectivityManager::class.java)) }
        }
    }
}
