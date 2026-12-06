package dev.doona.android.vpn

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.data.network.BootstrapDns
import dev.doona.android.engine.AppPolicy
import dev.doona.android.engine.FailureReason
import dev.doona.android.engine.PerApp
import dev.doona.android.engine.Status
import dev.doona.android.report.AppEvents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Real threads, as on the phone: the core blocks the controller's thread while the test acts from another. */
@RunWith(AndroidJUnit4::class)
// Keep native-core startup in DoonaApplication from adding unrelated entries to AppEvents.
@Config(application = Application::class)
class TunnelControllerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val core = FakeCore()
    private val host = FakeHost()

    @Volatile
    private var perApp = PerApp()

    @Volatile
    private var perAppError: IOException? = null
    private val killed = CountDownLatch(1)
    private val controller = TunnelController(
        core = core,
        opener = CoreOpener(core, { folder.root }, Dispatchers.IO, testHonkFiles()),
        perApp = { perAppError?.let { throw it } ?: perApp },
        scope = scope,
        killProcess = { killed.countDown() },
        endDebugCapture = {},
        expireDebugCapture = { null },
        startBoundMs = 300,
        stopDeadlineMs = 200,
    )
    private lateinit var lane: Job
    private val seen = CopyOnWriteArrayList<Status>()

    @Before
    fun launch() {
        lane = scope.launch(Dispatchers.IO.limitedParallelism(1)) { controller.run() }
        scope.launch(Dispatchers.Unconfined) { controller.status.collect { seen += it } }
    }

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        withTimeout(5_000) { lane.join() }
    }

    private fun awaitStatus(predicate: (Status) -> Boolean): Status =
        runBlocking { withTimeout(5_000) { controller.status.first(predicate) } }

    private fun start() = assertTrue(controller.start(host, checkNotNull(controller.requestStart())))

    private fun startRunning(): Status.Running {
        start()
        return awaitStatus { it is Status.Running } as Status.Running
    }

    @Test
    fun startLendsTheTunAndPublishesRunning() {
        startRunning()
        assertEquals(listOf("start"), core.events)
        assertEquals(listOf(AppRouting.Exclude(setOf(SELF))), host.routings)
        assertTrue(host.tuns.single().closed)
        assertEquals("bootstrap DNS read before establish", FakeCore.Start(40, TunRoutes.MTU, "192.168.8.1:53"), core.starts.single())
    }

    @Test
    fun cancellingWhileNativeStartReturnsSuccessStopsTheCore() = runBlocking {
        val release = CountDownLatch(1)
        core.startGate = release
        start()
        try {
            assertTrue(core.startEntered.await(5, TimeUnit.SECONDS))
            lane.cancel()
        } finally {
            release.countDown()
        }
        withTimeout(5_000) { lane.join() }
        assertEquals(listOf("start", "stop"), core.events)
        assertTrue(host.tuns.single().closed)
    }

    @Test
    fun theTunAndTheCoreTakeTheHostsMtu() {
        host.mtu = 1400
        startRunning()
        assertEquals(listOf(1400), host.mtus)
        assertEquals(1400, core.starts.single().mtu)
    }

    @Test
    fun revokeDuringABlockedStartStopsTheLateSuccess() {
        val release = CountDownLatch(1)
        core.startGate = release
        start()
        assertTrue(core.startEntered.await(5, TimeUnit.SECONDS))

        controller.revoke(host)
        assertTrue(Status.Stopping in seen)
        release.countDown()

        assertEquals(Status.Failed(FailureReason.Revoked), awaitStatus(Status::ended))
        assertEquals(listOf("start", "stop"), core.events)
        assertTrue(host.tuns.single().closed)
        assertFalse(seen.any { it is Status.Running })
    }

    @Test
    fun revocationFailsARunningTunnelButLeavesAnExplicitStopStopped() {
        startRunning()
        controller.revoke(host)
        assertEquals(Status.Failed(FailureReason.Revoked), awaitStatus(Status::ended))

        startRunning()
        controller.stop()
        controller.revoke(host)
        assertEquals(Status.Stopped, awaitStatus(Status::ended))
    }

    @Test
    fun revokeFromAnotherHostLeavesTheOwnersTunnelRunning() {
        val running = startRunning()
        controller.revoke(FakeHost())
        assertEquals(running, controller.status.value)
    }

    @Test
    fun aStartHonkRefusedIsReportedOnceWithItsErrorAndClosesTheTun() {
        core.startError = REFUSAL
        start()
        assertEquals(Status.Failed(FailureReason.StartFailed), awaitStatus { it is Status.Failed })
        assertEquals("""{"kind":"config_invalid","diagnostics":[]}""", controller.session.value.startError)
        assertEquals(listOf("start"), core.events)
        assertTrue(host.tuns.single().closed)
        assertFalse(seen.any { it is Status.Running })

        core.startError = null
        startRunning()
        assertNull(controller.session.value.startError)
    }

    @Test
    fun aFailedStatusObserverSeesTheRefusedSessionAndItsStartError() = runBlocking {
        // Resume inside the status setter so a later session write cannot race ahead of this read.
        val observed = async(Executor { it.run() }.asCoroutineDispatcher()) {
            controller.status.first { it is Status.Failed }
            controller.session.value
        }
        core.startError = REFUSAL
        start()
        val session = withTimeout(5_000) { observed.await() }
        assertEquals(Status.Failed(FailureReason.StartFailed), session.status)
        assertEquals("""{"kind":"config_invalid","diagnostics":[]}""", session.startError)
    }

    @Test
    fun aSystemStartHonkRefusedIsNotRetriedButOneThatThrewIs() {
        core.startError = REFUSAL
        assertNotNull(controller.startSystem(host) {})
        awaitStatus { it is Status.Failed }
        assertFalse(controller.session.value.recovering)

        core.startError = null
        core.startThrows = IllegalStateException("internal")
        assertNotNull(controller.startSystem(FakeHost()) {})
        assertTrue(runBlocking { withTimeout(5_000) { controller.session.first { it.recovering } } }.status is Status.Failed)
        controller.stop()
    }

    @Test
    fun anAndroidFailureWhileBuildingTheTunCarriesNoCoreCode() {
        // The message is a core code, but it comes from the system, not from the core.
        host.establishError = IllegalStateException("no_nodes")
        start()
        assertEquals(Status.Failed(FailureReason.StartFailed), awaitStatus { it is Status.Failed })
        assertTrue(core.events.isEmpty())
    }

    @Test
    fun aMissingLibraryIsIncompatible() {
        core.startThrows = UnsatisfiedLinkError("start")
        start()
        assertEquals(Status.Failed(FailureReason.IncompatibleCore), awaitStatus { it is Status.Failed })
        assertTrue(host.tuns.single().closed)
    }

    @Test
    fun aRebuildWaitsForThePreviousFailureWatcherToExit() {
        startRunning()
        assertTrue(core.watchEntered.await(3, TimeUnit.SECONDS))
        val exit = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        core.beforeWatcherExit = {
            stopped.countDown()
            exit.await()
        }
        try {
            controller.rebuild()
            assertTrue(stopped.await(3, TimeUnit.SECONDS))
            assertEquals(1, core.starts.size)
        } finally {
            exit.countDown()
        }
        awaitStatus { it is Status.Running }
        assertEquals(2, core.starts.size)
    }

    @Test
    fun aStopPastTheDeadlineEndsTheProcess() {
        startRunning()
        val release = CountDownLatch(1)
        core.stopGate = release
        controller.stop()
        assertTrue(killed.await(5, TimeUnit.SECONDS))
        release.countDown()
    }

    @Test
    fun aStopThatLeavesHonkFailedEndsTheProcess() {
        startRunning()
        core.stopState = HonkState.FAILED
        controller.stop()
        assertTrue(killed.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("start", "stop"), core.events)
        assertEquals(Status.Stopping, controller.status.value)
    }

    @Test
    fun aStopDuringAStartWhoseNativeCallSucceedsLateStopsHonk() {
        val release = CountDownLatch(1)
        core.startGate = release
        start()
        assertTrue(core.startEntered.await(5, TimeUnit.SECONDS))
        controller.stop()
        release.countDown()
        assertEquals(Status.Stopped, awaitStatus(Status::ended))
        assertEquals(listOf("start", "stop"), core.events)
        assertTrue(host.tuns.single().closed)
        assertFalse(seen.any { it is Status.Running })
        assertFalse(killed.await(700, TimeUnit.MILLISECONDS))
    }

    @Test
    fun eachNewDefaultNetworkReachesHonkEvenWithTheSameOrNoResolvers() {
        startRunning()
        // The network the start read: nothing new.
        controller.refreshBootstrapDns(5, listOf("192.168.8.1:53"))
        // Another network with the same resolvers, as the first report after a start on the old one.
        controller.refreshBootstrapDns(6, listOf("192.168.8.1:53"))
        controller.refreshBootstrapDns(7, emptyList())
        controller.refreshBootstrapDns(7, emptyList())
        controller.refreshBootstrapDns(7, listOf("[fe80::1%3]:53", "192.168.8.1:53"))
        // The same network losing its resolvers for a moment keeps the ones honk has.
        controller.refreshBootstrapDns(7, emptyList())
        controller.refreshBootstrapDns(8, listOf("10.0.0.1:53"))
        awaitNetworks(4)
        assertEquals(listOf("192.168.8.1:53", "", "[fe80::1%3]:53,192.168.8.1:53", "10.0.0.1:53"), core.networks)
    }

    @Test
    fun noNetworkReachesHonkWhileNoTunnelRuns() {
        controller.refreshBootstrapDns(5, listOf("192.168.8.1:53"))
        controller.refreshBootstrapDns(6, listOf("10.0.0.1:53"))
        // Taken in order: once running, the reports before the start were handled.
        startRunning()
        controller.stop()
        awaitStatus { it == Status.Stopped }
        controller.refreshBootstrapDns(8, listOf("10.0.0.2:53"))
        host.network = BootstrapDns(8, listOf("10.0.0.2:53"))
        startRunning()
        assertEquals(emptyList<String>(), core.networks)
        assertEquals(listOf("192.168.8.1:53", "10.0.0.2:53"), core.starts.map { it.dns })
    }

    @Test
    fun aStartThatThrowsStopsHonkBeforeItIsShownFailed() {
        core.startThrows = IllegalStateException("jni")
        start()
        assertEquals(Status.Failed(FailureReason.StartFailed), awaitStatus(Status::ended))
        assertEquals(listOf("start", "stop"), core.events)
        assertTrue(host.tuns.single().closed)
        assertFalse(killed.await(300, TimeUnit.MILLISECONDS))
    }

    private fun awaitNetworks(count: Int) = runBlocking { withTimeout(5_000) { while (core.networks.size < count) delay(10) } }

    @Test
    fun aPromptStopDoesNotEndTheProcess() {
        startRunning()
        controller.stop()
        awaitStatus { it == Status.Stopped }
        // Past both the stop deadline and the start bound plus the stop deadline.
        assertFalse(killed.await(700, TimeUnit.MILLISECONDS))
    }

    @Test
    fun aStopThatEndsAsItsDeadlinePassesDoesNotEndTheProcess() {
        startRunning()
        // Runs inside the publication of Stopped and holds the runner there past the start bound plus the stop deadline.
        scope.launch(Dispatchers.Unconfined) {
            controller.status.first { it == Status.Stopped }
            Thread.sleep(900)
        }
        controller.stop()
        awaitStatus { it == Status.Stopped }
        assertFalse(killed.await(1_000, TimeUnit.MILLISECONDS))
    }

    @Test
    fun aStopDuringAStartThatNeverReturnsEndsTheProcess() {
        val release = CountDownLatch(1)
        core.startGate = release
        start()
        assertTrue(core.startEntered.await(5, TimeUnit.SECONDS))
        controller.stop()
        assertTrue(killed.await(5, TimeUnit.SECONDS))
        release.countDown()
    }

    @Test
    fun aThrowingStopEndsTheProcessInsteadOfReportingStopped() {
        startRunning()
        AppEvents.clear()
        core.stopThrows = IllegalStateException("internal")
        controller.stop()
        assertTrue(killed.await(5, TimeUnit.SECONDS))
        assertEquals(Status.Stopping, controller.status.value)
        assertFalse(seen.dropWhile { it !is Status.Running }.contains(Status.Stopped))
        val entries = AppEvents.snapshot().map { it.text }.filter { it.startsWith("command=stop") || it.startsWith("stop ") }
        assertEquals(listOf("command=stop phase=complete outcome=failed code=Internal"), entries)
    }

    @Test
    fun onlyListedWithNoInstalledAppIsRefused() {
        perApp = PerApp(AppPolicy.OnlyListed, setOf("gone.app"))
        start()
        assertEquals(Status.Failed(FailureReason.NoAllowedApps), awaitStatus { it is Status.Failed })
        assertTrue(host.routings.isEmpty())
        assertTrue(core.events.isEmpty())
    }

    @Test
    fun rebuildEstablishesANewTunWithTheNewPolicy() {
        startRunning()
        perApp = PerApp(AppPolicy.ExceptListed, setOf(FIREFOX))
        controller.rebuild()
        assertTrue(Status.Starting in seen.dropWhile { it !is Status.Running })
        awaitStatus { it is Status.Running }
        assertEquals(listOf("start", "stop", "start"), core.events)
        assertEquals(AppRouting.Exclude(setOf(FIREFOX, SELF)), host.routings.last())
        assertTrue(host.tuns.all { it.closed })
    }

    @Test
    fun rebuildToAnEmptyAllowListFailsInsteadOfCapturingEveryApp() {
        startRunning()
        perApp = PerApp(AppPolicy.OnlyListed, setOf("gone.app"))
        controller.rebuild()
        assertEquals(Status.Failed(FailureReason.NoAllowedApps), awaitStatus { it is Status.Failed })
        assertEquals(listOf("start", "stop"), core.events)
        assertEquals(1, host.routings.size)
    }

    @Test
    fun anUnreadablePolicyFailsTheStartBeforeTheTunIsBuilt() {
        perAppError = IOException("corrupt")
        start()
        assertEquals(Status.Failed(FailureReason.StartFailed), awaitStatus { it is Status.Failed })
        assertTrue(host.routings.isEmpty())
        assertTrue(core.events.isEmpty())
    }

    @Test
    fun aCoreFoundUnusableLateLeavesTheSessionsStatus() {
        // The session's generation already ended with Stopped; a second terminal status would end it twice.
        startRunning()
        controller.stop()
        awaitStatus { it == Status.Stopped }
        controller.unavailable(FailureReason.StartFailed)
        assertEquals(Status.Stopped, controller.status.value)
    }

    @Test
    fun aDeadDataPathFailsTheSessionItWasSeenIn() {
        val running = startRunning()
        val session = runBlocking { withTimeout(5_000) { controller.session.first { it.status == running } } }
        controller.coreStopped(session.copy(generation = session.generation - 1))
        assertEquals(running, controller.status.value)

        controller.coreStopped(session)
        assertEquals(Status.Failed(FailureReason.CoreStopped), awaitStatus { it is Status.Failed })
        assertEquals(listOf("start", "stop"), core.events)
    }

    @Test
    fun aSecondStartWhileStartingIsIgnored() {
        val release = CountDownLatch(1)
        core.startGate = release
        val requested = checkNotNull(controller.requestStart())
        assertTrue(controller.start(host, requested))
        assertNull(controller.requestStart())
        assertFalse(controller.start(host, requested))
        release.countDown()
        awaitStatus { it is Status.Running }
        assertEquals(1, host.routings.size)
    }

    @Test
    fun aStartThatArrivesAfterADisconnectIsIgnored() {
        val requested = checkNotNull(controller.requestStart())
        assertEquals(Status.Starting, controller.status.value)
        controller.stop()
        assertFalse(controller.start(host, requested))
        awaitStatus { it == Status.Stopped }
        assertTrue(host.routings.isEmpty())
    }

    @Test
    fun aStaleServiceGoingAwayLeavesTheNextStart() {
        // A start cancelled before its intent arrives; its service stops itself, and the user connects again before
        // Android destroys that service.
        val stale = checkNotNull(controller.requestStart())
        controller.stop()
        awaitStatus { it == Status.Stopped }
        val staleHost = FakeHost()
        assertFalse(controller.start(staleHost, stale))
        val next = checkNotNull(controller.requestStart())
        controller.release(staleHost)
        assertEquals(Status.Starting, controller.status.value)
        assertTrue(controller.start(host, next))
        awaitStatus { it is Status.Running }
    }

    @Test
    fun theServiceGoingAwayStopsTheSessionItTook() {
        startRunning()
        controller.release(host)
        awaitStatus { it == Status.Stopped }
        assertEquals(listOf("start", "stop"), core.events)
    }

    @Test
    fun abandoningAStartLeavesANewerOneAndOneTheServiceTook() {
        val abandoned = checkNotNull(controller.requestStart())
        controller.stop()
        val next = checkNotNull(controller.requestStart())
        controller.abandon(abandoned)
        assertEquals(Status.Starting, controller.status.value)
        assertTrue(controller.start(host, next))
        controller.abandon(next)
        awaitStatus { it is Status.Running }
    }

    @Test
    fun aRebuildBeforeTheServiceTakesTheStartLeavesTheRequest() {
        val requested = checkNotNull(controller.requestStart())
        controller.rebuild()
        assertTrue(controller.start(host, requested))
        awaitStatus { it is Status.Running }
    }

    @Test
    fun theServiceEndsEachSessionItStartedThoughItLooksLate() {
        perApp = PerApp(AppPolicy.OnlyListed, setOf("gone.app"))
        val session = ServiceSession(controller)
        val ended = CopyOnWriteArrayList<Status>()
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { main ->
            scope.launch(main) { session.follow { ended += it.status } }
            repeat(2) { round ->
                // The start fails while the main thread is still busy, so the service never sees Starting; the second
                // failure also equals the first.
                runBlocking(main) {
                    session.start(host, checkNotNull(controller.requestStart()))
                    awaitStatus { it is Status.Failed }
                }
                runBlocking { withTimeout(5_000) { while (ended.size <= round) delay(10) } }
            }
        }
        assertEquals(List(2) { Status.Failed(FailureReason.NoAllowedApps) }, ended)
    }

    private class FakeTun(override val fd: Int) : Tun {
        @Volatile var closed = false

        override fun close() {
            closed = true
        }
    }

    private class FakeHost : TunHost {
        override val selfPackage = SELF
        override var mtu = TunRoutes.MTU
        override val protector = SocketProtector { true }
        val routings = CopyOnWriteArrayList<AppRouting>()
        val mtus = CopyOnWriteArrayList<Int>()
        val tuns = CopyOnWriteArrayList<FakeTun>()

        /** What the system's `Builder.establish()` throws, if anything. */
        @Volatile var establishError: Throwable? = null

        override fun installed(packages: Set<String>) = packages intersect setOf(FIREFOX)

        /** The default network the service reads at a start. */
        @Volatile var network = BootstrapDns(5, listOf("192.168.8.1:53"))

        override fun bootstrapDns() = network

        override fun establish(routing: AppRouting, mtu: Int): Tun {
            establishError?.let { throw it }
            routings += routing
            mtus += mtu
            return FakeTun(fd = 40 + tuns.size).also { tuns += it }
        }
    }

    private companion object {
        const val SELF = "dev.doona.android"
        const val FIREFOX = "org.mozilla.firefox"
        const val REFUSAL = """{"kind":"config_invalid","message":"fetch https://sub.example.net/api?token=tk_5ecret failed"}"""
    }

    @Test
    fun notificationCoordinatesRejectUnsafeBasenamesAndKeepTheLine() {
        for (name in listOf("file name", "bad@name", "界.dae", "a".repeat(65))) {
            val diagnostic = """{"kind":"config_invalid","diagnostics":[{"file":"/private/$name","line":2}]}"""
            assertEquals("""{"kind":"config_invalid","diagnostics":[{"line":2}]}""", safeStartError(diagnostic))
        }
        val name = "x".repeat(60) + ".dae"
        assertEquals("""{"kind":"config_invalid","diagnostics":[{"file":"$name"}]}""", safeStartError("""{"kind":"config_invalid","diagnostics":[{"file":"C:\\private\\$name"}]}"""))
    }

    @Test
    fun aRefusalIsLoggedByItsCodeAlone() {
        AppEvents.clear()
        core.startError = REFUSAL
        start()
        awaitStatus { it is Status.Failed }
        val entries = AppEvents.snapshot().map { it.text.substringBefore(" elapsedMs=") }.filter { it.startsWith("command=") }
        assertEquals(listOf("command=start phase=complete outcome=failed code=config_invalid"), entries)
    }
}
