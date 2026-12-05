package dev.doona.android.vpn

import dev.doona.android.data.network.BootstrapDns
import java.io.Closeable

/** A tun descriptor the controller lends to honk and closes once `startTunnel` returns. */
internal interface Tun : Closeable {
    val fd: Int
}

/** What [TunnelController] needs from Android to build a tunnel; [DoonaVpnService] implements it. */
internal interface TunHost {
    val selfPackage: String

    /** The tun's MTU, which honk's start repeats; only a debug build may set another than the default. */
    val mtu: Int get() = TunRoutes.MTU

    /** Whether Android blocks connections outside the VPN; non-Android test hosts have no such policy. */
    val lockdownEnabled: Boolean get() = false

    /** The subset of [packages] installed for this user and visible to doona. */
    fun installed(packages: Set<String>): Set<String>

    /** The default network and its resolvers as honk reads them, read before [establish]. */
    fun bootstrapDns(): BootstrapDns

    /** Keeps honk's own sockets off the tun; the controller hands it to honk with the tun. */
    val protector: SocketProtector

    /** Null when the service is not in the foreground or VPN consent is missing. */
    fun establish(routing: AppRouting, mtu: Int): Tun?
}
