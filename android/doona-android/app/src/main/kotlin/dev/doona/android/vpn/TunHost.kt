package dev.doona.android.vpn

import dev.doona.android.data.network.BootstrapDns
import java.io.Closeable

/** A descriptor owned by the command lane and only borrowed by honk. */
internal interface Tun : Closeable {
    val fd: Int
}

/** What a tun is built from; [reinstalls] counts the listed apps installed again by then. */
internal data class TunSetup(val routing: AppRouting, val ipv6Off: Boolean, val mtu: Int, val nat64: Ipv6Prefix?, val reinstalls: Int)

/** Whether [next] and the user's [userOff] ask for another IPv6 choice than this tun was built with; a lost network asks for none. */
internal fun TunSetup.ipv6Differs(userOff: Boolean, next: BootstrapDns) = next.network != null && ipv6Off != (userOff || next.lacksIpv6())

/** What [TunnelController] needs from Android to build a tunnel; [DoonaVpnService] implements it. */
internal interface TunHost {
    val selfPackage: String

    /** Cancels Android's restart of this service before a user-requested native stop can block. */
    fun cancelRestart()

    /** The tun's MTU, which honk's start repeats; only a debug build may set another than the default. */
    val mtu: Int get() = TunRoutes.MTU

    /** The subset of [packages] installed for this user and visible to doona. */
    fun installed(packages: Set<String>): Set<String>

    /** The default network and its resolvers as honk reads them, read before [establish]. */
    fun bootstrapDns(): BootstrapDns

    /**
     * Keeps honk's own sockets off the tun; the controller hands it to honk with the tun. doona also leaves itself out of
     * the tun ([AppRouting]), and Android exempts the VPN's own app from lockdown, so honk's sockets and the app's own
     * downloads reach the network under "Block connections without VPN", in a tunnel or not.
     */
    val protector: SocketProtector

    /** The app behind each of the tunnel's connections; the controller hands it to honk with the tun. */
    val owners: ConnectionOwners

    /**
     * Hands the command lane the new tun after Android switches to it. Null if not established, such as when the service
     * is not in the foreground or lacks VPN consent. [nat64] is the route the network's own NAT64 prefix needs.
     */
    fun establish(routing: AppRouting, ipv6Off: Boolean, mtu: Int, nat64: Ipv6Prefix?): Tun?
}
