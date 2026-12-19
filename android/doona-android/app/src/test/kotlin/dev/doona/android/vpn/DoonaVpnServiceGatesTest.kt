package dev.doona.android.vpn

import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.OsConstants
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.app.DoonaTestApplication
import dev.doona.android.data.settings.PerAppSettings
import dev.doona.android.engine.AppPolicy
import dev.doona.android.engine.NetworkState
import dev.doona.android.engine.PerApp
import dev.doona.android.engine.Status
import dev.doona.android.honk.FakeHonk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadows.ShadowVpnService
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
@Config(application = DoonaVpnServiceGatesTest.GateApplication::class, shadows = [DoonaVpnServiceTest.VpnPolicy::class, DoonaVpnServiceGatesTest.VanishingVpnBuilder::class])
class DoonaVpnServiceGatesTest {
    @Before
    fun setUp() {
        ShadowVpnService.setPrepareResult(null)
        VanishingVpnBuilder.vanished = emptySet()
        VanishingVpnBuilder.establishCalls = 0
    }

    @After
    fun tearDown() {
        val app = ApplicationProvider.getApplicationContext<GateApplication>()
        runBlocking { app.scope.coroutineContext.job.cancelAndJoin() }
    }

    @Test
    fun backgroundDefaultAllPolicySkipsConnectionOwnerBinderIpc() {
        // Without onCreate(), connectivity is uninitialized: reaching it throws UninitializedPropertyAccessException.
        val service = Robolectric.buildService(DoonaVpnService::class.java).get()
        val app = service.application as GateApplication
        val engine = app.container.engine as ServiceEngine

        assertFalse(engine.needsOwnerLookup())
        assertEquals(Process.INVALID_UID, service.owners.owner(OsConstants.IPPROTO_TCP, "172.19.0.1:41001", "192.0.2.1:443"))

        app.foregroundFlow.value = true
        assertTrue(engine.needsOwnerLookup())
        assertThrows(UninitializedPropertyAccessException::class.java) {
            service.owners.owner(OsConstants.IPPROTO_TCP, "172.19.0.1:41001", "192.0.2.1:443")
        }

        app.foregroundFlow.value = false
        app.debugCapture.set(true)
        assertTrue(engine.needsOwnerLookup())
        assertThrows(UninitializedPropertyAccessException::class.java) {
            service.owners.owner(OsConstants.IPPROTO_TCP, "172.19.0.1:41001", "192.0.2.1:443")
        }

        app.debugCapture.set(false)
        runBlocking { assertTrue(engine.setPerApp(PerApp(AppPolicy.ExceptListed, setOf("org.mozilla.firefox"))).isSuccess) }
        assertTrue(engine.needsOwnerLookup())
        assertThrows(UninitializedPropertyAccessException::class.java) {
            service.owners.owner(OsConstants.IPPROTO_TCP, "172.19.0.1:41001", "192.0.2.1:443")
        }
    }

    @Test
    fun vanishedAllowedPackagesFailClosed() {
        val lifecycle = Robolectric.buildService(DoonaVpnService::class.java).create()
        val service = lifecycle.get()
        val app = service.application as GateApplication
        val engine = app.container.engine as ServiceEngine
        try {
            service.onStartCommand(Intent(VpnService.SERVICE_INTERFACE), 0, 1)
            runBlocking { withTimeout(5_000) { engine.controller.session.first { it.status is Status.Running } } }

            VanishingVpnBuilder.establishCalls = 0
            VanishingVpnBuilder.vanished = setOf("gone.app")
            assertNull(service.establish(AppRouting.Allow(setOf("gone.app")), ipv6Off = false, mtu = TunRoutes.MTU, nat64 = null))
            assertEquals("empty allowlist after TOCTOU vanish must not establish an unfiltered TUN", 0, VanishingVpnBuilder.establishCalls)

            val partial = service.establish(AppRouting.Allow(setOf("gone.app", "kept.app")), ipv6Off = false, mtu = TunRoutes.MTU, nat64 = null)
            assertNotNull(partial)
            assertEquals(1, VanishingVpnBuilder.establishCalls)
            partial?.close()

            val excluded = service.establish(AppRouting.Exclude(setOf("gone.app")), ipv6Off = false, mtu = TunRoutes.MTU, nat64 = null)
            assertNotNull(excluded)
            assertEquals(2, VanishingVpnBuilder.establishCalls)
            excluded?.close()
        } finally {
            lifecycle.destroy()
        }
    }

    @Implements(VpnService.Builder::class)
    class VanishingVpnBuilder {
        @RealObject
        private lateinit var builder: VpnService.Builder

        @Implementation
        fun addDisallowedApplication(packageName: String): VpnService.Builder {
            if (packageName in vanished) throw PackageManager.NameNotFoundException(packageName)
            return builder
        }

        @Implementation
        fun addAllowedApplication(packageName: String): VpnService.Builder {
            if (packageName in vanished) throw PackageManager.NameNotFoundException(packageName)
            return builder
        }

        @Implementation
        fun establish(): ParcelFileDescriptor? {
            establishCalls++
            val (input, output) = ParcelFileDescriptor.createPipe()
            output.close()
            return input
        }

        companion object {
            @Volatile var vanished: Set<String> = emptySet()

            @Volatile var establishCalls = 0
        }
    }

    class GateApplication : DoonaTestApplication() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val foregroundFlow = MutableStateFlow(false)
        val debugCapture = AtomicBoolean(false)
        internal val core = FakeCore()
        internal val honk = FakeHonk()
        val lane = Dispatchers.IO.limitedParallelism(1)

        override fun createEngine(): ServiceEngine {
            val io = Dispatchers.IO
            val opener = CoreOpener(core, { noBackupFilesDir }, io, testHonkFiles())
            val perApp = PerAppSettings.create(this)
            val controller = TunnelController(core, opener, { perApp.perApp.first() }, scope, killProcess = {}, endDebugCapture = {}, expireDebugCapture = { null })
            return ServiceEngine(
                core,
                opener,
                controller,
                perApp,
                MutableStateFlow(NetworkState()),
                { DoonaVpnService.start(this, it) },
                { honk },
                { NoNotices },
                io,
                scope,
                foreground = foregroundFlow,
                hasConsent = { VpnService.prepare(this) == null },
                debugCaptureActive = { debugCapture.get() },
            ).also { it.launch(lane, getSystemService(ConnectivityManager::class.java)) }
        }
    }
}
