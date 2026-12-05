package dev.doona.android.vpn

import dev.doona.android.data.geo.GeoAssets
import dev.doona.android.honk.RestoreOffer
import kotlinx.coroutines.CompletableDeferred
import java.io.FileNotFoundException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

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

    @Volatile var startGate: CountDownLatch? = null

    /** What `stopTunnel` answers. */
    @Volatile var stopState = HonkState.STANDBY

    @Volatile var stopThrows: Throwable? = null

    @Volatile var stopGate: CountDownLatch? = null

    @Volatile var failure = CompletableDeferred<String>()

    @Volatile var beforeWatcherExit: () -> Unit = {}
    val watchEntered = CountDownLatch(1)
    val startEntered = CountDownLatch(1)

    /** `start` and `stop`, in the order they returned. */
    val events = CopyOnWriteArrayList<String>()
    val opens = CopyOnWriteArrayList<Open>()
    val starts = CopyOnWriteArrayList<Start>()

    /** Each `networkChanged` list. */
    val samples = CopyOnWriteArrayList<Boolean>()
    val networks = CopyOnWriteArrayList<String>()

    data class Open(val dataDir: String, val crashDir: String, val configPath: String, val workerThreads: Int)

    data class Start(val tunFd: Int, val mtu: Int, val dns: String)

    override fun open(dataDir: String, crashDir: String, configPath: String, workerThreads: Int): String? {
        opens += Open(dataDir, crashDir, configPath, workerThreads)
        openThrows?.let { throw it }
        return openError
    }

    override fun state(): String {
        stateThrows?.let { throw it }
        return state
    }

    override fun startTunnel(tunFd: Int, mtu: Int, dns: String, protector: SocketProtector): String? {
        failure = CompletableDeferred()
        startEntered.countDown()
        startGate?.await()
        events += "start"
        starts += Start(tunFd, mtu, dns)
        startThrows?.let { throw it }
        return startError
    }

    override fun stopTunnel(): String {
        stopGate?.await()
        failure.complete("")
        events += "stop"
        stopThrows?.let { throw it }
        return stopState
    }

    override fun sampleTraffic(includeUsage: Boolean) {
        samples += includeUsage
    }

    override suspend fun awaitFailure(lastEpoch: Long): String {
        val capture = failure
        watchEntered.countDown()
        return capture.await().also { beforeWatcherExit() }
    }

    override fun networkChanged(dns: String) {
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
