package dev.doona.android.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.util.Log
import dev.doona.android.engine.NetworkState
import dev.doona.android.engine.NetworkTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.stateIn
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.atomic.AtomicReference

class NetworkStateSource internal constructor(
    val state: StateFlow<NetworkState>,
    /** Android detected a sign-in page on a network, which need not be the default. */
    val captivePortal: StateFlow<Boolean>,
    internal val underlying: UnderlyingNetworkHolder = UnderlyingNetworkHolder { null },
)

private val offline = NetworkState()
private val whileObserved = SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000, replayExpirationMillis = 0)

internal fun ownAddresses(context: Context): List<InetAddress> {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    val active = connectivity.activeNetwork ?: return emptyList()
    return connectivity.getLinkProperties(active)?.linkAddresses.orEmpty().map { it.address }
}

/**
 * A default [network]'s handle, its resolvers as honk reads them and its NAT64 prefix as `address/length`; null [network]
 * when there is none, null [nat64] when it has no such prefix. [ipv6Route] is whether the link has an IPv6 default route:
 * a network with global IPv6 addresses but none cannot carry IPv6 out, and it is true where the link is unknown.
 */
internal data class BootstrapDns(
    val network: Long?,
    val servers: List<String>,
    val nat64: String? = null,
    val validated: Boolean = false,
    val ipv6Route: Boolean = true,
) {
    /** A network that is up with no IPv6 default route and no NAT64 prefix cannot carry IPv6 out. */
    fun lacksIpv6() = network != null && !ipv6Route && nat64 == null

    /** honk's resolvers do not depend on the IPv6 route: a report that changes only that is no new network for them. */
    fun forDns() = copy(ipv6Route = true)
}

internal fun ConnectivityManager.activeBootstrapDns(): BootstrapDns {
    val active = activeNetwork ?: return BootstrapDns(null, emptyList())
    val capabilities = getNetworkCapabilities(active)?.takeIf { it.isBootstrapNetwork() } ?: return BootstrapDns(null, emptyList())
    val link = getLinkProperties(active)
    return BootstrapDns(
        active.networkHandle,
        link?.bootstrapServers().orEmpty(),
        link?.nat64(),
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
        link?.hasIpv6DefaultRoute() ?: true,
    )
}

/**
 * Calls [refresh] with the default network's handle, its resolvers, its NAT64 prefix and whether it has an IPv6 default
 * route whenever its link changes; a network lost with no other to take its place explicitly clears them.
 */
internal suspend fun ConnectivityManager.followBootstrapDns(
    epochs: StateFlow<Long>,
    refresh: (Long, Long?, List<String>, String?, Boolean, Boolean) -> Unit,
) {
    var registered: ConnectivityManager.NetworkCallback? = null
    try {
        epochs.collectLatest { epoch ->
            registered?.let { val _ = runCatching { unregisterNetworkCallback(it) } }
            registered = null
            var backoffMs = FOLLOW_RETRY_MS
            while (true) {
                val next = bootstrapCallback { network, servers, nat64, validated, ipv6Route -> refresh(epoch, network, servers, nat64, validated, ipv6Route) }
                try {
                    registerBestMatchingNetworkCallback(underlyingRequest(), next, Handler(Looper.getMainLooper()))
                    registered = next
                    return@collectLatest
                } catch (e: CancellationException) {
                    throw e
                } catch (e: RuntimeException) {
                    Log.w(NETWORK_LOG_TAG, "bootstrap dns callback failed: ${e.javaClass.simpleName}")
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(FOLLOW_RETRY_MAX_MS)
                }
            }
        }
    } finally {
        registered?.let { val _ = runCatching { unregisterNetworkCallback(it) } }
    }
}

private const val NETWORK_LOG_TAG = "doona.network"
private const val FOLLOW_RETRY_MS = 1_000L
private const val FOLLOW_RETRY_MAX_MS = 30_000L

private fun bootstrapCallback(refresh: (Long?, List<String>, String?, Boolean, Boolean) -> Unit) =
    object : ConnectivityManager.NetworkCallback() {
        private var current: Network? = null
        private var validated = false
        private var link: LinkProperties? = null

        override fun onAvailable(network: Network) {
            current = network
            validated = false
            link = null
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            if (network != current) return
            val next = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            if (next == validated) return
            validated = next
            link?.let { onLinkPropertiesChanged(network, it) }
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            if (network != current) return
            link = linkProperties
            refresh(network.networkHandle, linkProperties.bootstrapServers(), linkProperties.nat64(), validated, linkProperties.hasIpv6DefaultRoute())
        }

        override fun onLost(network: Network) {
            if (network != current) return
            current = null
            link = null
            refresh(null, emptyList(), null, false, true)
        }
    }

/**
 * The best network with internet that is not a VPN, by Android's ranking, without asking it to bring up a different
 * connection. NOT_VPN comes from the Builder's defaults, which is why it is not added here. Unlike the default network of
 * doona's uid, it never matches a VPN: in airplane mode Android keeps a VPN connected with no network under it.
 */
private fun underlyingRequest(): NetworkRequest = NetworkRequest.Builder()
    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    .build()

private fun NetworkCapabilities.isBootstrapNetwork() =
    hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && !hasTransport(NetworkCapabilities.TRANSPORT_VPN)

private fun LinkProperties.hasIpv6DefaultRoute() = routes.any { it.isDefaultRoute && it.destination.address is Inet6Address }

