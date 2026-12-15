package dev.doona.android.vpn

/**
 * honk's embedded engine in `libdoonacore.so`, one per process; its HTTP API is [dev.doona.android.honk.NativeApi]. An
 * interface so JVM tests can fake it. Every call blocks: call it on `Dispatchers.IO`. A failure comes back as the JSON
 * of honk's `EmbedStartError`, whose `kind` [dev.doona.android.honk.startFailureText] reads.
 */
internal interface HonkCore {
    /**
     * Opens the engine on [dataDir], importing [configPath] only into an empty store, with [workerThreads] runtime
     * threads; the core writes its crash files to [crashDir]. Null when open, also when honk opened in recovery; a call
     * after a successful one returns null and changes nothing.
     */
    fun open(dataDir: String, crashDir: String, configPath: String, workerThreads: Int): String?

    /** `standby`, `running`, `failed`, `recovery`, `closed`, or `unopened` before [open] succeeded. */
    fun state(): String

    /**
     * Starts the data path on the tun. [tunFd] is borrowed: the caller owns it and honk duplicates it for its own use.
     * [dns] is the default network's resolvers, comma-separated, as [dev.doona.android.data.network.honkDnsServers]
     * formats them. Every socket honk opens to the outside goes through [protector] first, and honk asks [owners]
     * for the app behind each new connection while the tunnel runs. With [ipv6Off] doona puts no IPv6 on the tun and
     * honk answers the tunnel's AAAA questions with no address. doona sets it when the user turned IPv6 off, and when
     * the network under the tunnel has no IPv6 default route and no NAT64 prefix. Null once running.
     */
    fun startTunnel(tunFd: Int, mtu: Int, dns: String, ipv6Off: Boolean, protector: SocketProtector, owners: ConnectionOwners): String?

    /** Stops the data path; returns the state after the stop, `standby` when it stopped cleanly. */
    fun stopTunnel(): String

    /** Where and why the capture [stopTunnel] ended had failed, in fixed words; null when it had not. */
    fun tunnelExit(): String?

    fun sampleTraffic(includeUsage: Boolean)

    /** The next failed epoch, or an empty string when the capture stopped normally. */
    suspend fun awaitFailure(lastEpoch: Long): String

    /** Android's default network or its resolvers changed; [dns] as in [startTunnel]. */
    fun networkChanged(dns: String)
}

/** [HonkCore.state]'s answers that the app tells apart. */
internal object HonkState {
    const val STANDBY = "standby"
    const val FAILED = "failed"
    const val RECOVERY = "recovery"
}
