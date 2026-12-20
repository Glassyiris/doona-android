package dev.doona.android.vpn

import dev.doona.android.BuildConfig
import dev.doona.android.data.geo.GeoAssets
import dev.doona.android.data.network.BootstrapDns
import dev.doona.android.engine.PerApp
import dev.doona.android.engine.Status
import dev.doona.android.honk.RestoreOffer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicLong

/** honk's JNI surface for the tests: it logs every call and can hold, fail or refuse one. */
internal class FakeCore : HonkCore {
    /** What `open` answers: null opens, a JSON string is honk's refusal. */
    @Volatile var openError: String? = null

    @Volatile var openThrows: Throwable? = null

    /** What `state` answers. */
    @Volatile var state = HonkState.STANDBY

    @Volatile var stateThrows: Throwable? = null

    /** What `startTunnel` answers: null runs the tunnel, a JSON string is honk's `EmbedStartError`. */
    @Volatile var startError: String? = null

    @Volatile var startThrows: Throwable? = null

    @Volatile var replacePolicyThrows: Throwable? = null

    @Volatile var startGate: CountDownLatch? = null

    @Volatile var openGate: CountDownLatch? = null

    /** What [tunnelExit] answers. */
    @Volatile var tunnelExit: String? = null

    /** What `stopTunnel` answers. */
    @Volatile var stopState = HonkState.STANDBY

    @Volatile var stopThrows: Throwable? = null

    @Volatile var stopGate: CountDownLatch? = null

    @Volatile var failure = CompletableDeferred<String>()

    @Volatile var networkThrows: Throwable? = null

    @Volatile var beforeWatcherExit: () -> Unit = {}
    val watchEntered = CountDownLatch(1)
    val startEntered = CountDownLatch(1)
    val openEntered = CountDownLatch(1)

    /** `start`, `stop`, and `replaceAppRoutingPolicy` in call order. */
    val events = CopyOnWriteArrayList<String>()
    val opens = CopyOnWriteArrayList<Open>()
    val starts = CopyOnWriteArrayList<Start>()
    val appPolicies = CopyOnWriteArrayList<AppPolicyCall>()
    private val policyGeneration = AtomicLong(0)

    /** The callbacks the last start/open was given. */
    @Volatile var owners: ConnectionOwners? = null

    @Volatile var openResolver: HostResolver? = null

    @Volatile var tunnelResolver: HostResolver? = null

    /** Each `networkChanged` list. */
    val samples = CopyOnWriteArrayList<Boolean>()
    val networks = CopyOnWriteArrayList<String>()

    data class Open(val dataDir: String, val crashDir: String, val configPath: String, val workerThreads: Int)

    data class Start(
        val tunFd: Int,
        val mtu: Int,
        val dns: String,
        val ipv6Off: Boolean,
        val virtualDnsIps: String = TunRoutes.DNS,
    )

    data class AppPolicyCall(val mode: Int, val uids: List<Int>, val unknownDirect: Boolean)

    override fun open(dataDir: String, crashDir: String, configPath: String, workerThreads: Int, resolver: HostResolver?): String? {
        openResolver = resolver
        opens += Open(dataDir, crashDir, configPath, workerThreads)
        openEntered.countDown()
        openGate?.await()
        openThrows?.let { throw it }
        return openError
    }

    override fun state(): String {
        stateThrows?.let { throw it }
        return state
    }

    override fun startTunnel(
        tunFd: Int,
        mtu: Int,
        dns: String,
        ipv6Off: Boolean,
        protector: SocketProtector,
        owners: ConnectionOwners,
        resolver: HostResolver?,
        virtualDnsIps: String,
    ): String? {
        failure = CompletableDeferred()
        this.owners = owners
        tunnelResolver = resolver
        startEntered.countDown()
        startGate?.await()
        events += "start"
        starts += Start(tunFd, mtu, dns, ipv6Off, virtualDnsIps)
        startThrows?.let { throw it }
        return startError
    }

    override fun replaceAppRoutingPolicy(mode: Int, uids: IntArray, unknownDirect: Boolean): Long {
        events += "replaceAppRoutingPolicy"
        appPolicies += AppPolicyCall(mode, uids.toList(), unknownDirect)
        replacePolicyThrows?.let { throw it }
        return policyGeneration.incrementAndGet()
    }

    override fun stopTunnel(): String {
        stopGate?.await()
        failure.complete("")
        events += "stop"
        stopThrows?.let { throw it }
        return stopState
    }

    override fun tunnelExit(): String? = tunnelExit

    override fun sampleTraffic(includeUsage: Boolean) {
        samples += includeUsage
    }

    override suspend fun awaitFailure(lastEpoch: Long): String {
        val capture = failure
        watchEntered.countDown()
        return capture.await().also { beforeWatcherExit() }
    }

