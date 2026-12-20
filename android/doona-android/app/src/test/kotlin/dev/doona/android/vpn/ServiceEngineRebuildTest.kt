package dev.doona.android.vpn

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.data.settings.PerAppSettings
import dev.doona.android.engine.AppPolicy
import dev.doona.android.engine.FailureReason
import dev.doona.android.engine.NetworkState
import dev.doona.android.engine.PerApp
import dev.doona.android.engine.RebuildFailedException
import dev.doona.android.engine.Status
import dev.doona.android.honk.FakeHonk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

/** Hot per-app updates and rebuild failures on a running tunnel, as 依 App reads them. */
@RunWith(AndroidJUnit4::class)
class ServiceEngineRebuildTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val core = FakeCore()
    private val requested = CopyOnWriteArrayList<Long>()

    private val engine by lazy { engine(scope, Dispatchers.IO) }

    private fun engine(scope: CoroutineScope, io: CoroutineDispatcher, ipv6Off: suspend () -> Boolean = { false }): ServiceEngine {
        val opener = CoreOpener(core, { folder.root }, io, testHonkFiles())
        val perAppSettings = PerAppSettings(PerAppSettings.store(scope) { folder.root.resolve("per_app.preferences_pb") })
        val controller = TunnelController(core, opener, { perAppSettings.perApp.first() }, scope, killProcess = {}, endDebugCapture = {}, expireDebugCapture = { null }, ipv6Off = ipv6Off)
        return ServiceEngine(core, opener, controller, perAppSettings, MutableStateFlow(NetworkState()), { requested.add(it) }, { FakeHonk() }, { NoNotices }, io, scope, perAppRetryMs = 50, foreground = MutableStateFlow(false), hasConsent = { true })
    }

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun aSaveWhoseHotPolicyHasNoInstalledAppsIsStoredAndReportsWhyWithTheTunnelStillUp() = runBlocking {
        start(engine, Dispatchers.IO.limitedParallelism(1))
        val saved = PerApp(AppPolicy.OnlyListed, setOf("gone"))
        val failure = engine.setPerApp(saved).exceptionOrNull() as RebuildFailedException
        assertEquals(FailureReason.NoAllowedApps, failure.failure.reason)
        assertEquals("the policy was stored all the same", saved, engine.settings.value.perApp)
        assertTrue(engine.status.value is Status.Running)
    }

    @Test
    fun aRebuildHonkRefusesHoldsTrafficAndConnectRetriesWithoutStartingAService() = runBlocking {
        val refusal = """{"kind":"config_invalid","diagnostics":[]}"""
        start(engine, Dispatchers.IO.limitedParallelism(1))
        core.startError = refusal
        engine.controller.rebuild()
        val held = Status.Failed(FailureReason.StartFailed, trafficHeld = true, captureRequest = requested.single())
        withTimeout(5_000) { engine.status.first { it == held } }
        assertEquals(refusal, engine.controller.session.value.startError)

        core.startError = null
        engine.connect()
        withTimeout(5_000) { engine.status.first { it is Status.Running } }
        assertEquals(1, requested.size)
        assertEquals(
            listOf("replaceAppRoutingPolicy", "start", "stop", "replaceAppRoutingPolicy", "start", "replaceAppRoutingPolicy", "start"),
            core.events,
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun stoppingBeforeHotSyncRunsDoesNotFailTheSave() = runTest {
        val io = StandardTestDispatcher(testScheduler)
        val engine = engine(backgroundScope, io)
        start(engine, io)
        engine.disconnect()
        runCurrent()
        assertEquals(Status.Stopped, engine.status.value)
        assertTrue(engine.setPerApp(PerApp(AppPolicy.ExceptListed, setOf("excluded"))).isSuccess)
    }

    private suspend fun start(engine: ServiceEngine, lane: CoroutineDispatcher) {
        engine.launch(lane)
        withTimeout(5_000) { engine.perAppLoaded.first { it } }
        engine.connect()
        assertTrue(engine.controller.start(fakeHost(), requested.single()))
        withTimeout(5_000) { engine.status.first { it is Status.Running } }
    }
}
