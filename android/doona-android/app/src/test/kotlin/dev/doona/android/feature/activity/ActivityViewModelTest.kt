package dev.doona.android.feature.activity

import dev.doona.android.engine.Engine
import dev.doona.android.engine.ErrorCode
import dev.doona.android.engine.Mode
import dev.doona.android.engine.Status
import dev.doona.android.engine.fake.FakeEngine
import dev.doona.android.feature.model.RvRouteMode
import dev.doona.android.honk.ActivityHonkFixtures
import dev.doona.android.honk.ActivityHonkFixtures.empty
import dev.doona.android.honk.ActivityHonkFixtures.refusingProbes
import dev.doona.android.honk.FakeHonk
import dev.doona.android.honk.HonkExamples
import dev.doona.android.honk.HonkFixtures
import dev.doona.android.honk.HonkRuntimeMode
import dev.doona.android.honk.epochMs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.ZoneOffset

/** [ActivityViewModel]: 活動 over honk ([ActivityHonkFixtures.sample]), with the tunnel's status and the mode from [FakeEngine]. */
@OptIn(ExperimentalCoroutinesApi::class)
class ActivityViewModelTest {
    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    /** Counts what 活動 must not do on its own (connect). */
    private class Recording(private val fake: Engine = FakeEngine(status = Status.Running(sinceEpochMs = 0))) : Engine by fake {
        var connects = 0

        override fun connect() {
            connects++
        }
    }

    /** honk answering a mode write with [mode], or refusing it with 503 when [mode] is null. */
    private fun FakeHonk.modeWrites(mode: String?) = apply {
        if (mode == null) {
            on("PUT", HonkFixtures.MODE_PATH, 503, HonkExamples.UNAVAILABLE)
        } else {
            on("PUT", HonkFixtures.MODE_PATH, 200, HonkFixtures.body("runtime-mode/rule").replace("\"rule\"", "\"$mode\""))
        }
    }

    /** The ViewModel with its profile read, followed while collected as the page does (`WhileSubscribed`). */
    private fun TestScope.shown(
        honk: FakeHonk = ActivityHonkFixtures.sample(),
        engine: Engine = Recording(),
        crash: Boolean = false,
        online: Flow<Boolean> = flowOf(true),
        refusals: ConnectRefusals = ConnectRefusals(),
        reachable: suspend () -> Boolean = { online.first() },
        onMode: (HonkRuntimeMode) -> Unit = {},
    ): ActivityViewModel {
        val work = UnconfinedTestDispatcher(testScheduler)
        val vm = ActivityViewModel(engine, honk, MutableStateFlow(crash), work, { NOW }, { ZoneOffset.UTC }, online, refusals, io = work, reachable = reachable, onMode = onMode)
        vm.load()
        backgroundScope.launch(work) { vm.ui.collect {} }
        return vm
    }

    private fun FakeHonk.reads(path: String) = calls.count { it.method == "GET" && it.path == path }

    private fun FakeHonk.exitAsks() = calls.filter { it.path == ActivityHonkFixtures.EXIT_IP_PATH }.map { it.body }

