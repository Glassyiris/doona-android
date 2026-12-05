package dev.doona.android.vpn

import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * `libdoonacore.so`, loaded when this object is first used. The symbols are `Java_dev_doona_android_vpn_NativeCore_<name>`.
 * Kotlin forbids `@JvmStatic` on an override, so these are instance methods: the second JNI argument is this object,
 * not its class, and the core must not use it as a class.
 */
internal object NativeCore : HonkCore, NativeApi {
    init {
        System.loadLibrary("doonacore")
    }

    external override fun open(dataDir: String, crashDir: String, configPath: String, workerThreads: Int): String?

    external override fun state(): String

    external override fun startTunnel(tunFd: Int, mtu: Int, dns: String, protector: SocketProtector): String?

    external override fun stopTunnel(): String

    external override fun sampleTraffic(includeUsage: Boolean)

    private external fun awaitTunnelFailure(lastEpoch: Long): String

    override suspend fun awaitFailure(lastEpoch: Long): String = withContext(Dispatchers.IO) { awaitTunnelFailure(lastEpoch) }

    external override fun networkChanged(dns: String)

    override fun call(method: String, path: String, body: String?, headers: Map<String, String>) = api(method, path, body, headers)

    private external fun api(method: String, path: String, body: String?, headers: Map<String, String>): NativeResponse
}

/**
 * Gets the core from [load] on its first call instead of where it is built. Built with `{ NativeCore }`, that first call
 * is the opener's `open` on IO, where a missing or broken library becomes a failed open instead of a crash.
 */
internal class DeferredCore(load: () -> HonkCore) : HonkCore {
    private val core by lazy(load)

    override fun open(dataDir: String, crashDir: String, configPath: String, workerThreads: Int) = core.open(dataDir, crashDir, configPath, workerThreads)

    override fun state() = core.state()

    override fun startTunnel(tunFd: Int, mtu: Int, dns: String, protector: SocketProtector) = core.startTunnel(tunFd, mtu, dns, protector)

    override fun stopTunnel() = core.stopTunnel()

    override fun sampleTraffic(includeUsage: Boolean) = core.sampleTraffic(includeUsage)

    override suspend fun awaitFailure(lastEpoch: Long) = core.awaitFailure(lastEpoch)

    override fun networkChanged(dns: String) = core.networkChanged(dns)
}
