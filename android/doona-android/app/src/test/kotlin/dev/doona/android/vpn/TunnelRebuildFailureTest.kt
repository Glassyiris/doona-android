package dev.doona.android.vpn

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.BuildConfig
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val core = FakeCore()
    private val host = FakeHost()
    private var perApp = PerApp()
    private var ipv6Off = false
    private val controller = TunnelController(
        core,
        CoreOpener(core, { folder.root }, Dispatchers.IO, testHonkFiles()),
        { perApp },
        scope,
        killProcess = { error("unexpected watchdog") },
        endDebugCapture = {},
        expireDebugCapture = { null },
        ipv6Off = { ipv6Off },
    )
    private val lane = scope.launch(Dispatchers.IO.limitedParallelism(1)) { controller.run() }

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        withTimeout(5_000) { lane.join() }
    }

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
            assertEquals(listOf("start", "stop", "start"), core.events)

            assertFalse(service.startSystem(host))
            assertEquals(first, controller.session.value)
            perApp = PerApp(AppPolicy.ExceptListed, setOf(FakeHost.FIREFOX)) // The retries below need a new tun.
            host.establishAllowed = false
            controller.retryHeld(first.status as Status.Failed)
            val missed = await { it.generation > first.generation && it.status.trafficHeld }
            assertEquals(Status.Failed(FailureReason.VpnNotEstablished, trafficHeld = true, captureRequest = first.request), missed.status)
            assertEquals(REFUSAL, missed.startError)
            assertEquals(0, held.closeCount)
            assertEquals(listOf(40, 40), core.starts.map { it.tunFd })

            host.establishError = IllegalStateException("establish")
            controller.retryHeld(missed.status as Status.Failed)
            val thrown = await { it.generation > missed.generation && it.status.trafficHeld }
            assertEquals(Status.Failed(FailureReason.StartFailed, trafficHeld = true, captureRequest = first.request), thrown.status)
            assertEquals(REFUSAL, thrown.startError)
            assertEquals(0, held.closeCount)
            assertEquals(listOf(40, 40), core.starts.map { it.tunFd })
            host.establishError = null

            host.establishAllowed = true
            host.beforeEstablish = { assertFalse(held.closed) }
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
            assertEquals(AppRouting.Allow(setOf(FakeHost.FIREFOX)), host.routings.last())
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
        assertEquals(listOf("start", "stop"), core.events)
        assertEquals(listOf(AppRouting.Allow(setOf(FakeHost.FIREFOX))), host.routings)
        assertEquals(listOf(true), host.ipv6Choices)

        controller.retryHeld(held.status as Status.Failed)
        await { it.generation > held.generation && it.status is Status.Running }
        assertEquals(listOf(40, 40), core.starts.map { it.tunFd })
        assertEquals(listOf(true, true), core.starts.map { it.ipv6Off })
        assertEquals("one establish in all", 1, host.routings.size)
        assertFalse(initial.closed)
        controller.stop()
        await { it.status == Status.Stopped }
        assertEquals(1, initial.closeCount)
        assertEquals(listOf("start", "stop", "start", "stop"), core.events)
    }

    @Test
    fun aRetryWithAChangedAppListBuildsANewTun() = retryBuildsANewTun { perApp = PerApp(AppPolicy.ExceptListed, setOf(FakeHost.FIREFOX)) }

    @Test
    fun aRetryWithAChangedIpv6ChoiceBuildsANewTun() = retryBuildsANewTun { ipv6Off = true }

    @Test
    fun aRetryWithAChangedNat64PrefixBuildsANewTun() = retryBuildsANewTun { host.network = BootstrapDns(6, emptyList(), "fd00:64::/96") }

    @Test
    fun aReinstalledAppGetsANewTunOnTheRetryAfterAHold() = retryBuildsANewTun(whileStopping = { assertNull(controller.rebuildForReinstall()) }) {}

    @Test
    fun aReinstalledAppGetsANewTunWhileRunning() = runBlocking {
        startRunning()
        host.beforeEstablish = { assertFalse(host.tuns.single().closed) }
        val reinstalled = checkNotNull(controller.rebuildForReinstall())
        await { it.generation == reinstalled && it.status is Status.Running }
        assertEquals(listOf(1, 0), host.tuns.map { it.closeCount })
        val again = checkNotNull(controller.rebuild())
        await { it.generation == again && it.status is Status.Running }
        assertEquals("one new tun for one reinstall", listOf(40, 41, 41), core.starts.map { it.tunFd })
    }

    private fun retryBuildsANewTun(whileStopping: () -> Unit = {}, change: () -> Unit) = runBlocking {
        startRunning()
        val stopping = CountDownLatch(1)
        val release = CountDownLatch(1)
        core.beforeWatcherExit = {
            stopping.countDown()
            assertTrue(release.await(5, TimeUnit.SECONDS))
        }
        controller.coreStopped(controller.session.value)
        try {
            assertTrue(stopping.await(5, TimeUnit.SECONDS))
            whileStopping()
        } finally {
            release.countDown()
        }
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
        val stopping = CountDownLatch(1)
        val release = CountDownLatch(1)
        core.beforeWatcherExit = {
            stopping.countDown()
            assertTrue(release.await(5, TimeUnit.SECONDS))
        }
        controller.coreStopped(controller.session.value)
        try {
            assertTrue(stopping.await(5, TimeUnit.SECONDS))
            assertFalse(host.tuns.single().closed)
            controller.stop()
        } finally {
            release.countDown()
        }
        await { it.status == Status.Stopped }
        assertEquals(1, host.tuns.single().closeCount)
        assertEquals(listOf("start", "stop"), core.events)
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
        assertEquals(listOf("start"), core.events)
        core.failure.complete("""{"epoch":1}""")
        assertTrue(await { it.status is Status.Failed }.recovering)
        assertTrue(controller.session.value.status.vpnTrafficPaused)
        assertFalse(host.tuns.single().closed)
        val recovered = await { it.generation > running.generation && it.status is Status.Running }
        assertEquals(running.request, recovered.request)
        assertEquals(listOf("start", "stop", "start"), core.events)
    }

    @Test
    fun revokingASystemSessionWhileHonkStopsPreventsRecovery() = runBlocking {
        assertTrue(controller.startSystem(host) != null)
        val running = await { it.status is Status.Running }
        val nativeStopping = CountDownLatch(1)
        val finishStop = CountDownLatch(1)
        core.beforeWatcherExit = {
            nativeStopping.countDown()
            assertTrue(finishStop.await(5, TimeUnit.SECONDS))
        }
        controller.coreStopped(running)
        try {
            assertTrue(nativeStopping.await(5, TimeUnit.SECONDS))
            assertEquals(Status.Stopping, controller.status.value)
            controller.revoke(host) { true }
        } finally {
            finishStop.countDown()
        }
        val revoked = await { it.status == Status.Failed(FailureReason.Revoked) }
        assertFalse(revoked.recovering)
        assertTrue(host.tuns.single().closed)
        assertNull(controller.restartAfterRestore(running.request))
        assertEquals(listOf("start", "stop"), core.events)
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
        assertEquals(listOf("start", "stop", "start", "stop"), core.events)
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
        val stopping = CountDownLatch(1)
        val release = CountDownLatch(1)
        core.beforeWatcherExit = {
            stopping.countDown()
            assertTrue(release.await(5, TimeUnit.SECONDS))
        }
        controller.stop()
        try {
            assertTrue(stopping.await(5, TimeUnit.SECONDS))
            controller.revoke(host) { false }
        } finally {
            release.countDown()
        }
        assertEquals(Status.Stopped, await { it.status.ended }.status)
        assertEquals(listOf("start", "stop"), core.events)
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

    private suspend fun startRunning() {
        assertTrue(controller.start(host, checkNotNull(controller.requestStart())))
        await { it.status is Status.Running }
    }

    private suspend fun refuseRebuild(): Session {
        core.startError = REFUSAL
        val generation = checkNotNull(controller.rebuild())
        return await { it.generation == generation && it.status is Status.Failed }
    }

    private suspend fun await(predicate: (Session) -> Boolean) = withTimeout(5_000) { controller.session.first(predicate) }

    private companion object {
        const val REFUSAL = """{"kind":"config_invalid","diagnostics":[]}"""
    }
}

