package dev.doona.android.vpn

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.data.network.UnderlyingNetwork
import dev.doona.android.data.settings.PerAppSettings
import dev.doona.android.engine.AppPolicy
import dev.doona.android.engine.FailureReason
import dev.doona.android.engine.NetworkState
import dev.doona.android.engine.PerApp
import dev.doona.android.engine.Status
import dev.doona.android.engine.Traffic
import dev.doona.android.honk.NativeResponse
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ServiceEngineTest {
    @get:Rule val folder = TemporaryFolder()
    private val core = FakeCore()
    private val visible = MutableStateFlow(false)
    private lateinit var opener: CoreOpener
    private val host = StartHost(setOf("app"))

    private fun TestScope.engine(native: FakeCore = core): ServiceEngine {
        val io = StandardTestDispatcher(testScheduler)
        opener = testOpener(native, folder.root, io)
        val perApp = PerAppSettings(PerAppSettings.store(backgroundScope) { folder.root.resolve("per_app.preferences_pb") })
        val clock = { testScheduler.currentTime }
        val controller = TunnelController(native, opener, { PerApp() }, backgroundScope, {}, {}, { null }, clock = clock)
        return ServiceEngine(native, opener, controller, perApp, MutableStateFlow(NetworkState()), { true }, io, backgroundScope, visible, clock = clock).also { it.launch(io) }
    }

    @Test
    fun standbyForegroundAndBackgroundUseOneSampler() = runTest {
        val engine = engine()
        repeat(2) { backgroundScope.launch { engine.traffic.collect {} } }
        testScheduler.advanceTimeBy(120_000)
        testScheduler.runCurrent()
        assertTrue(core.samples.isEmpty())
        engine.connect()
        assertTrue(engine.controller.start(host, engine.controller.session.value.generation))
        testScheduler.runCurrent()
        assertTrue(engine.status.value is Status.Running)
        testScheduler.advanceTimeBy(59_999)
        testScheduler.runCurrent()
        assertTrue("background must not wake every second", core.samples.isEmpty())
        testScheduler.advanceTimeBy(1)
        testScheduler.runCurrent()
        assertEquals(listOf(true), core.samples)
        visible.value = true
        testScheduler.runCurrent()
        testScheduler.advanceTimeBy(60_000)
        testScheduler.runCurrent()
        assertEquals(listOf(true) + List(59) { false } + true, core.samples)
        assertEquals(61, core.requests.size)
        visible.value = false
        testScheduler.runCurrent()
        testScheduler.advanceTimeBy(5_000)
        testScheduler.runCurrent()
        assertEquals(61, core.samples.size)
        engine.disconnect()
        testScheduler.runCurrent()
        testScheduler.advanceTimeBy(120_000)
        testScheduler.runCurrent()
        assertEquals(62, core.samples.size)
        assertEquals(true, core.samples.last())
        assertEquals(Traffic(), engine.traffic.value)
    }

    @Test
    fun activationInRecoveryPublishesReadyWithoutAnotherLaunch() = runTest {
        val native = object : FakeCore() {
            override fun call(method: String, path: String, body: String?, headers: Map<String, String>) = NativeResponse(202, "{}")
        }.apply { opened = """{"mode":"recovery","error":{"code":"invalid_active_revision"}}""" }
        val engine = engine(native)
        testScheduler.runCurrent()
        assertEquals(Status.Stopped, engine.status.value)
        assertFalse(engine.ready.value)
        OpenedNativeApi(opener, native).call("POST", "/api/v1/x-honk/config/revisions/2/activate", "{}")
        testScheduler.runCurrent()
        assertTrue(engine.ready.value)
        assertEquals(1, native.opens.size)
    }

    @Test
    fun failedOpenKeepsReadyFalseAndDistinguishesIncompatibility() = runTest {
        core.openError = IllegalStateException("transient")
        val engine = engine()
        testScheduler.runCurrent()
        assertFalse(engine.ready.value)
        assertEquals(Status.Failed(FailureReason.StartFailed), engine.status.value)
        core.openError = UnsatisfiedLinkError()
        opener.ensureOpen()
        testScheduler.runCurrent()
        assertFalse(engine.ready.value)
        assertEquals(Status.Failed(FailureReason.IncompatibleCore), engine.status.value)
    }

    @Test
    fun visibilityChurnPreservesTheUsageDeadlineAndStartsANewOnePerCapture() = runTest {
        val engine = engine()
        fun start() {
            engine.connect()
            assertTrue(engine.controller.start(host, engine.controller.session.value.generation))
            testScheduler.runCurrent()
        }
        start()
        repeat(12) {
            testScheduler.advanceTimeBy(5_000)
            visible.value = !visible.value
            testScheduler.runCurrent()
        }
        assertEquals(1, core.samples.count { it })
        engine.disconnect()
        testScheduler.runCurrent()
        start()
        testScheduler.advanceTimeBy(59_999)
        testScheduler.runCurrent()
        assertEquals(2, core.samples.count { it }) // Includes the final stop sample.
        testScheduler.advanceTimeBy(1)
        testScheduler.runCurrent()
        assertEquals(3, core.samples.count { it })
    }

    @Test
    fun savedPolicyIsAvailableBeforeAServiceStarts() = runTest {
        val engine = engine()
        val saved = PerApp(AppPolicy.ExceptListed, setOf("app"))
        engine.setPerApp(saved).getOrThrow()
        engine.perAppLoaded.first { it }
        assertEquals(saved, engine.settings.value.perApp)
        assertEquals(Status.Stopped, engine.status.value)
    }

    internal class StartHost(private val installed: Set<String>) : TunHost {
        override val selfPackage = "dev.doona.android"
        override val protector = SocketProtector { true }
        override fun installed(packages: Set<String>) = packages intersect installed
        override fun underlyingNetwork() = UnderlyingNetwork(null, emptyList())
        override fun establish(routing: AppRouting, mtu: Int): Tun = object : Tun {
            override val fd = 3
            override fun close() = Unit
        }
    }
}
