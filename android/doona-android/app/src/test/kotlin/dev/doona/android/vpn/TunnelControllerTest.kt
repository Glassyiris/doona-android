package dev.doona.android.vpn

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.data.network.BootstrapDns
import dev.doona.android.engine.AppPolicy
import dev.doona.android.engine.FailureReason
import dev.doona.android.engine.PerApp
import dev.doona.android.engine.Status
import dev.doona.android.report.AppEvents
import dev.doona.android.report.lastVpnStopCause
import dev.doona.android.vpn.FakeHost.Companion.FIREFOX
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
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
import org.junit.Assert.assertSame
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

    @Volatile
    private var perApp = PerApp()

    @Volatile
    private var perAppError: IOException? = null
    private val killed = CountDownLatch(1)
    private val harness = TunnelHarness(
        { folder.root },
        perApp = { perAppError?.let { throw it } ?: perApp },
        killProcess = { killed.countDown() },
        startBoundMs = 300,
        stopDeadlineMs = 200,
    )
    private val scope get() = harness.scope
    private val core get() = harness.core
    private val host get() = harness.host
    private val controller get() = harness.controller
    private val lane get() = harness.lane
    private val seen = CopyOnWriteArrayList<Status>()

    @Before
    fun launch() {
        harness.launch()
        scope.launch(Dispatchers.Unconfined) { controller.status.collect { seen += it } }
    }

    @After
    fun tearDown() = harness.tearDown()

    private fun awaitStatus(predicate: (Status) -> Boolean): Status = runBlocking { harness.awaitStatus(predicate) }

    private fun awaitSession(predicate: (Session) -> Boolean): Session = runBlocking { harness.awaitSession(predicate) }

    private fun start() = assertTrue(controller.start(host, checkNotNull(controller.requestStart())))

    private fun startRunning(): Status.Running = runBlocking { harness.startRunning() }

    @Test
    fun startLendsTheTunAndPublishesRunning() {
        startRunning()
        assertEquals(listOf("replaceAppRoutingPolicy", "start"), core.events)
        assertEquals(listOf(FakeCore.AppPolicyCall(ResolvedAppPolicy.MODE_NONE, emptyList(), false)), core.appPolicies)
        assertEquals("bootstrap DNS read before establish", FakeCore.Start(40, TunRoutes.MTU, "192.168.8.1:53", ipv6Off = false), core.starts.single())
        assertSame(host.owners, core.owners)
        assertSame(host.hostResolver, core.tunnelResolver)
    }

    private fun withStartHeld(body: () -> Unit) {
        val release = CountDownLatch(1)
        core.startGate = release
        start()
        try {
            assertTrue(core.startEntered.await(5, TimeUnit.SECONDS))
            body()
        } finally {
            release.countDown()
        }
    }

    @Test
    fun cancellingWhileNativeStartReturnsSuccessStopsTheCore() = runBlocking {
        withStartHeld { lane.cancel() }
        withTimeout(5_000) { lane.join() }
        assertEquals(listOf("replaceAppRoutingPolicy", "start", "stop"), core.events)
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
        withStartHeld {
            controller.revoke(host)
            assertTrue(Status.Stopping in seen)
        }
        assertEquals(Status.Failed(FailureReason.Revoked), awaitStatus(Status::ended))
        assertEquals(listOf("replaceAppRoutingPolicy", "start", "stop"), core.events)
        assertTrue(host.tuns.single().closed)
        assertFalse(seen.any { it is Status.Running })
    }

    @Test
    fun revocationFailsARunningTunnelButDoesNotChangeACompletedStop() {
        startRunning()
        controller.revoke(host)
        assertEquals(Status.Failed(FailureReason.Revoked), awaitStatus(Status::ended))
        assertTrue(host.tuns.single().closed)

        startRunning()
        controller.stop()
        awaitStatus(Status::ended)
        assertTrue(host.tuns.last().closed)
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
        assertEquals(Status.Failed(FailureReason.StartFailed), awaitStatus(Status::ended))
        assertEquals("""{"kind":"config_invalid","diagnostics":[]}""", controller.session.value.startError)
        assertEquals(listOf("replaceAppRoutingPolicy", "start"), core.events)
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
        assertEquals(listOf("replaceAppRoutingPolicy", "start", "stop"), core.events)
        assertEquals(Status.Stopping, controller.status.value)
    }

    @Test
    fun aStopDuringAStartWhoseNativeCallSucceedsLateStopsHonk() {
        withStartHeld { controller.stop() }
        assertEquals(Status.Stopped, awaitStatus(Status::ended))
        assertEquals(listOf("replaceAppRoutingPolicy", "start", "stop"), core.events)
        assertTrue(host.tuns.single().closed)
        assertFalse(seen.any { it is Status.Running })
        assertFalse(killed.await(700, TimeUnit.MILLISECONDS))
    }

    @Test
    fun onlyFirstValidationAfterAlwaysOnStartNotifiesHonkWithUnchangedResolvers() {
        assertNotNull(controller.startSystem(host))
        awaitStatus { it is Status.Running }
        val link = host.network
        controller.refreshBootstrapDns(controller.networkEpoch.value, link.network, link.servers, link.nat64, validated = true)
        awaitNetworks(1)
        controller.refreshBootstrapDns(controller.networkEpoch.value, link.network, link.servers, link.nat64, validated = false)
        controller.refreshBootstrapDns(controller.networkEpoch.value, link.network, link.servers, link.nat64, validated = true)
        controller.stop()
        awaitStatus { it == Status.Stopped }
        assertEquals(listOf(link.servers.joinToString(",")), core.networks)
        assertEquals(1, core.starts.size)
    }

    @Test
    fun eachNewDefaultNetworkReachesHonkEvenWithTheSameOrNoResolvers() {
        startRunning()
        // The network the start read: nothing new.
        val epoch = controller.networkEpoch.value
        controller.refreshBootstrapDns(epoch, 5, listOf("192.168.8.1:53"))
        // Another network with the same resolvers, as the first report after a start on the old one.
        controller.refreshBootstrapDns(epoch, 6, listOf("192.168.8.1:53"))
        controller.refreshBootstrapDns(epoch, 7, emptyList())
        controller.refreshBootstrapDns(epoch, 7, emptyList())
        controller.refreshBootstrapDns(epoch, 7, listOf("[fe80::1%3]:53", "192.168.8.1:53"))
        // The same network losing its resolvers for a moment keeps the ones honk has.
        controller.refreshBootstrapDns(epoch, 7, emptyList())
        controller.refreshBootstrapDns(epoch, 8, listOf("10.0.0.1:53"))
        awaitNetworks(4)
        assertEquals(listOf("192.168.8.1:53", "", "[fe80::1%3]:53,192.168.8.1:53", "10.0.0.1:53"), core.networks)
    }

    @Test
    fun withNoTunnelANetworkReachesHonkOnceItIsOpen() {
        controller.refreshBootstrapDns(controller.networkEpoch.value, 5, listOf("192.168.8.1:53"))
        controller.refreshBootstrapDns(controller.networkEpoch.value, 6, listOf("10.0.0.1:53"))
        // Before honk opens these go nowhere: the opener gives honk the resolvers as it opens.
        startRunning()
        controller.stop()
        awaitStatus { it == Status.Stopped }
        controller.refreshBootstrapDns(controller.networkEpoch.value, 8, listOf("10.0.0.2:53"))
        host.network = BootstrapDns(8, listOf("10.0.0.2:53"))
        startRunning()
        assertEquals(listOf("10.0.0.2:53"), core.networks)
        assertEquals(listOf("192.168.8.1:53", "10.0.0.2:53"), core.starts.map { it.dns })
    }

    @Test
    fun aStartThatThrowsStopsHonkBeforeItIsShownFailed() {
        core.startThrows = IllegalStateException("jni")
        start()
        assertEquals(Status.Failed(FailureReason.StartFailed), awaitStatus(Status::ended))
        assertEquals(listOf("replaceAppRoutingPolicy", "start", "stop"), core.events)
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
        withStartHeld {
            controller.stop()
            assertTrue(killed.await(5, TimeUnit.SECONDS))
        }
    }

    @Test
    fun aStopWhileTheCoreIsStillOpeningDoesNotEndTheProcess() {
        val release = CountDownLatch(1)
        core.openGate = release
        start()
        assertTrue(core.openEntered.await(5, TimeUnit.SECONDS))
        controller.stop()
        // Past the start bound plus the stop deadline: a slow first open is not a start that never returns.
        assertFalse(killed.await(700, TimeUnit.MILLISECONDS))
        release.countDown()
        assertEquals(Status.Stopped, awaitStatus(Status::ended))
        assertTrue(core.events.isEmpty() && host.tuns.isEmpty())
        assertFalse(killed.await(700, TimeUnit.MILLISECONDS))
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
        assertEquals("InApp", lastVpnStopCause(AppEvents.snapshot()))
    }

    @Test
    fun onlyListedWithNoInstalledAppIsRefused() {
        perApp = PerApp(AppPolicy.OnlyListed, setOf("gone.app"))
        start()
        assertEquals(Status.Failed(FailureReason.NoAllowedApps), awaitStatus { it is Status.Failed })
        assertTrue(host.tuns.isEmpty() && core.events.isEmpty())
    }

    @Test
    fun syncAppRoutingHotReplacesPolicyWithoutRebuildingTun() = runBlocking {
        startRunning()
        perApp = PerApp(AppPolicy.ExceptListed, setOf(FIREFOX))
        assertNull(checkNotNull(controller.syncAppRouting(awaitResult = true)).await())
        assertEquals(listOf("replaceAppRoutingPolicy", "start", "replaceAppRoutingPolicy"), core.events)
        assertEquals(FakeCore.AppPolicyCall(ResolvedAppPolicy.MODE_BYPASS_LISTED, listOf(FakeHost.FIREFOX_UID), false), core.appPolicies.last())
        assertEquals(listOf(0), host.tuns.map { it.closeCount })
    }

    @Test
    fun aRebuildThatGetsNoTunKeepsTheRunningOne() {
        val running = startRunning()
        perApp = PerApp(AppPolicy.OnlyListed, setOf("gone.app"))
        controller.rebuild()
        val kept = awaitStatus { it is Status.Running && it.rebuildFailure != null } as Status.Running
        assertEquals(running.sinceEpochMs, kept.sinceEpochMs)
        assertEquals(FailureReason.NoAllowedApps, kept.rebuildFailure?.reason)
        assertEquals(listOf("replaceAppRoutingPolicy", "start"), core.events)
        // The capture kept is still watched.
        core.failure.complete("""{"epoch":1}""")
        assertEquals(Status.Failed(FailureReason.CoreStopped, trafficHeld = true, captureRequest = controller.currentRequest), awaitStatus { it is Status.Failed })
    }

    @Test
    fun anUnreadablePolicyFailsTheStartBeforeTheTunIsBuilt() {
        perAppError = IOException("corrupt")
        start()
        assertEquals(Status.Failed(FailureReason.StartFailed), awaitStatus { it is Status.Failed })
        assertTrue(host.tuns.isEmpty() && core.events.isEmpty())
    }

    @Test
    fun aCoreFoundUnusableLateLeavesTheSessionsStatus() {
        // The session's generation already ended with Stopped; a second terminal status would end it twice.
        startRunning()
        controller.stop()
        awaitStatus { it == Status.Stopped }
        controller.unavailable(CoreState.Failed(null))
        assertEquals(Status.Stopped, controller.status.value)
    }

    @Test
    fun aDeadDataPathFailsTheSessionItWasSeenIn() {
        val running = startRunning()
        val session = awaitSession { it.status == running }
        controller.coreStopped(session.copy(generation = session.generation - 1))
        assertEquals(running, controller.status.value)

        controller.coreStopped(session)
        assertEquals(Status.Failed(FailureReason.CoreStopped, trafficHeld = true, captureRequest = session.request), awaitStatus { it is Status.Failed })
        assertEquals(listOf("replaceAppRoutingPolicy", "start", "stop"), core.events)
        assertEquals("EngineFailure", lastVpnStopCause(AppEvents.snapshot()))
    }

    @Test
    fun aFatalNetworkUpdateRecordsWhyTheTunnelStopped() {
        val request = checkNotNull(controller.startSystem(host))
        awaitStatus { it is Status.Running }
        core.networkThrows = UnsatisfiedLinkError("missing JNI entry")
        controller.refreshBootstrapDns(controller.networkEpoch.value, 6, listOf("192.0.2.53:53"))
        assertEquals(Status.Failed(FailureReason.IncompatibleCore, trafficHeld = true, captureRequest = request), awaitStatus { it is Status.Failed })
        assertFalse(controller.session.value.recovering)
        assertEquals("NetworkUpdateFailed", lastVpnStopCause(AppEvents.snapshot()))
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
        assertEquals(1, host.tuns.size)
    }

    @Test
    fun aStartThatArrivesAfterADisconnectIsIgnored() {
        val requested = checkNotNull(controller.requestStart())
        assertEquals(Status.Starting, controller.status.value)
        controller.stop()
        assertFalse(controller.start(host, requested))
        awaitStatus { it == Status.Stopped }
        assertTrue(host.tuns.isEmpty())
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
        assertEquals(listOf("replaceAppRoutingPolicy", "start", "stop"), core.events)
    }

    @Test
    fun abandoningAStartLeavesANewerOneAndOneTheServiceTook() {
        val abandoned = checkNotNull(controller.requestStart())
        controller.stop()
        awaitStatus { it == Status.Stopped }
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

    private companion object {
        const val REFUSAL = """{"kind":"config_invalid","diagnostics":[]}"""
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
