package dev.doona.android.vpn

import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal interface EmbeddedCore : NativeApi {
    fun open(dataDir: String, initialConfigPath: String, workerThreads: Int, fallbackDnsJson: String): String
    fun start(tunFd: Int, mtu: Int, fallbackDnsJson: String, protector: SocketProtector)
    fun stop()
    fun networkChanged(fallbackDnsJson: String)
    fun sampleTraffic(includeUsage: Boolean)
    suspend fun awaitFailure(lastEpoch: Long): String
}

/** Instance methods: JNI's second argument is the Kotlin singleton, not a Class. */
internal object NativeCore : EmbeddedCore {
    init {
        System.loadLibrary("doonacore")
    }

    fun ensureLoaded() = Unit

    external override fun open(dataDir: String, initialConfigPath: String, workerThreads: Int, fallbackDnsJson: String): String
    external override fun start(tunFd: Int, mtu: Int, fallbackDnsJson: String, protector: SocketProtector)
    external override fun stop()
    external override fun networkChanged(fallbackDnsJson: String)
    external override fun sampleTraffic(includeUsage: Boolean)
    private external fun awaitTunnelFailure(lastEpoch: Long): String
    private external fun api(method: String, path: String, body: String?, headers: Map<String, String>): NativeResponse

    override suspend fun awaitFailure(lastEpoch: Long): String = withContext(Dispatchers.IO) { awaitTunnelFailure(lastEpoch) }

    override fun call(method: String, path: String, body: String?, headers: Map<String, String>) = api(method, path, body, headers)
}

/** Loading libdoonacore happens on the opener's IO thread, not during Application construction. */
internal class DeferredCore(load: () -> EmbeddedCore) : EmbeddedCore {
    private val core by lazy(load)

    override fun open(dataDir: String, initialConfigPath: String, workerThreads: Int, fallbackDnsJson: String) = core.open(dataDir, initialConfigPath, workerThreads, fallbackDnsJson)
    override fun start(tunFd: Int, mtu: Int, fallbackDnsJson: String, protector: SocketProtector) = core.start(tunFd, mtu, fallbackDnsJson, protector)
    override fun stop() = core.stop()
    override fun networkChanged(fallbackDnsJson: String) = core.networkChanged(fallbackDnsJson)
    override fun sampleTraffic(includeUsage: Boolean) = core.sampleTraffic(includeUsage)
    override suspend fun awaitFailure(lastEpoch: Long) = core.awaitFailure(lastEpoch)
    override fun call(method: String, path: String, body: String?, headers: Map<String, String>) = core.call(method, path, body, headers)
}
