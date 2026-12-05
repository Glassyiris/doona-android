package dev.doona.android.vpn

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.data.network.UnderlyingNetwork
import dev.doona.android.data.settings.PerAppSettings
import dev.doona.android.engine.AppPolicy
import dev.doona.android.engine.NetworkState
import dev.doona.android.engine.PerApp
import dev.doona.android.engine.Status
import dev.doona.android.engine.Traffic
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ServiceEngineTest {
    @get:Rule val folder = TemporaryFolder()
    private val core = FakeCore()
    private val visible = MutableStateFlow(false)
    private val host = StartHost(setOf("app"))

    private fun TestScope.engine(): ServiceEngine {
        val io = StandardTestDispatcher(testScheduler)
        val opener = testOpener(core, folder.root, io)
        val perApp = PerAppSettings(PerAppSettings.store(backgroundScope) { folder.root.resolve("per_app.preferences_pb") })
        val controller = TunnelController(core, opener, { PerApp() }, backgroundScope, {}, {}, { null }, clock = { testScheduler.currentTime })
        return ServiceEngine(core, opener, controller, perApp, MutableStateFlow(NetworkState()), { true }, io, backgroundScope, visible).also { it.launch(io) }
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
