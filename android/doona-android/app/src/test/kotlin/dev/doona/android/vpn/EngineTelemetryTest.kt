package dev.doona.android.vpn

import android.app.Application
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.app.FakeEngineApplication
import dev.doona.android.data.settings.LogLevelController
import dev.doona.android.data.settings.PerAppSettings
import dev.doona.android.engine.AppPolicy
import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import dev.doona.android.engine.FailureReason
import dev.doona.android.engine.Mode
import dev.doona.android.engine.NetworkState
import dev.doona.android.engine.NetworkTransport
import dev.doona.android.engine.PerApp
import dev.doona.android.engine.Status
import dev.doona.android.engine.Traffic
import dev.doona.android.feature.settings.RvLogLevel
import dev.doona.android.report.AppEvents
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.io.IOException
import java.net.InetAddress

@OptIn(ExperimentalCoroutinesApi::class)
// The real application would start an engine whose own default-network callback shows up in the callback assertions.
@Config(application = FakeEngineApplication::class)
@RunWith(AndroidJUnit4::class)
class EngineTelemetryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val core = FakeCore()

    private lateinit var activeEngine: ServiceEngine

    @Test
    fun recoveryGrowsAcrossFailedStartsAndRepeatedDeathsAndCapsTheDelay() = runTest {
        val engine = engine()
        var starts = 0
        core.onStart = {
            if (++starts == 2) throw IllegalStateException("internal")
        }
        val service = ServiceSession(engine.controller)
        backgroundScope.launch { service.follow { engine.controller.release(host) } }
        assertTrue(service.startSystem(host) { error("Unexpected cancellation") })
        runCurrent()
        assertTrue(engine.status.value is Status.Running)

        reportDeadCore()
        assertEquals(Status.Failed(FailureReason.CoreStopped), engine.status.value)

        awaitRetry(engine, 1_000)
        assertEquals(2, starts)
        assertEquals(Status.Failed(FailureReason.StartFailed, ErrorCode.Internal), engine.status.value)
        awaitRetry(engine, 2_000)
        assertEquals(3, starts)
        assertTrue(engine.status.value is Status.Running)

        listOf(4_000L, 8_000L, 16_000L, 32_000L, 60_000L, 60_000L).forEachIndexed { index, wait ->
            reportDeadCore()
            assertEquals(Status.Failed(FailureReason.CoreStopped), engine.status.value)
            awaitRetry(engine, wait)
            assertEquals(4 + index, starts)
            assertTrue(engine.status.value is Status.Running)
        }
    }

    @Test
    fun sixtySecondsRunningResetsTheNextRecoveryDelay() = runTest {
        val engine = engine()
        assertTrue(engine.controller.startSystem(host) { error("Unexpected cancellation") } != null)
        runCurrent()
        reportDeadCore()
        awaitRetry(engine, 1_000)
        assertTrue(engine.status.value is Status.Running)

        advanceTimeBy(60_000)
        runCurrent()
        reportDeadCore()
        assertEquals(Status.Failed(FailureReason.CoreStopped), engine.status.value)
        awaitRetry(engine, 1_000)
        assertTrue(engine.status.value is Status.Running)
    }

    @Test
    fun anEmptyAllowListDoesNotRecover() = runTest {
        val engine = engine(perApp = PerApp(AppPolicy.OnlyListed))
        assertPermanentSystemFailure(engine, FailureReason.NoAllowedApps)
    }

    @Test
    fun incompatibleCoreNeverEntersSystemBackoff() = runTest {
        core.openError = UnsatisfiedLinkError()
        assertPermanentSystemFailure(engine(), FailureReason.IncompatibleCore)
        assertEquals(1, core.opens.size)
    }

    private fun TestScope.assertPermanentSystemFailure(engine: ServiceEngine, reason: FailureReason) {
        assertTrue(engine.controller.startSystem(host) { error("The service stops after reporting the failure") } != null)
        runCurrent()
        val failed = engine.controller.session.value
        assertEquals(Status.Failed(reason), failed.status)
        assertFalse(failed.recovering)
        advanceTimeBy(60_001)
        runCurrent()
        assertEquals(failed, engine.controller.session.value)
    }

    private fun TestScope.awaitRetry(engine: ServiceEngine, wait: Long) {
        val failure = engine.controller.session.value
        advanceTimeBy(wait - 1)
        runCurrent()
        assertEquals(failure, engine.controller.session.value)
        advanceTimeBy(1)
        runCurrent()
    }

    @Test
    fun manualStopCancelsPendingSystemRecoveryAndRedelivery() = runTest {
        val engine = engine()
        var starts = 0
        var redeliveryCancelled = false
        core.onStart = { starts++ }
        assertTrue(engine.controller.startSystem(host) { redeliveryCancelled = true } != null)
        runCurrent()
        reportDeadCore()
        assertEquals(Status.Failed(FailureReason.CoreStopped), engine.status.value)

        engine.disconnect()
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(Status.Stopped, engine.status.value)
        assertEquals(1, starts)
        assertTrue(redeliveryCancelled)
    }

    @Test
    fun revocationDuringBackoffPreventsAnotherStart() = runTest {
        val engine = engine()
        var starts = 0
        var cancelled = false
        core.onStart = { starts++ }
        assertTrue(engine.controller.startSystem(host) { cancelled = true } != null)
        runCurrent()
        reportDeadCore()

        engine.controller.revoke(host)
        advanceTimeBy(60_001)
        runCurrent()
        assertEquals(Status.Failed(FailureReason.Revoked), engine.status.value)
        assertEquals(1, starts)
        assertTrue(cancelled)
    }

    @Test
    fun connectDuringBackoffQueuesOneStartOnTheExistingSystemService() = runTest {
        val engine = engine()
        var starts = 0
        core.onStart = { starts++ }
        assertTrue(engine.controller.startSystem(host) { error("Unexpected cancellation") } != null)
        runCurrent()
        reportDeadCore()

        engine.connect()
        runCurrent()
        assertEquals(2, starts)
        assertTrue(engine.status.value is Status.Running)
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(2, starts)
    }

    @Test
    fun aFailedManualSessionDoesNotRestart() = runTest {
        val engine = engine()
        var starts = 0
        core.onStart = { starts++ }
        start(engine)
        reportDeadCore()
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(Status.Failed(FailureReason.CoreStopped), engine.status.value)
        assertEquals(1, starts)
    }

    private fun TestScope.reportDeadCore() {
        activeEngine.controller.coreStopped(activeEngine.controller.session.value)
        runCurrent()
    }

    @Test
    fun stoppingARunningTunnelEndsDebugCapture() = runTest {
        lateinit var logLevels: LogLevelController
        val engine = engine { logLevels.endCapture() }
        logLevels = levelsController()
        start(engine)
        logLevels.set(RvLogLevel.Debug).getOrThrow()

        engine.disconnect()
        runCurrent()

        assertEquals(Status.Stopped, engine.status.value)
        assertEquals(RvLogLevel.Info, logLevels.level.value)
        assertEquals(RvLogLevel.Info, applied.last())
    }

    @Test
    fun revokingTheTunnelEndsDebugCapture() = runTest {
        lateinit var levels: LogLevelController
        val engine = engine { levels.endCapture() }
        levels = levelsController()
        start(engine)
        levels.set(RvLogLevel.Debug).getOrThrow()

        engine.controller.revoke(host)
        runCurrent()

        assertEquals(Status.Failed(FailureReason.Revoked), engine.status.value)
        assertEquals(RvLogLevel.Info, levels.level.value)
        assertEquals(RvLogLevel.Info, applied.last())
    }

    @Test
    fun aFailedStartEndsDebugCapture() = runTest {
        lateinit var levels: LogLevelController
        val engine = engine { levels.endCapture() }
        levels = levelsController()
        levels.set(RvLogLevel.Debug).getOrThrow()
        core.onStart = { throw IllegalStateException("no_nodes") }

        engine.connect()
        assertTrue(engine.controller.start(host, engine.controller.session.value.generation))
        runCurrent()

        assertTrue(engine.status.value is Status.Failed)
        assertEquals(RvLogLevel.Info, levels.level.value)
        assertEquals(RvLogLevel.Info, applied.last())
    }

    private val applied = mutableListOf<RvLogLevel>()

    private fun TestScope.levelsController() = LogLevelController({
        applied += it
        Result.success(Unit)
    }, backgroundScope) { testScheduler.currentTime }

    @Test
    fun pendingNetworkBeforeFailedOpenReachesRetriedStandby() = runTest {
        core.openError = IOException("failed import")
        val engine = engine()
        val network = dev.doona.android.data.network.UnderlyingNetwork(123, listOf("192.0.2.54:53"))
        engine.controller.networkChanged(network)
        runCurrent()
        assertTrue(core.changes.isEmpty())
        core.openError = null
        open.ensureOpen()
        runCurrent()
        assertEquals(listOf(network.dnsJson), core.changes)
    }

    private lateinit var open: CoreOpener

    private fun TestScope.start(engine: ServiceEngine) {
        engine.connect()
        assertTrue(engine.controller.start(host, engine.controller.session.value.generation))
        runCurrent()
        assertTrue(engine.status.value is Status.Running)
    }

    private fun TestScope.engine(
        connectivity: ConnectivityManager? = null,
        perApp: PerApp = PerApp(),
        expireDebugCapture: () -> Job? = { null },
        endDebugCapture: () -> Unit = {},
    ): ServiceEngine {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val opener = testOpener(core, folder.root, dispatcher).also { open = it }
        val settings = PerAppSettings(PerAppSettings.store(backgroundScope) { folder.root.resolve("per_app.preferences_pb") })
        val controller = TunnelController(
            core,
            opener,
            { perApp },
            backgroundScope,
            killProcess = { error("Unexpected timeout") },
            endDebugCapture = endDebugCapture,
            expireDebugCapture = expireDebugCapture,
            clock = { testScheduler.currentTime },
        )
        return ServiceEngine(core, opener, controller, settings, MutableStateFlow(NetworkState()), { true }, dispatcher, backgroundScope, MutableStateFlow(false), clock = { testScheduler.currentTime })
            .also {
                activeEngine = it
                it.launch(dispatcher, connectivity)
            }
    }

    private val host = TestHost()

    private class TestHost : TunHost {
        override val selfPackage = "dev.doona.android"

        override fun installed(packages: Set<String>) = packages

        override val protector = SocketProtector { true }

        override fun underlyingNetwork() = dev.doona.android.data.network.UnderlyingNetwork(null, emptyList())

        override fun establish(routing: AppRouting, mtu: Int) = object : Tun {
            override val fd = 3

            override fun close() = Unit
        }
    }
}
