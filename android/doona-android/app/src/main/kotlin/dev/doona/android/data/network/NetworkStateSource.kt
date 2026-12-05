package dev.doona.android.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import dev.doona.android.engine.NetworkState
import dev.doona.android.engine.NetworkTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.Json
import java.net.Inet6Address
import java.net.InetAddress

internal data class UnderlyingNetwork(val handle: Long?, val dnsServers: List<String>) {
    val dnsJson: String get() = Json.encodeToString(dnsServers)
}

internal class NetworkStateSource(val state: StateFlow<NetworkState>)

private val offline = NetworkState()

internal fun ownAddresses(context: Context): List<InetAddress> {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    val active = connectivity.activeNetwork ?: return emptyList()
    return connectivity.getLinkProperties(active)?.linkAddresses.orEmpty().map { it.address }
}

internal fun ConnectivityManager.activeUnderlyingNetwork(): UnderlyingNetwork {
    val active = activeNetwork?.takeIf { getNetworkCapabilities(it)?.isBootstrapNetwork() == true }
    return UnderlyingNetwork(active?.networkHandle, active?.let(::getLinkProperties)?.bootstrapServers().orEmpty())
}

internal suspend fun ConnectivityManager.followUnderlyingNetwork(onChange: (UnderlyingNetwork) -> Unit) {
    val callback = object : ConnectivityManager.NetworkCallback() {
        private var current: Network? = null
        private var previous: UnderlyingNetwork? = null

        private fun emit(value: UnderlyingNetwork) {
            if (value == previous) return
            previous = value
            onChange(value)
        }

        override fun onAvailable(network: Network) {
            current = network
            emit(UnderlyingNetwork(network.networkHandle, getLinkProperties(network)?.bootstrapServers().orEmpty()))
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            if (current == network) emit(UnderlyingNetwork(network.networkHandle, linkProperties.bootstrapServers()))
        }

        override fun onLost(network: Network) {
            if (current != network) return
            current = null
            emit(UnderlyingNetwork(null, emptyList()))
        }
    }
    // Use Android's network ranking without asking it to bring up a different connection. NOT_VPN
    // comes from the Builder's defaults, which is why it is not added here.
    val request = NetworkRequest.Builder()
        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        .build()
    registerBestMatchingNetworkCallback(request, callback, Handler(Looper.getMainLooper()))
    try {
        awaitCancellation()
    } finally {
        unregisterNetworkCallback(callback)
    }
}

private fun NetworkCapabilities.isBootstrapNetwork() =
    hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && !hasTransport(NetworkCapabilities.TRANSPORT_VPN)

/** Keeps link-local interface names for the core to resolve when it consumes the snapshot. */
private fun LinkProperties.bootstrapServers(): List<String> {
    val iface = interfaceName
    return dnsServers.mapNotNull { server ->
        val address = server.hostAddress ?: return@mapNotNull null
        if (server !is Inet6Address) return@mapNotNull "$address:53"
        val zone = if (server.isLinkLocalAddress) address.substringAfter('%', "").ifEmpty { iface.orEmpty() } else ""
        val host = address.substringBefore('%') + if (zone.isEmpty()) "" else "%$zone"
        "[$host]:53"
    }
}

/** Seed the UI state synchronously, then follow the default network for the scope's lifetime. */
internal fun networkState(context: Context, scope: CoroutineScope): NetworkStateSource {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    return NetworkStateSource(
        defaultNetwork(connectivity).stateIn(scope, SharingStarted.Eagerly, connectivity.defaultState()),
    )
}

private fun ConnectivityManager.defaultState(): NetworkState =
    activeNetwork?.let(::getNetworkCapabilities)?.toState() ?: offline

private fun defaultNetwork(connectivity: ConnectivityManager) = callbackFlow {
    // The default network can change between the seed in [networkState] and this registration. Read it again here and
    // start from it, so a loss reported before any other callback still matches, and a network already gone reads offline.
    val seed = connectivity.activeNetwork
    trySend(seed?.let(connectivity::getNetworkCapabilities)?.toState() ?: offline)
    val callback = object : ConnectivityManager.NetworkCallback() {
        // Callbacks arrive on one handler thread. Android can report the loss of the old default network after the new
        // one is up, so only the loss of the current default network means offline.
        private var current: Network? = seed

        override fun onAvailable(network: Network) {
            current = network
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            current = network
            trySend(networkCapabilities.toState())
        }

        override fun onLost(network: Network) {
            if (network != current) return
            current = null
            trySend(offline)
        }
    }
    connectivity.registerDefaultNetworkCallback(callback)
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