internal class FakeTun(override val fd: Int) : Tun {
    @Volatile var closeCount = 0
        private set
    val closed get() = closeCount != 0

    override fun close() {
        closeCount++
    }
}

internal class FakeHost : TunHost {
    override fun cancelRestart() = Unit

    override val selfPackage = SELF
    override var mtu = TunRoutes.MTU
    override val protector = SocketProtector { true }
    override val owners = ConnectionOwners { _, _, _ -> 10123 }
    val routings = CopyOnWriteArrayList<AppRouting>()
    val mtus = CopyOnWriteArrayList<Int>()
    val tuns = CopyOnWriteArrayList<FakeTun>()
    val ipv6Choices = CopyOnWriteArrayList<Boolean>()
    var lastNat64: Ipv6Prefix? = null
        private set

    @Volatile var establishError: Throwable? = null

    @Volatile var establishAllowed = true

    @Volatile var beforeEstablish: () -> Unit = {}

    override fun installed(packages: Set<String>) = packages intersect setOf(FIREFOX)

    @Volatile var network = BootstrapDns(5, listOf("192.168.8.1:53"))

    override fun bootstrapDns() = network

    override fun establish(routing: AppRouting, ipv6Off: Boolean, mtu: Int, nat64: Ipv6Prefix?): Tun? {
        beforeEstablish()
        establishError?.let { throw it }
        if (!establishAllowed) return null
        routings += routing
        mtus += mtu
        ipv6Choices += ipv6Off
        lastNat64 = nat64
        return FakeTun(fd = 40 + tuns.size).also { tuns += it }
    }

    companion object {
        const val SELF = BuildConfig.APPLICATION_ID
        const val FIREFOX = "org.mozilla.firefox"
    }
}
