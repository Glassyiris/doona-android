package dev.doona.android.vpn

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.data.network.BootstrapDns
import dev.doona.android.engine.PerApp
import dev.doona.android.engine.Status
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch

/** A network with addresses but no IPv6 default route cannot carry IPv6, so the tunnel does not advertise it. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class TunnelIpv6RouteTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val core = FakeCore()
    private val host = FakeHost()
    private var userIpv6Off = false
    private val startGate = CountDownLatch(1)
    private val controller = TunnelController(
        core,
        CoreOpener(core, { folder.root }, Dispatchers.IO, testHonkFiles()),
        { PerApp() },
        scope,
        killProcess = { error("unexpected watchdog") },
        endDebugCapture = {},
        expireDebugCapture = { null },
        ipv6Off = { userIpv6Off },
    )
    private val lane = scope.launch(Dispatchers.IO.limitedParallelism(1)) { controller.run() }

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        withTimeout(5_000) { lane.join() }
    }

    private fun startRunning() {
        assertTrue(controller.start(host, checkNotNull(controller.requestStart())))
        awaitRunning()
    }

    private fun awaitRunning() = runBlocking { withTimeout(5_000) { controller.status.first { it is Status.Running } } }

    private fun awaitStarts(count: Int) = runBlocking { withTimeout(5_000) { while (core.starts.size < count) delay(10) } }

    private fun awaitNetworks(count: Int) = runBlocking { withTimeout(5_000) { while (core.networks.size < count) delay(10) } }

    @Test
    fun aNetworkWithNoIpv6DefaultRouteStartsTheTunnelWithIpv6Off() {
        host.network = BootstrapDns(5, listOf("192.168.8.1:53"), ipv6Route = false)
        startRunning()
        assertEquals(listOf(true), host.ipv6Choices)
        assertTrue(core.starts.single().ipv6Off)
    }

    @Test
    fun aNat64NetworkKeepsIpv6OnWithoutADefaultRoute() {
        host.network = BootstrapDns(5, listOf("192.168.8.1:53"), "fd00:64::/96", ipv6Route = false)
        startRunning()
        assertEquals(listOf(false), host.ipv6Choices)
        assertFalse(core.starts.single().ipv6Off)
    }

    @Test
    fun theUserSettingStillTurnsIpv6OffOnANetworkWithARoute() {
        userIpv6Off = true
        startRunning()
        assertEquals(listOf(true), host.ipv6Choices)
    }

    @Test
    fun aReportThatTakesTheRouteAwayRebuildsOnceAndOnlyThen() {
        startRunning()
        assertEquals(listOf(false), host.ipv6Choices)
        val servers = host.network.servers
        host.network = BootstrapDns(5, servers, ipv6Route = false)
        controller.refreshBootstrapDns(controller.networkEpoch.value, 5, servers, ipv6Route = false)
        awaitStarts(2)
        awaitRunning()
        assertEquals(listOf(false, true), host.ipv6Choices)
        // The report the rebuild's own read echoes, the same report again, and a lost network: none rebuilds, and the
        // route alone is no news for honk's resolvers.
        val epoch = controller.networkEpoch.value
        val running = controller.session.value.generation
        controller.refreshBootstrapDns(epoch, 5, servers, ipv6Route = false)
        controller.refreshBootstrapDns(epoch, 5, servers, ipv6Route = false)
        controller.refreshBootstrapDns(epoch, null, emptyList())
        // The loss is the last command, and honk hears of it only once it ran: both earlier reports were decided by then,
        // and a rebuild either asks for would have taken a new generation.
        awaitNetworks(1)
        assertEquals(listOf(""), core.networks)
        assertEquals(running, controller.session.value.generation)
        assertEquals(listOf(false, true), host.ipv6Choices)
    }

    @Test
    fun aRouteTakenAndGivenBackWhileTheLaneIsBusyRebuildsNothing() {
        val epoch = holdTheLaneInTheStart()
        // Both reports queue behind the start. The network has its route again by the time the first one runs.
        controller.refreshBootstrapDns(epoch, 5, host.network.servers, ipv6Route = false)
        controller.refreshBootstrapDns(epoch, 5, host.network.servers)
        // A report for another network, the last command: honk hears of it once the two before it were decided.
        controller.refreshBootstrapDns(epoch, 6, listOf("10.0.0.1:53"))
        assertNothingRebuilt()
    }

    @Test
    fun aRouteTakenAndTheNetworkLostWhileTheLaneIsBusyRebuildsNothing() {
        val epoch = holdTheLaneInTheStart()
        controller.refreshBootstrapDns(epoch, 5, host.network.servers, ipv6Route = false)
        controller.refreshBootstrapDns(epoch, null, emptyList())
        assertNothingRebuilt()
    }

    /** Starts the tunnel on a network with its route, holds the lane inside honk's start and returns the epoch it read it in. */
    private fun holdTheLaneInTheStart(): Long {
        core.startGate = startGate
        assertTrue(controller.start(host, checkNotNull(controller.requestStart())))
        core.startEntered.await()
        return controller.networkEpoch.value
    }

    /** Lets the start finish, then the queued reports run; the last one of them gives honk a resolver list. */
    private fun assertNothingRebuilt() {
        // The start's generation is the one it will run under; a rebuild a queued report asked for would take a new one.
        val running = controller.session.value.generation
        startGate.countDown()
        awaitRunning()
        awaitNetworks(1)
        assertEquals(running, controller.session.value.generation)
        assertEquals(listOf(false), host.ipv6Choices)
        assertEquals(1, core.starts.size)
    }
}
