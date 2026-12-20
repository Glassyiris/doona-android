package dev.doona.android.vpn

import android.content.Intent
import android.net.Network
import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.OsConstants
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.engine.AppPolicy
import dev.doona.android.engine.PerApp
import dev.doona.android.engine.Status
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowParcelFileDescriptor
import org.robolectric.shadows.ShadowVpnService
import java.io.FileDescriptor
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
@Config(
    application = TestVpnApplication::class,
    shadows = [
        DoonaVpnServiceGatesTest.RecordingVpnService::class,
        DoonaVpnServiceGatesTest.RecordingNetwork::class,
        DoonaVpnServiceGatesTest.FromFdParcelFileDescriptor::class,
        TestVpnBuilder::class,
    ],
)
class DoonaVpnServiceGatesTest {
    @Before
    fun setUp() {
        ShadowVpnService.setPrepareResult(null)
        RecordingVpnService.reset()
        RecordingNetwork.reset()
    }

    @After
    fun tearDown() {
        val app = ApplicationProvider.getApplicationContext<TestVpnApplication>()
        runBlocking { app.scope.coroutineContext.job.cancelAndJoin() }
    }

    @Test
    fun backgroundDefaultAllPolicySkipsConnectionOwnerBinderIpc() {
        // Without onCreate(), connectivity is uninitialized: reaching it throws UninitializedPropertyAccessException.
        val service = Robolectric.buildService(DoonaVpnService::class.java).get()
        val app = service.application as TestVpnApplication
        val engine = app.container.engine as ServiceEngine
        val localIp = byteArrayOf(172.toByte(), 19, 0, 1)
        val remoteIp = byteArrayOf(192.toByte(), 0, 2, 1)

        runBlocking { withTimeout(5_000) { engine.perAppLoaded.first { it } } }
        assertFalse(engine.needsOwnerLookup())
        assertEquals(Process.INVALID_UID, service.owners.owner(OsConstants.IPPROTO_TCP, localIp, 41001, remoteIp, 443))

        app.foregroundFlow.value = true
        assertTrue(engine.needsOwnerLookup())
        assertThrows(UninitializedPropertyAccessException::class.java) {
            service.owners.owner(OsConstants.IPPROTO_TCP, localIp, 41001, remoteIp, 443)
        }

        app.foregroundFlow.value = false
        app.debugCapture.set(true)
        assertTrue(engine.needsOwnerLookup())
        assertThrows(UninitializedPropertyAccessException::class.java) {
            service.owners.owner(OsConstants.IPPROTO_TCP, localIp, 41001, remoteIp, 443)
        }

        app.debugCapture.set(false)
        runBlocking { assertTrue(engine.setPerApp(PerApp(AppPolicy.ExceptListed, setOf("org.mozilla.firefox"))).isSuccess) }
        assertTrue(engine.needsOwnerLookup())
        assertThrows(UninitializedPropertyAccessException::class.java) {
            service.owners.owner(OsConstants.IPPROTO_TCP, localIp, 41001, remoteIp, 443)
        }
    }

    @Test
    fun lockdownRefusesAppDirectAndBindRunsBeforeProtect() {
        val lifecycle = Robolectric.buildService(DoonaVpnService::class.java).create()
        val service = lifecycle.get()
        val app = service.application as TestVpnApplication
        val engine = app.container.engine as ServiceEngine
        val shadow = Shadow.extract<RecordingVpnService>(service)
        val physical = ShadowNetwork.newInstance(77)
        app.underlyingRef.set(physical)
        try {
            // 1. Lockdown ON: refuse PURPOSE_APP_DIRECT using cached sessionPolicy (0 isLockdownEnabled Binder IPCs),
            //    while still protecting PURPOSE_PROXY_OR_CONTROL.
            shadow.alwaysOn = true
            shadow.lockdown = true
            service.onStartCommand(Intent(VpnService.SERVICE_INTERFACE), 0, 1)
            runBlocking { withTimeout(5_000) { engine.controller.session.first { it.status is Status.Running } } }
            val lockdownReadsBefore = RecordingVpnService.lockdownReads.get()
            RecordingVpnService.callOrder.clear()

            val (readEnd, writeEnd) = ParcelFileDescriptor.createPipe()
            try {
                assertFalse(service.protector.protectFor(readEnd.fd, SocketProtector.PURPOSE_APP_DIRECT))
                assertEquals("zero per-socket isLockdownEnabled Binder IPC", lockdownReadsBefore, RecordingVpnService.lockdownReads.get())
                assertTrue(RecordingVpnService.callOrder.isEmpty())
                assertTrue(service.protector.protectFor(readEnd.fd, SocketProtector.PURPOSE_PROXY_OR_CONTROL))
                assertEquals(listOf("protect"), RecordingVpnService.callOrder)

                // 2. Lockdown OFF (SERVICE_INTERFACE refresh): bindSocket runs FIRST, protect SECOND.
                shadow.lockdown = false
                service.onStartCommand(Intent(VpnService.SERVICE_INTERFACE), 0, 2)
                RecordingVpnService.callOrder.clear()
                assertTrue(service.protector.protectFor(readEnd.fd, SocketProtector.PURPOSE_APP_DIRECT))
                assertEquals(listOf("bindSocket", "protect"), RecordingVpnService.callOrder)

                // 3. SecurityException from bindSocket returns false cleanly without throwing or calling protect.
                RecordingVpnService.callOrder.clear()
                RecordingNetwork.throwOnBind = SecurityException("dead network")
                assertFalse(service.protector.protectFor(readEnd.fd, SocketProtector.PURPOSE_APP_DIRECT))
                assertEquals(listOf("bindSocket"), RecordingVpnService.callOrder)
            } finally {
                readEnd.close()
                writeEnd.close()
            }
        } finally {
            lifecycle.destroy()
        }
    }

    @Implements(VpnService::class)
    class RecordingVpnService : ShadowVpnService() {
        var alwaysOn = false
        var lockdown = false

        @Implementation
        fun isLockdownEnabled(): Boolean {
            lockdownReads.incrementAndGet()
            return lockdown
        }

        @Implementation
        fun isAlwaysOn() = alwaysOn

        @Implementation
        fun protect(socket: Int): Boolean {
            callOrder += "protect"
            return true
        }

        companion object {
            val callOrder = CopyOnWriteArrayList<String>()
            val lockdownReads = AtomicInteger(0)

            fun reset() {
                callOrder.clear()
                lockdownReads.set(0)
            }
        }
    }

    @Implements(Network::class)
    class RecordingNetwork : ShadowNetwork() {
        @Implementation
        override fun bindSocket(fd: FileDescriptor) {
            RecordingVpnService.callOrder += "bindSocket"
            throwOnBind?.let { throw it }
            super.bindSocket(fd)
        }

        companion object {
            @Volatile var throwOnBind: Throwable? = null

            fun reset() {
                throwOnBind = null
            }
        }
    }

    @Implements(ParcelFileDescriptor::class)
    class FromFdParcelFileDescriptor : ShadowParcelFileDescriptor() {
        companion object {
            @JvmStatic
            @Implementation
            fun fromFd(fd: Int): ParcelFileDescriptor = createPipe().let { (r, w) -> r.also { w.close() } }
        }
    }
}
