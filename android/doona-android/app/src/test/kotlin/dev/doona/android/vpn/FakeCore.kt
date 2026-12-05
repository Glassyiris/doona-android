package dev.doona.android.vpn

import dev.doona.android.data.network.UnderlyingNetwork
import dev.doona.android.honk.HonkExamples
import dev.doona.android.honk.NativeResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

internal open class FakeCore : EmbeddedCore {
    @Volatile var opened = """{"mode":"live"}"""

    @Volatile var openError: Throwable? = null

    @Volatile var startError: Throwable? = null

    @Volatile var stopError: Throwable? = null

    @Volatile var onStart: () -> Unit = {}

    @Volatile var stopGate: CountDownLatch? = null

    @Volatile var startGate: CountDownLatch? = null

    @Volatile var failure = CompletableDeferred<String>()

    @Volatile var beforeWatcherExit: () -> Unit = {}
    val startEntered = CountDownLatch(1)
    val watchEntered = CountDownLatch(1)
    val opens = CopyOnWriteArrayList<Pair<Int, String>>()
    val mtus = CopyOnWriteArrayList<Int>()
    val configs = CopyOnWriteArrayList<String>()
    val events = CopyOnWriteArrayList<String>()
    val changes = CopyOnWriteArrayList<String>()
    val samples = CopyOnWriteArrayList<Boolean>()
    val epochs = CopyOnWriteArrayList<Long>()
    val requests = CopyOnWriteArrayList<String>()

    @Volatile var protector: SocketProtector? = null

    override fun open(dataDir: String, initialConfigPath: String, workerThreads: Int, fallbackDnsJson: String): String {
        check(File(initialConfigPath).isFile)
        opens += workerThreads to fallbackDnsJson
        openError?.let { throw it }
        return opened
    }

    override fun start(tunFd: Int, mtu: Int, fallbackDnsJson: String, protector: SocketProtector) {
        startEntered.countDown()
        startGate?.await()
        events += "start"
        configs += fallbackDnsJson
        mtus += mtu
        this.protector = protector
        onStart()
        startError?.let { throw it }
        failure = CompletableDeferred()
    }

    override fun stop() {
        stopGate?.await()
        events += "stop"
        failure.complete("")
        stopError?.let { throw it }
    }

    override fun networkChanged(fallbackDnsJson: String) {
        changes += fallbackDnsJson
    }
    override fun sampleTraffic(includeUsage: Boolean) {
        samples += includeUsage
    }
    override suspend fun awaitFailure(lastEpoch: Long): String {
        val current = failure
        epochs += lastEpoch
        watchEntered.countDown()
        return current.await().also { beforeWatcherExit() }
    }

    override fun call(method: String, path: String, body: String?, headers: Map<String, String>): NativeResponse {
        requests += path
        return if (path == "/api/v1/runtime") NativeResponse(200, HonkExamples.RUNTIME) else NativeResponse(404, "")
    }
}

internal fun testOpener(core: EmbeddedCore, dir: File, io: CoroutineDispatcher, seed: suspend (File) -> Unit = {}, performance: suspend () -> Boolean = { false }) =
    CoreOpener(core, { dir }, io, seed, { UnderlyingNetwork(1, listOf("192.0.2.53:53")) }, performance)
