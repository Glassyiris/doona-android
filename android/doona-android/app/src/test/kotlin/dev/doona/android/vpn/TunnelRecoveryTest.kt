package dev.doona.android.vpn

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.engine.AppPolicy
import dev.doona.android.engine.PerApp
import dev.doona.android.engine.Status
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val core = FakeCore()
    private val host = FakeHost()

    @Volatile
    private var perApp = PerApp()

    private val controller = TunnelController(
        core = core,
        opener = CoreOpener(core, { folder.root }, Dispatchers.IO, testHonkFiles()),
        perApp = { perApp },
        scope = scope,
        killProcess = { error("unexpected watchdog") },
        endDebugCapture = {},
        expireDebugCapture = { null },
        startBoundMs = 300,
        stopDeadlineMs = 200,
    )
    private val lane = scope.launch(Dispatchers.IO.limitedParallelism(1)) { controller.run() }

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        withTimeout(5_000) { lane.join() }
    }

    private suspend fun startRunning(): Status.Running {
        assertTrue(controller.start(host, checkNotNull(controller.requestStart())))
        return withTimeout(5_000) { controller.status.first { it is Status.Running } as Status.Running }
    }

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
        assertEquals(listOf("start", "stop"), core.events)
        assertTrue(tun.closed)

        val next = controller.requestStart()
        assertNotNull(next)
        withTimeout(2_000) { cancelled.await() }
        assertTrue(controller.start(host, checkNotNull(next)))
        withTimeout(5_000) { controller.status.first { it is Status.Running } }
        assertEquals(listOf("start", "stop", "start"), core.events)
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
        perApp = PerApp(AppPolicy.ExceptListed, setOf(FakeHost.FIREFOX))
        val rebuilt = checkNotNull(controller.rebuild())
        val second = withTimeout(5_000) {
            controller.session.first { it.generation >= rebuilt && it.status is Status.Running }.status as Status.Running
        }
        assertEquals(first.sinceEpochMs, second.sinceEpochMs)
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
        withTimeout(5_000) { controller.status.first { it is Status.Running } }
    }

    @Test
    fun spuriousEofDuringTunReplacementDoesNotFailTheSession() = runBlocking {
        startRunning()
        assertTrue(core.watchEntered.await(3, TimeUnit.SECONDS))
        host.beforeEstablish = {
            core.failure.complete("""{"epoch":1}""")
            Thread.sleep(50)
        }
        perApp = PerApp(AppPolicy.ExceptListed, setOf(FakeHost.FIREFOX))
        val rebuilt = checkNotNull(controller.rebuild())
        val after = withTimeout(5_000) { controller.session.first { it.generation >= rebuilt && it.status is Status.Running } }
        assertTrue(after.status is Status.Running)
        assertEquals(listOf("start", "stop", "start"), core.events)
    }
}
