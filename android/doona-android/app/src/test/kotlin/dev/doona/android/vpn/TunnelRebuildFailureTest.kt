package dev.doona.android.vpn

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.data.network.BootstrapDns
import dev.doona.android.engine.AppPolicy
import dev.doona.android.engine.FailureReason
import dev.doona.android.engine.PerApp
import dev.doona.android.engine.Status
import dev.doona.android.engine.trafficHeld
import dev.doona.android.engine.vpnTrafficPaused
import dev.doona.android.report.AppEvents
import dev.doona.android.report.TUNNEL_EXIT
import dev.doona.android.report.safeAppEventText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class TunnelRebuildFailureTest {
    @get:Rule
    val folder = TemporaryFolder()

    private var perApp = PerApp()
    private var ipv6Off = false
    private val harness = TunnelHarness({ folder.root }, perApp = { perApp }, ipv6Off = { ipv6Off })
    private val core get() = harness.core
    private val host get() = harness.host
    private val controller get() = harness.controller
    private val lane get() = harness.lane

    @Before
    fun launch() = harness.launch()

    @After
    fun tearDown() = harness.tearDown()

    @Test
    fun repeatedRefusalAndAnUnestablishedRetryKeepCaptureUntilTheNextHandover() = runBlocking {
        val service = ServiceSession(controller)
        val ended = CopyOnWriteArrayList<Session>()
        val observed = CompletableDeferred<Session>()
        val follower = launch(start = CoroutineStart.UNDISPATCHED) { service.follow(held = { it?.let(observed::complete) }, end = { ended += it }) }
        try {
            assertTrue(service.startSystem(host))
            await { it.status is Status.Running }
            val first = refuseRebuild()
            assertEquals(Status.Failed(FailureReason.StartFailed, trafficHeld = true, captureRequest = first.request), first.status)
            assertEquals(REFUSAL, first.startError)
            assertFalse(first.recovering)
            assertEquals(first, withTimeout(5_000) { observed.await() })
            assertTrue(service.open)
            val held = host.tuns.single()
            assertFalse(held.closed)
            assertEquals(listOf("replaceAppRoutingPolicy", "start", "stop", "replaceAppRoutingPolicy", "start"), core.events)

            assertFalse(service.startSystem(host))
            assertEquals(first, controller.session.value)
            ipv6Off = true // The retries below need a new tun.
            host.establishAllowed = false
            val missed = retryUnestablished(first, first.request, held, FailureReason.VpnNotEstablished)

            host.establishError = IllegalStateException("establish")
            val thrown = retryUnestablished(missed, first.request, held, FailureReason.StartFailed)
            host.establishError = null

            host.establishAllowed = true
            host.beforeEstablish = { assertFalse(held.closed) }
            ipv6Off = false
            host.network = BootstrapDns(6, listOf("192.0.2.1:53"), "fd00:64::/96")
            controller.retryHeld(thrown.status as Status.Failed)
            val repeated = await { it.generation > thrown.generation && it.status.trafficHeld }
            assertEquals(REFUSAL, repeated.startError)
            assertEquals("192.0.2.1:53", core.starts.last().dns)
            assertEquals(Ipv6Prefix.parse("fd00:64::/96"), host.lastNat64)
            assertEquals(1, held.closeCount)
            val replacement = host.tuns.last()
            assertFalse(replacement.closed)

            host.beforeEstablish = { assertFalse(replacement.closed) }
            perApp = PerApp(AppPolicy.OnlyListed, setOf(FakeHost.FIREFOX))
            ipv6Off = true
            core.startError = null
            assertTrue(repeated.request != 0L)
            assertNull(controller.restartAfterRestore(repeated.request))
            await { it.status is Status.Running }
            assertEquals(FakeCore.AppPolicyCall(ResolvedAppPolicy.MODE_PROXY_ONLY_LISTED, listOf(FakeHost.FIREFOX_UID), true), core.appPolicies.last())
            assertTrue(host.ipv6Choices.last())
            assertEquals(listOf(40, 40, 41, 42), core.starts.map { it.tunFd })
            assertEquals(listOf(1, 1, 0), host.tuns.map { it.closeCount })
            assertTrue(ended.isEmpty())
        } finally {
            follower.cancelAndJoin()
        }
    }

    @Test
    fun retryAcceptsAnEqualFailureButCannotRetryADifferentSession(): Unit = runBlocking {
        startRunning()
        val first = refuseRebuild().status as Status.Failed
        core.startError = null
        controller.retryHeld(first.copy())
        await { it.status is Status.Running }

        controller.stop()
        await { it.status == Status.Stopped }
        startRunning()
        val next = refuseRebuild()
        core.startError = null
        controller.retryHeld(first)
        assertEquals(next, controller.session.value)
        controller.retryHeld(next.status as Status.Failed)
        await { it.status is Status.Running }
    }

    @Test
    fun coreDeathKeepsTheSameTunThroughTheRetry() = runBlocking {
        perApp = PerApp(AppPolicy.OnlyListed, setOf(FakeHost.FIREFOX))
        ipv6Off = true
        startRunning()
        val initial = host.tuns.single()
        core.failure.complete("""{"epoch":1}""")
        val held = await { it.status is Status.Failed }
        assertTrue(held.status.vpnTrafficPaused)
        assertTrue("a session the app started retries too", held.recovering)
        assertFalse(initial.closed)
        assertEquals(listOf("replaceAppRoutingPolicy", "start", "stop"), core.events)
        assertEquals(listOf(FakeCore.AppPolicyCall(ResolvedAppPolicy.MODE_PROXY_ONLY_LISTED, listOf(FakeHost.FIREFOX_UID), true)), core.appPolicies)
        assertEquals(listOf(true), host.ipv6Choices)

        controller.retryHeld(held.status as Status.Failed)
        await { it.generation > held.generation && it.status is Status.Running }
        assertEquals(listOf(40, 40), core.starts.map { it.tunFd })
        assertEquals(listOf(true, true), core.starts.map { it.ipv6Off })
        assertEquals("one establish in all", 1, host.tuns.size)
        assertFalse(initial.closed)
        controller.stop()
        await { it.status == Status.Stopped }
        assertEquals(1, initial.closeCount)
        assertEquals(listOf("replaceAppRoutingPolicy", "start", "stop", "replaceAppRoutingPolicy", "start", "stop"), core.events)
    }

    @Test
    fun aRetryWithAChangedAppListReusesTheTunAndReplacesAppPolicy(): Unit = runBlocking {
        startRunning()
        core.failure.complete("""{"epoch":1}""")
        val held = await { it.status.trafficHeld }
        perApp = PerApp(AppPolicy.ExceptListed, setOf(FakeHost.FIREFOX))
        controller.retryHeld(held.status as Status.Failed)
        await { it.generation > held.generation && it.status is Status.Running }
        assertEquals(listOf(40, 40), core.starts.map { it.tunFd })
        assertEquals(1, host.tuns.size)
        assertEquals(FakeCore.AppPolicyCall(ResolvedAppPolicy.MODE_BYPASS_LISTED, listOf(FakeHost.FIREFOX_UID), false), core.appPolicies.last())
        controller.stop()
        await { it.status == Status.Stopped }
    }

    @Test
    fun aRetryWithAChangedIpv6ChoiceBuildsANewTun() = retryBuildsANewTun { ipv6Off = true }

    @Test
    fun aRetryWithAChangedNat64PrefixBuildsANewTun() = retryBuildsANewTun { host.network = BootstrapDns(6, emptyList(), "fd00:64::/96") }

    @Test
    fun aReinstalledAppHotSwapsPolicyWithoutRebuildingTun() = runBlocking {
        perApp = PerApp(AppPolicy.OnlyListed, setOf(FakeHost.FIREFOX))
        startRunning()
        host.uids[FakeHost.FIREFOX] = FakeHost.FIREFOX_UID + 1
        assertNull(checkNotNull(controller.syncAppRouting(awaitResult = true)).await())
        assertEquals(1, host.tuns.size)
        assertEquals(1, core.starts.size)
        assertEquals(FakeCore.AppPolicyCall(ResolvedAppPolicy.MODE_PROXY_ONLY_LISTED, listOf(FakeHost.FIREFOX_UID + 1), true), core.appPolicies.last())
    }

    private fun pauseWhileStopping(stop: () -> Unit, whilePaused: () -> Unit) {
        val stopping = CountDownLatch(1)
        val release = CountDownLatch(1)
        core.beforeWatcherExit = {
            stopping.countDown()
            assertTrue(release.await(5, TimeUnit.SECONDS))
        }
        stop()
        try {
            assertTrue(stopping.await(5, TimeUnit.SECONDS))
            whilePaused()
        } finally {
            release.countDown()
        }
    }

    private fun retryBuildsANewTun(whileStopping: () -> Unit = {}, change: () -> Unit) = runBlocking {
        startRunning()
        pauseWhileStopping({ controller.coreStopped(controller.session.value) }, whileStopping)
        val held = await { it.status.trafficHeld }
        change()
        host.beforeEstablish = { assertFalse(host.tuns.single().closed) }
        controller.retryHeld(held.status as Status.Failed)
        await { it.generation > held.generation && it.status is Status.Running }
        assertEquals(listOf(40, 41), core.starts.map { it.tunFd })
        assertEquals(listOf(1, 0), host.tuns.map { it.closeCount })
        controller.stop()
        await { it.status == Status.Stopped }
        assertEquals(listOf(1, 1), host.tuns.map { it.closeCount })
    }

    @Test
    fun disconnectDuringManualCoreFailureReleasesCaptureAfterNativeStops() = runBlocking {
        startRunning()
        pauseWhileStopping({ controller.coreStopped(controller.session.value) }) {
            assertFalse(host.tuns.single().closed)
            controller.stop()
        }
        await { it.status == Status.Stopped }
        assertEquals(1, host.tuns.single().closeCount)
        assertEquals(listOf("replaceAppRoutingPolicy", "start", "stop"), core.events)
    }

    @Test
    fun aManualStartJoinedByAndroidRecoversAfterCoreDeath() = runBlocking {
        val request = checkNotNull(controller.requestStart())
        val release = CountDownLatch(1)
        core.startGate = release
        try {
            assertTrue(controller.start(host, request))
            assertNull(controller.startSystem(host))
        } finally {
            release.countDown()
        }
        val running = await { it.status is Status.Running }
        assertEquals(request, running.generation)
        assertRecoversAfterCoreDeath(running)
    }

    @Test
    fun aManualTunnelJoinedByAndroidRecoversWithoutAnImmediateRebuild() = runBlocking {
        startRunning()
        val running = controller.session.value
        assertNull(controller.startSystem(host))
        assertEquals(running, controller.session.value)
        assertRecoversAfterCoreDeath(running)
    }

    private suspend fun assertRecoversAfterCoreDeath(running: Session) {
        assertEquals(listOf("replaceAppRoutingPolicy", "start"), core.events)
        core.failure.complete("""{"epoch":1}""")
        assertTrue(await { it.status is Status.Failed }.recovering)
        assertTrue(controller.session.value.status.vpnTrafficPaused)
        assertFalse(host.tuns.single().closed)
        val recovered = await { it.generation > running.generation && it.status is Status.Running }
        assertEquals(running.request, recovered.request)
        assertEquals(listOf("replaceAppRoutingPolicy", "start", "stop", "replaceAppRoutingPolicy", "start"), core.events)
    }

    @Test
    fun revokingASystemSessionWhileHonkStopsPreventsRecovery() = runBlocking {
        assertTrue(controller.startSystem(host) != null)
        val running = await { it.status is Status.Running }
        pauseWhileStopping({ controller.coreStopped(running) }) {
            assertEquals(Status.Stopping, controller.status.value)
            controller.revoke(host) { true }
        }
        val revoked = await { it.status == Status.Failed(FailureReason.Revoked) }
        assertFalse(revoked.recovering)
        assertTrue(host.tuns.single().closed)
        assertNull(controller.restartAfterRestore(running.request))
        assertEquals(listOf("replaceAppRoutingPolicy", "start", "stop"), core.events)
    }

    @Test
    fun changingIpv6DuringTheFirstStartDoesNotHoldTrafficIfHonkRefuses() = runBlocking {
        val start = CountDownLatch(1)
        core.startGate = start
        core.startError = REFUSAL
        assertTrue(controller.start(host, checkNotNull(controller.requestStart())))
        val rebuilt = try {
            assertTrue(core.startEntered.await(5, TimeUnit.SECONDS))
            ipv6Off = true
            checkNotNull(controller.rebuild())
        } finally {
            start.countDown()
        }
        val failed = await { it.generation == rebuilt && it.status is Status.Failed }
        assertEquals(Status.Failed(FailureReason.StartFailed), failed.status)
        assertEquals(REFUSAL, failed.startError)
        assertEquals(listOf(false, true), host.ipv6Choices)
        assertEquals(listOf(false, true), core.starts.map { it.ipv6Off })
        assertEquals(listOf(1, 1), host.tuns.map { it.closeCount })
    }

    @Test
    fun aThrowingRebuildStopsNativeBeforeHoldingTrafficAndDisconnectClosesTheTun() = runBlocking {
        startRunning()
        core.startThrows = IllegalStateException("JNI")
        controller.rebuild()
        assertTrue(await { it.status is Status.Failed }.status.trafficHeld)
        assertEquals(listOf("replaceAppRoutingPolicy", "start", "stop", "replaceAppRoutingPolicy", "start", "stop"), core.events)
        val held = host.tuns.last()
        assertFalse(held.closed)

        controller.stop()
        await { it.status == Status.Stopped }
        assertEquals(1, held.closeCount)
        assertEquals(2, core.starts.size)
    }

    @Test
    fun disconnectDuringRetryDoesNotStartHonkOnALateTun() = closeDuringHandover(Status.Stopped) { controller.stop() }

    @Test
    fun revokeDuringRetryDoesNotStartHonkOnALateTun() = closeDuringHandover(Status.Failed(FailureReason.Revoked)) { controller.revoke(host) { true } }

    @Test
    fun aNewNat64PrefixIsInstalledWhileHeldEvenWithoutResolvers() = runBlocking {
        startRunning()
        val first = refuseRebuild()
        val held = host.tuns.last()
        host.establishError = IllegalStateException("establish")
        host.network = BootstrapDns(null, emptyList()) // The active network is the VPN; only the callback sees the underlying link.
        controller.refreshBootstrapDns(controller.networkEpoch.value, 6, emptyList(), "fd00:64::/96")
        val missingRoute = await { it.generation > first.generation && it.status.trafficHeld }
        assertFalse(missingRoute.status.vpnTrafficPaused)
        assertEquals(0, held.closeCount)

        host.establishError = null
        host.beforeEstablish = { assertEquals(0, held.closeCount) }
        controller.refreshBootstrapDns(controller.networkEpoch.value, 6, emptyList(), "fd00:64::/96")
        await { it.generation > missingRoute.generation && it.status.vpnTrafficPaused }
        assertEquals(Ipv6Prefix.parse("fd00:64::/96"), host.lastNat64)
        assertEquals(listOf(1, 0), host.tuns.map { it.closeCount })
    }

    @Test
    fun retrySeesTheLiveNat64PrefixBeforeTheLinkCallbackArrives() = runBlocking {
        controller.refreshBootstrapDns(controller.networkEpoch.value, host.network.network, host.network.servers)
        startRunning()
        val held = refuseRebuild()
        host.network = BootstrapDns(6, emptyList(), "fd00:64::/96")
        host.establishAllowed = false
        controller.retryHeld(held.status as Status.Failed)
        val missed = await { it.generation > held.generation && it.status.trafficHeld }
        assertFalse(missed.status.vpnTrafficPaused)
        host.establishAllowed = true
        controller.retryHeld(missed.status as Status.Failed)
        val replaced = await { it.generation > missed.generation && it.status.trafficHeld }
        assertEquals(Ipv6Prefix.parse("fd00:64::/96"), host.lastNat64)
        assertTrue(replaced.status.vpnTrafficPaused)
    }

    @Test
    fun aSessionTheAppStartedReconnectsByItselfUntilItIsDisconnected() = runBlocking {
        startRunning()
        core.tunnelExit = "other os=105"
        core.failure.complete("""{"epoch":1}""")
        val held = await { it.recovering && it.status is Status.Failed }
        assertTrue(held.status.vpnTrafficPaused)
        val again = await { it.status is Status.Running }
        assertFalse(again.recovering)
        assertEquals(listOf(40, 40), core.starts.map { it.tunFd })
        assertEquals(listOf(0), host.tuns.map { it.closeCount })
        val told = AppEvents.snapshot().last { it.text.startsWith(TUNNEL_EXIT) }
        assertEquals("tunnel: ended at=other os=ENOBUFS", safeAppEventText(told.text))

        core.startError = """{"kind":"tunnel_io"}"""
        controller.coreStopped(again)
        await { it.recovering && (it.status as? Status.Failed)?.reason == FailureReason.StartFailed }
        controller.stop()
        await { it.status == Status.Stopped }
        assertFalse(controller.session.value.recovering)
    }

    @Test
    fun systemRecoveryRetriesAfterATemporaryNativeStartFailure() = runBlocking {
        assertTrue(controller.startSystem(host) != null)
        val running = await { it.status is Status.Running }
        core.startError = """{"kind":"tunnel_io"}"""
        controller.coreStopped(running)
        val firstWait = await { it.recovering && it.status is Status.Failed }
        assertTrue(firstWait.status.vpnTrafficPaused)
        assertEquals(listOf(0), host.tuns.map { it.closeCount })
        val failedRetry = await { (it.status as? Status.Failed)?.reason == FailureReason.StartFailed }
        assertTrue(failedRetry.recovering)
        assertTrue(failedRetry.status.vpnTrafficPaused)
        assertEquals(listOf(0), host.tuns.map { it.closeCount })
        core.startError = null
        await { it.status is Status.Running }
        assertEquals(listOf(40, 40, 40), core.starts.map { it.tunFd })
        assertEquals(listOf(0), host.tuns.map { it.closeCount })
    }

    @Test
    fun revokeWithoutTakeoverDuringDisconnectEndsAsStopped() = runBlocking {
        startRunning()
        pauseWhileStopping({ controller.stop() }) { controller.revoke(host) { false } }
        assertEquals(Status.Stopped, await { it.status.ended }.status)
        assertEquals(listOf("replaceAppRoutingPolicy", "start", "stop"), core.events)
    }

    @Test
    fun revokeClosesTheTunBeforeTakeoverIsDecidedAndRejectsRetryAndDisconnect() = runBlocking {
        startRunning()
        val failed = refuseRebuild().status as Status.Failed
        val held = host.tuns.last()
        val deciding = CompletableDeferred<Unit>()
        val takeover = CompletableDeferred<Boolean>()
        controller.revoke(host) {
            deciding.complete(Unit)
            takeover.await()
        }
        withTimeout(2_000) { deciding.await() }
        assertEquals(1, held.closeCount)
        controller.retryHeld(failed)
        controller.stop()
        assertEquals(Status.Stopping, controller.status.value)

        takeover.complete(true)
        await { it.status == Status.Failed(FailureReason.Revoked) }
        controller.retryHeld(failed)
        assertEquals(Status.Failed(FailureReason.Revoked), controller.status.value)
        assertEquals(listOf(1), host.tuns.map { it.closeCount })
    }

    @Test
    fun laneCancellationClosesTheHeldTun() = runBlocking {
        startRunning()
        refuseRebuild()
        withTimeout(5_000) { lane.cancelAndJoin() }
        assertEquals(listOf(1), host.tuns.map { it.closeCount })
    }

    private fun closeDuringHandover(terminal: Status, close: () -> Unit) = runBlocking {
        startRunning()
        val failed = refuseRebuild().status as Status.Failed
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        host.beforeEstablish = {
            entered.countDown()
            assertTrue(release.await(5, TimeUnit.SECONDS))
        }
        core.startError = null
        ipv6Off = true // So that the retry builds a new tun.
        controller.retryHeld(failed)
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            close()
            assertEquals(Status.Stopping, controller.status.value)
            controller.retryHeld(failed)
            assertEquals(Status.Stopping, controller.status.value)
        } finally {
            release.countDown()
        }
        await { it.status == terminal }
        assertEquals(listOf(40, 40), core.starts.map { it.tunFd })
        controller.retryHeld(failed)
        assertEquals(terminal, controller.status.value)
        assertEquals(listOf(1, 1), host.tuns.map { it.closeCount })
    }

    private suspend fun retryUnestablished(prev: Session, request: Long, held: FakeTun, reason: FailureReason): Session {
        controller.retryHeld(prev.status as Status.Failed)
        val next = await { it.generation > prev.generation && it.status.trafficHeld }
        assertEquals(Status.Failed(reason, trafficHeld = true, captureRequest = request), next.status)
        assertEquals(REFUSAL, next.startError)
        assertEquals(0, held.closeCount)
        assertEquals(listOf(40, 40), core.starts.map { it.tunFd })
        return next
    }

    private suspend fun startRunning() {
        harness.startRunning()
    }

    private suspend fun refuseRebuild(): Session {
        core.startError = REFUSAL
        val generation = checkNotNull(controller.rebuild())
        return await { it.generation == generation && it.status is Status.Failed }
    }

    private suspend fun await(predicate: (Session) -> Boolean) = harness.awaitSession(predicate)

    private companion object {
        const val REFUSAL = """{"kind":"config_invalid","diagnostics":[]}"""
    }
}