    /** Asks for the public address as the page does while it is on screen. */
    private fun TestScope.watching(vm: ActivityViewModel) = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.watchExit() }

    @Test
    fun `the public address is asked of the group the main node comes from, once, and only while the page is on screen`() = runTest {
        val honk = ActivityHonkFixtures.sample()
        val vm = shown(honk)
        assertEquals(emptyList<String?>(), honk.exitAsks())
        assertNull(vm.ui.value.state.exit)

        val page = watching(vm)
        assertEquals(listOf("""{"target":{"type":"group","group_id":"g-Proxy"},"ip_version":"auto"}"""), honk.exitAsks())
        assertEquals("203.0.113.7", vm.ui.value.state.exit?.address)
        assertEquals(epochMs("2026-11-22T10:20:00Z"), vm.ui.value.state.exit?.atEpochMs)
        assertFalse("the address reaches no text a log could take", "203.0.113.7" in vm.ui.value.toString())

        vm.load()
        advanceTimeBy(60 * ActivityViewModel.USAGE_MS)
        page.cancel()
        watching(vm)
        assertEquals("a read of the same way out, time and a return to the page ask nothing", 1, honk.exitAsks().size)
    }

    @Test
    fun `the public address is asked again when the node changes and when the VPN connects, never while it is not connected`() = runTest {
        val honk = ActivityHonkFixtures.sample()
        val engine = FakeEngine(status = Status.Stopped)
        val vm = shown(honk, engine)
        val page = watching(vm)
        assertEquals(0, honk.exitAsks().size)
        engine.status.value = Status.Starting
        assertEquals(0, honk.exitAsks().size)
        engine.status.value = Status.Running(sinceEpochMs = 1)
        assertEquals(1, honk.exitAsks().size)

        val proxy = HonkFixtures.body("groups/rv-sample-g-Proxy")
        val tcp = Regex(""""resolved_leaf_node_id":\s*"n-0001938f00000000"""")
        honk.on("GET", "/api/v1/groups/g-Proxy", 200, proxy.replace(tcp, """"resolved_leaf_node_id": "n-0001938e00000000""""))
        honk.on("POST", ActivityHonkFixtures.EXIT_IP_PATH, 200, ActivityHonkFixtures.exitIp(ipv4 = null, ipv6 = "2001:db8::7"))
        vm.load()
        assertEquals(2, honk.exitAsks().size)
        assertEquals("2001:db8::7", vm.ui.value.state.exit?.address)

        engine.status.value = Status.Stopped
        assertNull(vm.ui.value.state.exit)
        page.cancel()
        engine.status.value = Status.Running(sinceEpochMs = 2)
        assertEquals(2, honk.exitAsks().size)
        assertNull("the last connection's address is not this one's", vm.ui.value.state.exit)
        watching(vm)
        assertEquals(3, honk.exitAsks().size)
    }

    @Test
    fun `the profile is read again when the VPN connects and every 30 seconds while the page is on screen, and the address only when the way out changed`() = runTest {
        val honk = ActivityHonkFixtures.sample()
        val engine = FakeEngine(status = Status.Stopped)
        val vm = shown(honk, engine)
        val unseen = honk.reads("/api/v1/groups/g-Proxy")
        val page = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.watchProfile() }
        val watch = watching(vm)
        val reads = honk.reads("/api/v1/groups/g-Proxy")
        assertEquals("the page came on screen", unseen + 1, reads)
        engine.status.value = Status.Running(sinceEpochMs = 1)
        assertEquals(reads + 1, honk.reads("/api/v1/groups/g-Proxy"))
        assertEquals(1, honk.exitAsks().size)

        advanceTimeBy(ActivityViewModel.PROFILE_MS + 1)
        assertEquals(reads + 2, honk.reads("/api/v1/groups/g-Proxy"))
        advanceTimeBy(ActivityViewModel.PROFILE_MS)
        assertEquals(reads + 3, honk.reads("/api/v1/groups/g-Proxy"))
        assertEquals("a read that changes nothing asks nothing", 1, honk.exitAsks().size)

        val proxy = HonkFixtures.body("groups/rv-sample-g-Proxy")
        honk.on("GET", "/api/v1/groups/g-Proxy", 200, proxy.replace(""""exit": null""", """"exit": "n-exit""""))
        advanceTimeBy(ActivityViewModel.PROFILE_MS)
        assertEquals("the group's exit node changed", 2, honk.exitAsks().size)

        page.cancel()
        watch.cancel()
        advanceTimeBy(5 * ActivityViewModel.PROFILE_MS)
        assertEquals("nothing is read off screen", reads + 4, honk.reads("/api/v1/groups/g-Proxy"))
    }

    @Test
    fun `a public address honk cannot tell is none, with no failure shown`() = runTest {
        val honk = ActivityHonkFixtures.sample()
        for (answer in listOf(503 to HonkExamples.UNAVAILABLE, 200 to ActivityHonkFixtures.exitIp(ipv4 = null))) {
            honk.on("POST", ActivityHonkFixtures.EXIT_IP_PATH, answer.first, answer.second)
            val vm = shown(honk)
            watching(vm)
            assertNull(vm.ui.value.state.exit)
            assertNull(vm.ui.value.failure)
            assertNull(vm.ui.value.notice)
            assertNull(vm.ui.value.readError)
        }
    }

    @Test
    fun `全域 pinned to a node asks of that node, and 直連 asks nothing`() = runTest {
        val honk = ActivityHonkFixtures.sample()
        val pinned = HonkFixtures.body("runtime-mode/rv-sample-global").replace(Regex(""""kind":\s*"group""""), """"kind":"node"""").replace("g-Proxy", "n-0001938e00000000")
        honk.on("GET", HonkFixtures.MODE_PATH, 200, pinned)
        watching(shown(honk))
        assertEquals(listOf("""{"target":{"type":"node","node_id":"n-0001938e00000000"},"ip_version":"auto"}"""), honk.exitAsks())

        val direct = ActivityHonkFixtures.sample().apply { on("GET", HonkFixtures.MODE_PATH, 200, HonkFixtures.body("runtime-mode/rule").replace("\"rule\"", "\"direct\"")) }
        watching(shown(direct))
        assertEquals(emptyList<String?>(), direct.exitAsks())
    }

    @Test
    fun `全域 pinned to a group no traffic has used yet asks of that group, not of the main one`() = runTest {
        val honk = ActivityHonkFixtures.sample()
        honk.on("GET", HonkFixtures.MODE_PATH, 200, HonkFixtures.body("runtime-mode/rv-sample-global").replace("g-Proxy", "g-HK"))
        val hk = HonkFixtures.body("groups/rv-sample-g-HK").replaceFirst(""""resolved_leaf_node_id": "n-0001938f00000000"""", """"resolved_leaf_node_id": null""")
        honk.on("GET", "/api/v1/groups/g-HK", 200, hk)
        watching(shown(honk))
        assertEquals(listOf("""{"target":{"type":"group","group_id":"g-HK"},"ip_version":"auto"}"""), honk.exitAsks())
    }

    @Test
    fun notificationReadsOnlyTheSelectedOutbound() {
        val honk = FakeHonk().apply { on("GET", HonkFixtures.MODE_PATH, 200, HonkFixtures.body("runtime-mode/rule").replace("\"rule\"", "\"direct\"")) }
        assertEquals(MainOutbound(RvRouteMode.Direct, null), readMainOutbound(honk))
        assertEquals(listOf(HonkFixtures.MODE_PATH), honk.calls.map { it.path })

        val sample = HonkFixtures.rvSample()
        sample.on("GET", HonkFixtures.MODE_PATH, 200, HonkFixtures.body("runtime-mode/rv-sample-global"))
        assertEquals(MainOutbound(RvRouteMode.Global, "Hong Kong 02 IPLC"), readMainOutbound(sample))
        assertEquals(listOf(HonkFixtures.MODE_PATH, "/api/v1/groups/g-Proxy", "/api/v1/nodes/n-0001938f00000000"), sample.calls.map { it.path })

        sample.calls.clear()
        sample.on("GET", HonkFixtures.MODE_PATH, 200, HonkFixtures.body("runtime-mode/rule"))
        sample.on("GET", "/api/v1/rules", 200, """{"fallback":{"outbound":"direct","source":null}}""")
        assertEquals(MainOutbound(RvRouteMode.Rule, null), readMainOutbound(sample))
        assertEquals(listOf(HonkFixtures.MODE_PATH, "/api/v1/rules"), sample.calls.map { it.path })
    }

    @Test
    fun noHistoryDoesNotHideAnIndependentLiveReading() = runTest {
        val honk = ActivityHonkFixtures.sample()
        honk.on("GET", ActivityHonkFixtures.HERO_HISTORY_PATH, 404, """{"error":{"code":"capability_not_supported","message":"History recording is disabled"},"request_id":"r1"}""")
        val body = HonkExamples.RUNTIME.replace("\"32768\"", "\"2000000\"")
        honk.on("GET", HonkExamples.RUNTIME_PATH, 200, body.replace("\"4096\"", "null"))
        val model = shown(honk)
        val state = model.ui.value.state
        assertEquals(2_000_000.0, state.liveRate(state.downRate))
        assertNull(state.liveRate(state.upRate))
        honk.on("GET", HonkExamples.RUNTIME_PATH, 200, body.replace("\"4096\"", "\"0\""))
        advanceTimeBy(ActivityViewModel.TICK_MS + 1)
        assertEquals(0uL, model.ui.value.state.upRate)
    }

    @Test
    fun `the sample maps to the page model`() = runTest {
        val ui = shown().ui.value
        assertFalse(ui.loading)
        assertNull(ui.notice)
        assertEquals(RvRouteMode.Rule, ui.state.mode)
        assertEquals("Hong Kong 02 IPLC", ui.state.node?.name)
        assertEquals(ui.state.node?.id, ui.cards.mainNodeId)
        assertEquals(listOf("Streaming", null, "AI"), ui.rules!!.map { it.label })
        assertEquals(2, ui.subscriptions.size)
        assertEquals(48, ui.nodes.size)
        assertEquals(12f, ui.cards.nowHour)
        assertEquals(14, ui.cards.ruleCount)
        assertTrue(checkNotNull(ui.state.downRate) > 0u)
        assertEquals(60, ui.state.downHistory.size)
    }

    @Test
    fun `活動 never connects, whatever it is asked`() = runTest {
        val engine = Recording()
        val honk = ActivityHonkFixtures.sample().modeWrites("direct")
        val vm = shown(honk, engine = engine)
        listOf(ActivityAction.SetMode(Mode.Direct), ActivityAction.TestLatency, ActivityAction.Retry, ActivityAction.Disconnect).forEach(vm::onAction)
        honk.modeWrites(null)
        vm.onAction(ActivityAction.SetMode(Mode.Global))
        vm.onAction(ActivityAction.Retry)
        assertEquals(0, engine.connects)
    }

    @Test
    fun `disconnect stops the tunnel`() = runTest {
        val vm = shown()
        vm.onAction(ActivityAction.Disconnect)
        assertEquals(Status.Stopped, vm.ui.value.state.status)
    }

    @Test
    fun `with no mode from honk the page shows none, not the engine's, and offers no switch`() = runTest {
        val honk = ActivityHonkFixtures.sample().apply { on("GET", HonkFixtures.MODE_PATH, 503, HonkExamples.UNAVAILABLE) }
        val vm = shown(honk, Recording(FakeEngine(status = Status.Running(sinceEpochMs = 0))))
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.modeWritable.collect {} }
        val ui = vm.ui.value
        assertNull(ui.state.mode)
        assertNull(ui.state.node)
        assertFalse(vm.modeWritable.value)
        assertTrue(checkNotNull(ui.state.downRate) > 0u)
        assertEquals(listOf("Streaming", null, "AI"), ui.rules!!.map { it.label })
    }

    @Test
    fun `a mode doona does not know shows none and the page stays up`() = runTest {
        val honk = ActivityHonkFixtures.sample().apply { on("GET", HonkFixtures.MODE_PATH, 200, HonkFixtures.body("runtime-mode/rule").replace("\"rule\"", "\"script\"")) }
        val ui = shown(honk).ui.value
        assertNull(ui.state.mode)
        assertEquals(listOf("Streaming", null, "AI"), ui.rules!!.map { it.label })
    }

    @Test
    fun `direct mode shows no active node`() = runTest {
        val vm = shown(ActivityHonkFixtures.sample().modeWrites("direct"))
        vm.onAction(ActivityAction.SetMode(Mode.Direct))
        assertEquals(RvRouteMode.Direct, vm.ui.value.state.mode)
        assertNull(vm.ui.value.state.node)
    }

    @Test
    fun `the rules' bytes are read every five seconds and the traffic every second, only while the page is shown`() = runTest {
        val honk = ActivityHonkFixtures.sample()
        val work = UnconfinedTestDispatcher(testScheduler)
        val engine = FakeEngine(status = Status.Running(0))
        val vm = ActivityViewModel(engine, honk, MutableStateFlow(false), work, { NOW }, { ZoneOffset.UTC }, io = StandardTestDispatcher(testScheduler))
        vm.load()
        val shown = backgroundScope.launch(work) { vm.ui.collect {} }
        advanceTimeBy(ActivityViewModel.USAGE_MS * 3 + 1)
        assertEquals(4, honk.reads(RULES))
        assertEquals(16, honk.reads(HonkExamples.RUNTIME_PATH))
        shown.cancel()
        // WhileSubscribed keeps the upstream five seconds after the last collector leaves.
        advanceTimeBy(5_001)
        val stopped = honk.calls.size
        advanceTimeBy(ActivityViewModel.USAGE_MS * 10)
        assertEquals(stopped, honk.calls.size)
    }

    @Test
    fun `the profile is read once per load, not on each read of the rules' bytes`() = runTest {
        val honk = ActivityHonkFixtures.sample()
        shown(honk)
        assertEquals(1, honk.reads(RULES))
        assertEquals(1, honk.reads(ActivityHonkFixtures.USAGE_TODAY_PATH))
        assertEquals(0, honk.reads(ActivityHonkFixtures.USAGE_PATH))
        advanceTimeBy(ActivityViewModel.USAGE_MS * 3 + 1)
        assertEquals(1, honk.reads("/api/v1/nodes"))
        assertEquals(1, honk.reads(HonkFixtures.MODE_PATH))
    }

    @Test
    fun `a failed read keeps what was shown`() = runTest {
        val honk = ActivityHonkFixtures.sample()
        val vm = shown(honk)
        val nodes = vm.ui.value.nodes
        honk.on("GET", "/api/v1/nodes", 503, HonkExamples.UNAVAILABLE)
        honk.on("GET", RULES, 503, HonkExamples.UNAVAILABLE)
        vm.load()
        advanceTimeBy(ActivityViewModel.USAGE_MS + 1)
        assertEquals(nodes, vm.ui.value.nodes)
        assertEquals(listOf("Streaming", null, "AI"), vm.ui.value.rules!!.map { it.label })
    }

    @Test
    fun `no network shows the offline notice, and a refused consent comes first while not connected`() = runTest {
        val online = MutableStateFlow(false)
        val refusals = ConnectRefusals()
        val honk = ActivityHonkFixtures.sample()
        val vm = shown(honk, engine = Recording(FakeEngine()), online = online, refusals = refusals)
        assertEquals(RvActivityNotice.Offline, vm.ui.value.notice)
        // Offline, a latency test fails at once and probes nothing, rather than leave the last latency standing.
        vm.onAction(ActivityAction.TestLatency)
        assertEquals(RvActivityFailure(RvActivityAttempt.TestLatency, ErrorCode.Offline, ActivityAction.TestLatency), vm.ui.value.failure)
        assertEquals(0, honk.calls.count { it.method == "POST" })
        refusals.vpn.value = true
        assertEquals(RvActivityNotice.ConsentDenied, vm.ui.value.notice)
        refusals.vpn.value = false
        online.value = true
        assertNull(vm.ui.value.notice)
        refusals.notifications.value = true
        assertEquals(RvActivityNotice.NotifyDenied, vm.ui.value.notice)
    }

    @Test
    fun `a latency test before the offline notice appears probes nothing`() = runTest {
        val honk = ActivityHonkFixtures.sample()
        val vm = shown(honk, reachable = { false })
        vm.onAction(ActivityAction.TestLatency)
        assertEquals(ErrorCode.Offline, vm.ui.value.failure?.code)
        assertEquals(0, honk.calls.count { it.method == "POST" })
    }

    @Test
    fun `a mode the user chose is kept, one only read is not`() = runTest {
        val honk = ActivityHonkFixtures.sample().modeWrites("direct")
        honk.on("GET", HonkFixtures.MODE_PATH, 200, HonkFixtures.body("runtime-mode/rule"))
        val kept = mutableListOf<Mode?>()
        val vm = shown(honk, onMode = { kept += it.engineMode })
        vm.onAction(ActivityAction.SetMode(Mode.Direct))
        vm.load()
        assertEquals(listOf(Mode.Direct), kept)
    }

    @Test
    fun `a failed mode switch shows its banner until a retry succeeds`() = runTest {
        val honk = ActivityHonkFixtures.sample().modeWrites(null)
        val kept = mutableListOf<Mode?>()
        val vm = shown(honk, onMode = { kept += it.engineMode })
        vm.onAction(ActivityAction.SetMode(Mode.Direct))
        assertEquals(RvActivityFailure(RvActivityAttempt.SwitchMode, ErrorCode.Busy, ActivityAction.SetMode(Mode.Direct)), vm.ui.value.failure)
        assertEquals(RvRouteMode.Rule, vm.ui.value.state.mode)
        assertEquals(emptyList<Mode?>(), kept)
        honk.modeWrites("direct")
        vm.onAction(ActivityAction.Retry)
        assertEquals(listOf(Mode.Direct), kept)
        assertNull(vm.ui.value.failure)
        assertEquals(RvRouteMode.Direct, vm.ui.value.state.mode)
    }

    @Test
    fun `a latency test probes every node once and reads the profile again, and a refused one shows its banner until the next succeeds`() = runTest {
        val honk = ActivityHonkFixtures.sample().refusingProbes()
        val vm = shown(honk)
        vm.onAction(ActivityAction.TestLatency)
        assertEquals(RvActivityFailure(RvActivityAttempt.TestLatency, ErrorCode.Busy, ActivityAction.TestLatency), vm.ui.value.failure)
        honk.on("POST", ActivityHonkFixtures.PROBES_PATH, 202, HonkFixtures.body("probes/queued"))
        honk.on("GET", "/api/v1/operations/op-01HZX4K8W9", 200, HonkFixtures.body("operations/probe-complete"))
        val probes = honk.calls.count { it.method == "POST" }
        vm.onAction(ActivityAction.Retry)
        // The main group holds all 48 nodes of the 8 groups.
        advanceTimeBy(2_001)
        assertNull(vm.ui.value.failure)
        val targets = honk.calls.filter { it.method == "POST" }.drop(probes).map { it.body.orEmpty() }
        assertEquals(1, targets.size)
        assertTrue("\"group_id\":\"g-Proxy\"" in targets.single())
        assertEquals(3, honk.reads("/api/v1/nodes"))
    }

    @Test
    fun `a crash offer and a profile with no subscription and no node are notices`() = runTest {
        assertEquals(RvActivityNotice.Crash, shown(crash = true).ui.value.notice)
        val empty = shown(ActivityHonkFixtures.sample().empty())
        assertEquals(RvActivityNotice.NoSubscription, empty.ui.value.notice)
        assertFalse(empty.ui.value.hasSubscriptions)
    }

    @Test
    fun `the page waits while the engine is not ready`() = runTest {
        val engine = FakeEngine()
        engine.ready.value = false
        val vm = shown(engine = engine)
        assertTrue(vm.ui.value.loading)
        engine.ready.value = true
        assertFalse(vm.ui.value.loading)
    }

    @Test
    fun `honk is read again each time the engine turns ready, as after a restore`() = runTest {
        val engine = FakeEngine()
        engine.ready.value = false
        val honk = ActivityHonkFixtures.sample()
        shown(honk, engine)
        assertEquals(1, honk.reads(HonkFixtures.MODE_PATH))
        engine.ready.value = true
        assertEquals(2, honk.reads(HonkFixtures.MODE_PATH))
        engine.ready.value = false
        engine.ready.value = true
        assertEquals(3, honk.reads(HonkFixtures.MODE_PATH))
    }

    private companion object {
        /** Noon UTC. */
        const val NOW = 12L * 3_600_000
    }
}

private const val RULES = "/api/v1/rules"
