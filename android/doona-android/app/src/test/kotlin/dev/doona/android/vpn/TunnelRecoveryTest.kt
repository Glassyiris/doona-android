package dev.doona.android.vpn

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.engine.AppPolicy
import dev.doona.android.engine.FailureReason
import dev.doona.android.engine.PerApp
import dev.doona.android.engine.Status
import dev.doona.android.report.AppEvents
import dev.doona.android.report.lastVpnStopCause
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class TunnelRecoveryTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Volatile
    private var perApp = PerApp()

    @Volatile
    private var beforePerApp: (() -> Unit)? = null

    private val harness = TunnelHarness(
        { folder.root },
        perApp = {
            beforePerApp?.invoke()
            perApp
        },
        startBoundMs = 300,
        stopDeadlineMs = 200,
    )
    private val core get() = harness.core
    private val host get() = harness.host
    private val controller get() = harness.controller

    @Before
    fun launch() = harness.launch()

    @After
    fun tearDown() = harness.tearDown()

    private suspend fun startRunning(): Status.Running = harness.startRunning()

    @Test
    fun revokeStopsCaptureBeforeTakeoverWaitAndStartCancelsWait() = runBlocking {
        startRunning()
        val tun = host.tuns.single()
        val deciding = CompletableDeferred<Unit>()
        val takeover = CompletableDeferred<Boolean>()
        val cancelled = CompletableDeferred<Unit>()
        controller.revoke(host) {
            deciding.complete(Unit)
            try {
                takeover.await()
            } catch (e: CancellationException) {
                cancelled.complete(Unit)
                throw e
            }
        }
        withTimeout(2_000) { deciding.await() }
        assertEquals(listOf("replaceAppRoutingPolicy", "start", "stop"), core.events)
        assertTrue(tun.closed)

        val next = controller.requestStart()
        assertNotNull(next)
        withTimeout(2_000) { cancelled.await() }
        assertTrue(controller.start(host, checkNotNull(next)))
        harness.awaitStatus { it is Status.Running }
        assertEquals(listOf("replaceAppRoutingPolicy", "start", "stop", "replaceAppRoutingPolicy", "start"), core.events)
    }

    @Test
    fun recoveryBackoffCapsAtTenAttemptsAndResetsAfterStableSession() {
        val backoff = RecoveryBackoff()
        val delays = List(RecoveryBackoff.MAX_RECOVERY_ATTEMPTS) { backoff.nextDelayMs() }
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 60_000L, 60_000L, 60_000L, 60_000L), delays)
        assertNull(backoff.nextDelayMs())

        backoff.resetIfStable(0L, RecoveryBackoff.STABLE_SESSION_MS - 1)
        assertNull(backoff.nextDelayMs())

        backoff.resetIfStable(0L, RecoveryBackoff.STABLE_SESSION_MS)
        assertEquals(1_000L, backoff.nextDelayMs())
    }

    @Test
    fun rebuildPreservesSessionStartedAtMs() = runBlocking {
        val first = startRunning()
        delay(25)
        host.mtu = 1400
        val rebuilt = checkNotNull(controller.rebuild())
        val second = harness.awaitSession { it.generation >= rebuilt && it.status is Status.Running }.status as Status.Running
        assertEquals(first.sinceEpochMs, second.sinceEpochMs)
    }

    @Test
    fun failedRestartOnReplacementTunHoldsTrafficInsteadOfReportingRunning() = runBlocking {
        startRunning()
        val request = controller.currentRequest
        host.mtu = 1400
        core.startError = REFUSAL
        val rebuilt = checkNotNull(controller.rebuild())
        val result = harness.awaitSession { it.generation == rebuilt && it.status != Status.Starting }
        assertEquals(listOf("replaceAppRoutingPolicy", "start", "stop", "replaceAppRoutingPolicy", "start"), core.events)
        assertEquals(Status.Failed(FailureReason.StartFailed, trafficHeld = true, captureRequest = request), result.status)
        assertEquals(listOf(1, 0), host.tuns.map { it.closeCount })
    }

    @Test
    fun startSystemInvokesForegroundOutsideLock() = runBlocking {
        val lockFree = CountDownLatch(1)
        val gen = controller.startSystem(host) {
            Thread {
                controller.currentRequest
                lockFree.countDown()
            }.start()
            assertTrue("foreground() must not run under TunnelController.lock", lockFree.await(2, TimeUnit.SECONDS))
            null
        }
        assertNotNull(gen)
        harness.awaitStatus { it is Status.Running }
        Unit
    }

    @Test
    fun spuriousEofDuringTunReplacementDoesNotFailTheSession() = runBlocking {
        startRunning()
        assertTrue(core.watchEntered.await(3, TimeUnit.SECONDS))
        host.beforeEstablish = {
            core.failure.complete("""{"epoch":1}""")
            Thread.sleep(50)
        }
        host.mtu = 1400
        val rebuilt = checkNotNull(controller.rebuild())
        val after = harness.awaitSession { it.generation >= rebuilt && it.status is Status.Running }
        assertTrue(after.status is Status.Running)
        assertEquals(listOf("replaceAppRoutingPolicy", "start", "stop", "replaceAppRoutingPolicy", "start"), core.events)
    }

    @Test
    fun syncAppRoutingFailOnNoAllowedClosesWithGenerationFencingAndStopCause() = runBlocking {
        startRunning()
        val running = controller.session.value
        AppEvents.clear()
        perApp = PerApp(AppPolicy.OnlyListed, setOf("gone.app"))
        controller.syncAppRouting(failOnNoAllowed = true)
        val failed = harness.awaitSession { it.generation > running.generation && it.status is Status.Failed }
        assertEquals(Status.Failed(FailureReason.NoAllowedApps), failed.status)
        assertEquals("EngineFailure", lastVpnStopCause(AppEvents.snapshot()))
        assertEquals(listOf("replaceAppRoutingPolicy", "start", "stop"), core.events)
        assertTrue(host.tuns.single().closed)

        // A concurrent stop() ahead of NoAllowedApps is not clobbered by the stale sync.
        perApp = PerApp()
        startRunning()
        AppEvents.clear()
        perApp = PerApp(AppPolicy.OnlyListed, setOf("gone.app"))
        beforePerApp = {
            beforePerApp = null
            controller.stop()
        }
        controller.syncAppRouting(failOnNoAllowed = true)
        val stopped = harness.awaitStatus(Status::ended)
        assertEquals(Status.Stopped, stopped)
        assertEquals("InApp", lastVpnStopCause(AppEvents.snapshot()))
    }

    @Test
    fun failedEstablishWithConcurrentCoreDeathStopsDeadCoreInsteadOfStayingRunning() = runBlocking {
        startRunning()
        assertTrue(core.watchEntered.await(3, TimeUnit.SECONDS))
        val watcherExited = CountDownLatch(1)
        core.beforeWatcherExit = { watcherExited.countDown() }
        host.beforeEstablish = {
            core.failure.complete("""{"epoch":1}""")
            assertTrue(watcherExited.await(3, TimeUnit.SECONDS))
            Thread.sleep(50)
        }
        host.establishAllowed = false
        host.mtu = 1400
        val rebuilt = checkNotNull(controller.rebuild())
        val failed = harness.awaitSession { it.generation >= rebuilt && it.status is Status.Failed }
        assertEquals(Status.Failed(FailureReason.VpnNotEstablished, trafficHeld = true, captureRequest = failed.request), failed.status)
        assertEquals(listOf("replaceAppRoutingPolicy", "start", "stop"), core.events)
        assertEquals(listOf(0), host.tuns.map { it.closeCount })
    }

    @Test
    fun failedEstablishRestartsInactiveWatcherSoLaterCoreDeathIsCaught() = runBlocking {
        startRunning()
        assertTrue(core.watchEntered.await(3, TimeUnit.SECONDS))
        val watcherExited = CountDownLatch(1)
        core.beforeWatcherExit = { watcherExited.countDown() }
        core.failure.complete("")
        assertTrue(watcherExited.await(3, TimeUnit.SECONDS))
        delay(50)
        core.beforeWatcherExit = {}
        core.failure = CompletableDeferred()
        host.establishAllowed = false
        host.mtu = 1400
        val rebuilt = checkNotNull(controller.rebuild())
        val kept = harness.awaitSession { it.generation >= rebuilt && it.status is Status.Running }
        assertEquals(FailureReason.VpnNotEstablished, (kept.status as Status.Running).rebuildFailure?.reason)

        core.failure.complete("""{"epoch":1}""")
        val failed = harness.awaitStatus { it is Status.Failed }
        assertEquals(Status.Failed(FailureReason.CoreStopped, trafficHeld = true, captureRequest = kept.request), failed)
    }

    @Test
    fun aSystemStartHonkRefusedForItsConfigurationIsNotRetriedButOneThatThrewIs() = runBlocking {
        core.startError = REFUSAL
        assertNotNull(controller.startSystem(host))
        harness.awaitStatus { it is Status.Failed }
        assertFalse(controller.session.value.recovering)

        core.startError = null
        core.startThrows = IllegalStateException("internal")
        assertNotNull(controller.startSystem(FakeHost()))
        assertTrue(harness.awaitSession { it.recovering }.status is Status.Failed)
        controller.stop()
    }

    @Test
    fun aSystemStartHonkRefusedForAPassingReasonIsRetried() = runBlocking {
        core.startError = """{"kind":"tunnel_io"}"""
        assertNotNull(controller.startSystem(host))
        assertTrue(harness.awaitSession { it.recovering }.status is Status.Failed)
        controller.stop()
    }

    @Test
    fun aRebuildWaitsForThePreviousFailureWatcherToExit() = runBlocking {
        startRunning()
        assertTrue(core.watchEntered.await(3, TimeUnit.SECONDS))
        val exit = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        core.beforeWatcherExit = { stopped.countDown().also { exit.await() } }
        host.mtu = 1400
        try {
            controller.rebuild()
            assertTrue(stopped.await(3, TimeUnit.SECONDS))
            assertEquals(1, core.starts.size)
            assertEquals("the new tun is up before the old capture ends", 2, host.tuns.size)
        } finally {
            exit.countDown()
        }
        harness.awaitStatus { it is Status.Running }
        assertEquals(2, core.starts.size)
    }

    private companion object {
        const val REFUSAL = """{"kind":"config_invalid","diagnostics":[]}"""
    }
}
