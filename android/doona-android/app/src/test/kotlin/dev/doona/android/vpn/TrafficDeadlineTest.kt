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
        val observer1 = backgroundScope.launch { engine.traffic.collect {} }
        val observer2 = backgroundScope.launch { engine.traffic.collect {} }
        testScheduler.advanceTimeBy(120_000)
        testScheduler.runCurrent()
        assertTrue(core.samples.isEmpty())
        engine.connect()
        assertTrue(engine.controller.start(host, engine.controller.session.value.generation))
        testScheduler.runCurrent()
        assertTrue(engine.status.value is Status.Running)
        // Background with an active rate collector (e.g. visible notification): 1 Hz rates, 60 s usage.
        testScheduler.advanceTimeBy(60_000)
        testScheduler.runCurrent()
        assertEquals(60, core.samples.size)
        assertEquals(1, core.samples.count { it })
        assertEquals(60, api.calls.count { it.path == "/api/v1/runtime" })
        // Foreground with an active rate collector: 1 Hz rates, 5 s usage.
        visible.value = true
        testScheduler.runCurrent()
        testScheduler.advanceTimeBy(60_000)
        testScheduler.runCurrent()
        assertEquals(120, core.samples.size)
        assertEquals(1 + 12, core.samples.count { it })
        assertEquals(120, api.calls.count { it.path == "/api/v1/runtime" })
        visible.value = false
        observer1.cancel()
        observer2.cancel()
        testScheduler.runCurrent()
        testScheduler.advanceTimeBy(5_000)
        testScheduler.runCurrent()
        assertEquals(120, core.samples.size)
        engine.disconnect()
        testScheduler.runCurrent()
        testScheduler.advanceTimeBy(120_000)
        testScheduler.runCurrent()
        assertEquals(120, core.samples.size)
        assertEquals(null, engine.traffic.value)
    }

    @Test
    fun screenOffBackgroundReadsZeroRuntimeJsonAndSamplesUsageAt60s() = runTest {
        val engine = engine()
        engine.connect()
        assertTrue(engine.controller.start(host, engine.controller.session.value.generation))
        testScheduler.runCurrent()
        testScheduler.advanceTimeBy(120_000)
        testScheduler.runCurrent()
        assertEquals(listOf(true, true), core.samples)
        assertTrue(api.calls.none { it.path == "/api/v1/runtime" })
    }

    @Test
    fun showingSamplesUsageAtOnceAndHidingKeepsTheDeadlineOfTheLastSample() = runTest {
        val engine = engine()
        fun start() {
            engine.connect()
            assertTrue(engine.controller.start(host, engine.controller.session.value.generation))
            testScheduler.runCurrent()
        }
        start()
        repeat(4) {
            testScheduler.advanceTimeBy(5_000)
            visible.value = true
            testScheduler.runCurrent()
            visible.value = false
            testScheduler.runCurrent()
        }
        assertEquals("each showing samples the usage at once", List(4) { true }, core.samples)
        testScheduler.advanceTimeBy(59_999)
        testScheduler.runCurrent()
        assertEquals(4, core.samples.size)
        testScheduler.advanceTimeBy(1)
        testScheduler.runCurrent()
        assertEquals(5, core.samples.count { it })
        assertTrue(api.calls.none { it.path == "/api/v1/runtime" })
        engine.disconnect()
        testScheduler.runCurrent()
        start()
        testScheduler.advanceTimeBy(59_999)
        testScheduler.runCurrent()
        assertEquals(5, core.samples.count { it })
        testScheduler.advanceTimeBy(1)
        testScheduler.runCurrent()
        assertEquals(6, core.samples.count { it })
    }
}