private fun LinkProperties.nat64(): String? = nat64Prefix?.let { "${it.address.hostAddress}/${it.prefixLength}" }

private fun LinkProperties.bootstrapServers(): List<String> =
    honkDnsServers(dnsServers) { interfaceName?.let { name -> runCatching { NetworkInterface.getByName(name)?.index }.getOrNull() } }

/**
 * [servers] as honk reads its resolvers: socket addresses on port 53, IPv6 in brackets, a link-local IPv6 address with
 * its scope as the numeric index of its interface (`[fe80::1%3]:53`), taken from the address or else from
 * [interfaceIndex]. A link-local address with no scope is left out.
 */
internal fun honkDnsServers(servers: List<InetAddress>, interfaceIndex: () -> Int?): List<String> = servers.mapNotNull { server ->
    val address = server.hostAddress?.substringBefore('%') ?: return@mapNotNull null
    when {
        server !is Inet6Address -> "$address:$DNS_PORT"
        !server.isLinkLocalAddress -> "[$address]:$DNS_PORT"
        else -> (server.scopeId.takeIf { it != 0 } ?: interfaceIndex())?.let { "[$address%$it]:$DNS_PORT" }
    }
}

/**
 * Process-lived authority for the active non-VPN physical [Network]. Backed by [networkState]'s single
 * process-lived callback so `TunnelController` epoch bumps never create a `null` window for `HostResolver` or
 * `AppDirect` socket binding.
 */
internal class UnderlyingNetworkHolder(private val currentNetwork: () -> Network?) {
    fun current(): Network? = currentNetwork()

    fun resolveHost(host: String): Array<ByteArray>? {
        val net = currentNetwork() ?: return null
        return try {
            net.getAllByName(host).map { it.address }.toTypedArray().takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }
}

private const val DNS_PORT = 53

/**
 * [NetworkStateSource.state] and [NetworkStateSource.underlying] follow the network [underlyingRequest] matches, so a
 * VPN, doona's own included, never counts as online. It runs for the life of [scope] and starts from the current
 * default network unless that is a VPN, so its value is right without a collector. The captive-portal flag registers
 * its callback only while observed.
 */
internal fun networkState(context: Context, scope: CoroutineScope): NetworkStateSource {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    val seed = connectivity.underlyingDefault()
    val underlyingRef = AtomicReference<Network?>(seed?.first)
    return NetworkStateSource(
        defaultNetwork(connectivity, underlyingRef).stateIn(scope, SharingStarted.Eagerly, seed?.second?.toState() ?: offline),
        captivePortals(connectivity).stateIn(scope, whileObserved, false),
        UnderlyingNetworkHolder(underlyingRef::get),
    )
}

/** The default network and its capabilities, unless it is gone or a VPN; the callback then reports the network under it. */
private fun ConnectivityManager.underlyingDefault(): Pair<Network, NetworkCapabilities>? {
    val network = activeNetwork ?: return null
    val capabilities = getNetworkCapabilities(network) ?: return null
    return (network to capabilities).takeUnless { capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }
}

private fun defaultNetwork(connectivity: ConnectivityManager, underlyingRef: AtomicReference<Network?>) = callbackFlow {
    // The default network can change between the seed in [networkState] and this registration. Read it again here and
    // start from it, so a loss reported before any other callback still matches, and a network already gone reads offline.
    val seed = connectivity.underlyingDefault()
    underlyingRef.set(seed?.first)
    trySend(seed?.second?.toState() ?: offline)
    val callback = object : ConnectivityManager.NetworkCallback() {
        // Callbacks arrive on one handler thread. Android can report the loss of the old best network after the new
        // one is up, so only the loss of the current one means offline.
        private var current: Network? = seed?.first

        override fun onAvailable(network: Network) {
            current = network
            underlyingRef.set(network)
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            current = network
            underlyingRef.set(network)
            trySend(networkCapabilities.toState())
        }

        override fun onLost(network: Network) {
            if (network != current) return
            current = null
            underlyingRef.set(null)
            trySend(offline)
        }
    }
    var registered = false
    try {
        connectivity.registerBestMatchingNetworkCallback(underlyingRequest(), callback, Handler(Looper.getMainLooper()))
        registered = true
    } catch (e: RuntimeException) {
        Log.w(NETWORK_LOG_TAG, "underlying network callback failed: ${e.javaClass.simpleName}")
    }
    awaitClose { val _ = runCatching { if (registered) connectivity.unregisterNetworkCallback(callback) } }
}.conflate()

private fun captivePortals(connectivity: ConnectivityManager) = callbackFlow {
    val networks = mutableSetOf<Network>()
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (networks.add(network) && networks.size == 1) trySend(true)
        }

        // Matching stops when the network goes away or Android clears its captive-portal capability.
        override fun onLost(network: Network) {
            if (networks.remove(network) && networks.isEmpty()) trySend(false)
        }
    }
    val request = NetworkRequest.Builder().clearCapabilities().addCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL).build()
    connectivity.registerNetworkCallback(request, callback)
    awaitClose { connectivity.unregisterNetworkCallback(callback) }
}.conflate()

private fun NetworkCapabilities.toState(): NetworkState {
    if (!hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return offline
    val transport = when {
        hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkTransport.WiFi
        hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkTransport.Cellular
        else -> NetworkTransport.Other
    }
    return NetworkState(
        transport,
        metered = !hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
        validated = hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
    )
}