    override fun networkChanged(dns: String) {
        networkThrows?.let { throw it }
        networks += dns
    }
}

/** A [HonkFiles] that writes a stand-in `initial.dae` and installs no geo file. */
internal fun testHonkFiles() = HonkFiles(
    GeoAssets { throw FileNotFoundException(it) },
    head = { "global { data_dir: '@DATA_DIR@' }" },
    template = { "routing { fallback: direct }" },
)

/** Engine notices nobody reads. */
internal object NoNotices : EngineNotices {
    override fun showRecovery(offer: RestoreOffer?) = Unit

    override fun dismissUnusable() = Unit

    override fun showStartRefused() = Unit
}

internal class FakeTun(override val fd: Int) : Tun {
    @Volatile var closeCount = 0
        private set
    val closed get() = closeCount != 0

    override fun close() {
        closeCount++
    }
}

internal class FakeHost(
    installed: Map<String, Int> = mapOf(FIREFOX to FIREFOX_UID),
    initialNetwork: BootstrapDns = BootstrapDns(5, listOf("192.168.8.1:53")),
) : TunHost {
    override fun cancelRestart() = Unit

    override val selfPackage = SELF
    override var mtu = TunRoutes.MTU
    override var isLockdown = false
    override val protector = SocketProtector { _, _ -> true }
    override val owners = ConnectionOwners { _, _, _, _, _ -> 10123 }
    override val hostResolver = HostResolver { null }
    val uids = ConcurrentHashMap(installed)
    val mtus = CopyOnWriteArrayList<Int>()
    val tuns = CopyOnWriteArrayList<FakeTun>()
    val ipv6Choices = CopyOnWriteArrayList<Boolean>()
    var lastNat64: Ipv6Prefix? = null
        private set

    @Volatile var establishError: Throwable? = null

    @Volatile var establishAllowed = true

    @Volatile var beforeEstablish: () -> Unit = {}

    override fun packageUid(name: String): Int? = uids[name]

    @Volatile var network = initialNetwork

    override fun bootstrapDns() = network

    override fun establish(ipv6Off: Boolean, mtu: Int, nat64: Ipv6Prefix?): Tun? {
        beforeEstablish()
        establishError?.let { throw it }
        if (!establishAllowed) return null
        mtus += mtu
        ipv6Choices += ipv6Off
        lastNat64 = nat64
        return FakeTun(fd = 40 + tuns.size).also { tuns += it }
    }

    companion object {
        const val SELF = BuildConfig.APPLICATION_ID
        const val FIREFOX = "org.mozilla.firefox"
        const val FIREFOX_UID = 10100
    }
}

/** A [FakeHost] with only [installed] packages and empty bootstrap DNS, for engine-level tests. */
internal fun fakeHost(vararg installed: String) = FakeHost(
    installed = installed.withIndex().associate { (i, name) -> name to (FakeHost.FIREFOX_UID + i) },
    initialNetwork = BootstrapDns(null, emptyList()),
)

/** Shared real-thread [TunnelController] harness for VPN controller and recovery test suites. */
internal class TunnelHarness(
    dir: () -> File,
    perApp: suspend () -> PerApp = { PerApp() },
    killProcess: () -> Unit = { error("unexpected watchdog") },
    startBoundMs: Long = TunnelController.START_BOUND_MS,
    stopDeadlineMs: Long = TunnelController.STOP_DEADLINE_MS,
    ipv6Off: suspend () -> Boolean = { false },
) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val core = FakeCore()
    val host = FakeHost()
    val controller = TunnelController(
        core = core,
        opener = CoreOpener(core, dir, Dispatchers.IO, testHonkFiles()),
        perApp = perApp,
        scope = scope,
        killProcess = killProcess,
        endDebugCapture = {},
        expireDebugCapture = { null },
        startBoundMs = startBoundMs,
        stopDeadlineMs = stopDeadlineMs,
        ipv6Off = ipv6Off,
    )
    lateinit var lane: Job
        private set

    fun launch() {
        lane = scope.launch(Dispatchers.IO.limitedParallelism(1)) { controller.run() }
    }

    fun tearDown() = runBlocking {
        scope.cancel()
        if (::lane.isInitialized) withTimeout(5_000) { lane.join() }
    }

    suspend fun awaitStatus(predicate: (Status) -> Boolean): Status = withTimeout(5_000) { controller.status.first(predicate) }

    suspend fun awaitSession(predicate: (Session) -> Boolean): Session = withTimeout(5_000) { controller.session.first(predicate) }

    suspend fun startRunning(): Status.Running {
        check(controller.start(host, checkNotNull(controller.requestStart())))
        return awaitStatus { it is Status.Running } as Status.Running
    }
}
