package dev.doona.android.vpn

import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeResponse
import dev.doona.android.honk.NativeStream
import dev.doona.android.honk.NativeStreamItem
import dev.doona.android.honk.nativeJson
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

    external fun validGeoAsset(path: String): Boolean

    private external fun daeHttpOriginsJson(text: String): String

    override fun daeHttpOrigins(text: String): List<String> = nativeJson.decodeFromString(daeHttpOriginsJson(text))

    external override fun open(dataDir: String, crashDir: String, configPath: String, workerThreads: Int, resolver: HostResolver?): String?

    external override fun state(): String

    external override fun startTunnel(
        tunFd: Int,
        mtu: Int,
        dns: String,
        ipv6Off: Boolean,
        protector: SocketProtector,
        owners: ConnectionOwners,
        resolver: HostResolver?,
        virtualDnsIps: String,
    ): String?

    external override fun replaceAppRoutingPolicy(mode: Int, uids: IntArray, unknownDirect: Boolean): Long

    external override fun stopTunnel(): String

    external override fun tunnelExit(): String?

    external override fun sampleTraffic(includeUsage: Boolean)

    private external fun awaitTunnelFailure(lastEpoch: Long): String

    override suspend fun awaitFailure(lastEpoch: Long): String = withContext(Dispatchers.IO) { awaitTunnelFailure(lastEpoch) }

    external override fun networkChanged(dns: String)

    override fun call(method: String, path: String, body: String?, headers: Map<String, String>) = api(method, path, body, headers)

    private external fun api(method: String, path: String, body: String?, headers: Map<String, String>): NativeResponse

    override fun stream(path: String, lastEventId: String?): NativeStream {
        val handle = streamOpen(path, lastEventId)
        return object : NativeStream {
            override fun next() = streamNext(handle)

            override fun close() = streamClose(handle)
        }
    }

    /** A handle for [streamNext] and [streamClose]; the core forgets it on [streamClose]. */
    private external fun streamOpen(path: String, lastEventId: String?): Long

    /** A [NativeEvent], honk's refusal as a [NativeResponse], or null at the end. */
    private external fun streamNext(handle: Long): NativeStreamItem?

    private external fun streamClose(handle: Long)
}

/**
 * Gets the core from [load] on its first call instead of where it is built. Built with `{ NativeCore }`, that first call
 * is the opener's `open` on IO, where a missing or broken library becomes a failed open instead of a crash.
 */
internal class DeferredCore(load: () -> HonkCore) : HonkCore {
    private val core by lazy(load)

    override fun open(dataDir: String, crashDir: String, configPath: String, workerThreads: Int, resolver: HostResolver?) =
        core.open(dataDir, crashDir, configPath, workerThreads, resolver)

    override fun state() = core.state()

    override fun startTunnel(
        tunFd: Int,
        mtu: Int,
        dns: String,
        ipv6Off: Boolean,
        protector: SocketProtector,
        owners: ConnectionOwners,
        resolver: HostResolver?,
        virtualDnsIps: String,
    ) = core.startTunnel(tunFd, mtu, dns, ipv6Off, protector, owners, resolver, virtualDnsIps)

    override fun replaceAppRoutingPolicy(mode: Int, uids: IntArray, unknownDirect: Boolean) = core.replaceAppRoutingPolicy(mode, uids, unknownDirect)

    override fun stopTunnel() = core.stopTunnel()

    override fun tunnelExit() = core.tunnelExit()

    override fun sampleTraffic(includeUsage: Boolean) = core.sampleTraffic(includeUsage)

    override suspend fun awaitFailure(lastEpoch: Long) = core.awaitFailure(lastEpoch)

    override fun networkChanged(dns: String) = core.networkChanged(dns)
}
