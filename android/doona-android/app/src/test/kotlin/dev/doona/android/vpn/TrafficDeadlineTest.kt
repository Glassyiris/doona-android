package dev.doona.android.vpn

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.data.settings.PerAppSettings
import dev.doona.android.engine.NetworkState
import dev.doona.android.engine.PerApp
import dev.doona.android.engine.Status
import dev.doona.android.honk.FakeHonk
import dev.doona.android.honk.HonkFixtures
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class TrafficDeadlineTest {
    @get:Rule val folder = TemporaryFolder()
    private val core = FakeCore()
    private val visible = MutableStateFlow(false)
    private val host = ServiceEngineTest.StartHost(setOf("app"))
    private val api = FakeHonk().apply { on("GET", "/api/v1/runtime", 200, HonkFixtures.body("runtime/runtime-sample")) }

    private fun TestScope.engine(): ServiceEngine {
        val io = StandardTestDispatcher(testScheduler)
        val opener = CoreOpener(core, { folder.root }, io, testHonkFiles())
        val perApp = PerAppSettings(PerAppSettings.store(backgroundScope) { folder.root.resolve("per_app.preferences_pb") })
        val controller = TunnelController(core, opener, { PerApp() }, backgroundScope, {}, {}, { null })
        return ServiceEngine(core, opener, controller, perApp, MutableStateFlow(NetworkState()), { true }, { api }, { NoNotices }, io, backgroundScope, foreground = visible, clock = { testScheduler.currentTime }, hasConsent = { true }).also { it.launch(io) }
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
        assertEquals(61, api.calls.count { it.path == "/api/v1/runtime" })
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
        assertEquals(null, engine.traffic.value)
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

}
