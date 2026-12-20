package dev.doona.android.data.network

import android.app.Application
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.RouteInfo
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.app.FakeEngineApplication
import dev.doona.android.engine.NetworkState
import dev.doona.android.engine.NetworkTransport
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowConnectivityManager
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.net.Inet6Address
import java.net.InetAddress

@OptIn(ExperimentalCoroutinesApi::class)
// The real application would start an engine whose own default-network callback shows up in these assertions.
@Config(application = FakeEngineApplication::class)
@RunWith(AndroidJUnit4::class)
class NetworkStateSourceTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private val manager = shadowOf(connectivity)
    private val existing = manager.networkCallbacks.toSet()
    private val wifi = ShadowNetwork.newInstance(100)

    @Test
    @Config(shadows = [BestMatchingConnectivity::class])
    fun bootstrapDnsRequestOnlyMatchesNonVpnInternetNetworks() = runTest {
        val seen = mutableListOf<Pair<List<String>, Boolean>>()
        val follow = launch { connectivity.followBootstrapDns(MutableStateFlow(0L)) { _, _, servers, _, validated, _ -> seen += servers to validated } }
        testScheduler.runCurrent()

        val request = Shadow.extract<BestMatchingConnectivity>(connectivity).request
        val defaults = NetworkRequest.Builder().build().capabilities
        val wifiInternet = capabilities(NetworkCapabilities.TRANSPORT_WIFI, *defaults)
        val wifiLan = capabilities(NetworkCapabilities.TRANSPORT_WIFI, *defaults).also {
            shadowOf(it).removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
        val vpnInternet = capabilities(NetworkCapabilities.TRANSPORT_VPN, *defaults).also {
            shadowOf(it).removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        }
        assertTrue(request.canBeSatisfiedBy(wifiInternet))
        assertFalse(request.canBeSatisfiedBy(wifiLan))
        assertFalse(request.canBeSatisfiedBy(vpnInternet))

        val callback = (manager.networkCallbacks - existing).single()
        callback.onAvailable(wifi)
        callback.onCapabilitiesChanged(wifi, wifiInternet)
        callback.onLinkPropertiesChanged(wifi, LinkProperties().apply { setDnsServers(listOf(InetAddress.getByName("192.0.2.53"))) })
        val servers = listOf("192.0.2.53:53")
        assertEquals(listOf(servers to false), seen)
        shadowOf(wifiInternet).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        callback.onCapabilitiesChanged(wifi, wifiInternet)
        assertEquals(listOf(servers to false, servers to true), seen)
        val next = ShadowNetwork.newInstance(101)
        callback.onAvailable(next)
        callback.onLost(wifi)
        callback.onLinkPropertiesChanged(wifi, LinkProperties())
        assertEquals(2, seen.size)
        callback.onLost(next)
        assertEquals(listOf(servers to false, servers to true, emptyList<String>() to false), seen)
        follow.cancelAndJoin()
    }

    @Test
    @Config(shadows = [BestMatchingConnectivity::class])
    fun aVpnWithNoNetworkUnderItReadsOffline() = runTest {
        val vpn = capabilities(NetworkCapabilities.TRANSPORT_VPN)
        manager.setNetworkCapabilities(checkNotNull(connectivity.activeNetwork), vpn)
        val state = networkState(app, backgroundScope).state
        testScheduler.runCurrent()
        // Airplane mode with doona connected: the VPN is the default network and nothing is under it.
        assertEquals(NetworkState(), state.value)

        val request = Shadow.extract<BestMatchingConnectivity>(connectivity).request
        val defaults = NetworkRequest.Builder().build().capabilities
        assertFalse(
            request.canBeSatisfiedBy(
                capabilities(NetworkCapabilities.TRANSPORT_VPN, *defaults).also {
                    shadowOf(it).removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                },
            ),
        )
        assertTrue(request.canBeSatisfiedBy(capabilities(NetworkCapabilities.TRANSPORT_WIFI, *defaults)))
    }

    @Test
    fun resolversReachHonkAsSocketAddressesOnPort53() {
        val linkLocal = InetAddress.getByName("fe80::1")
        val servers = listOf(
            InetAddress.getByName("192.0.2.53"),
            InetAddress.getByName("2001:db8::53"),
            Inet6Address.getByAddress(null, linkLocal.address, 17),
            linkLocal,
        )
        // Written as the platform writes them: the JVM does not shorten zeros as Android does, and honk reads both.
        val global = servers[1].hostAddress
        val local = linkLocal.hostAddress
        assertEquals(listOf("192.0.2.53:53", "[$global]:53", "[$local%17]:53", "[$local%3]:53"), honkDnsServers(servers) { 3 })
        // A link-local resolver with no interface to name cannot be reached, so it is left out.
        assertEquals(listOf("192.0.2.53:53"), honkDnsServers(listOf(servers[0], linkLocal)) { null })
    }

    @Implements(ConnectivityManager::class)
    class BestMatchingConnectivity : ShadowConnectivityManager() {
        lateinit var request: NetworkRequest
            private set
        var failRemaining = 0

        @Implementation
        override fun registerBestMatchingNetworkCallback(request: NetworkRequest, callback: ConnectivityManager.NetworkCallback, handler: Handler) {
            if (failRemaining > 0) {
                failRemaining--
                throw SecurityException("transient callback limit")
            }
            this.request = request
            super.registerBestMatchingNetworkCallback(request, callback, handler)
        }
    }

    @Test
    @Config(shadows = [BestMatchingConnectivity::class])
    fun followBootstrapDnsRetriesAfterTransientRuntimeException() = runTest {
        Shadow.extract<BestMatchingConnectivity>(connectivity).failRemaining = 2
        val seen = mutableListOf<List<String>>()
        val follow = launch { connectivity.followBootstrapDns(MutableStateFlow(0L)) { _, _, servers, _, _, _ -> seen += servers } }
        testScheduler.runCurrent()
        assertTrue((manager.networkCallbacks - existing).isEmpty())
        testScheduler.advanceTimeBy(1_000L)
        testScheduler.runCurrent()
        assertTrue((manager.networkCallbacks - existing).isEmpty())
        testScheduler.advanceTimeBy(2_000L)
        testScheduler.runCurrent()
        val callback = (manager.networkCallbacks - existing).single()
        callback.onAvailable(wifi)
        callback.onLinkPropertiesChanged(wifi, LinkProperties().apply { setDnsServers(listOf(InetAddress.getByName("192.0.2.53"))) })
        assertEquals(listOf(listOf("192.0.2.53:53")), seen)
        follow.cancelAndJoin()
    }

    @Test
    fun losingWifiGoesOfflineUntilCellularTakesOver() = runTest {
        val state = observeNetwork()
        val callback = (manager.networkCallbacks - existing).single()
        val wifiCaps = capabilities(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.NET_CAPABILITY_NOT_METERED, NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        callback.onCapabilitiesChanged(wifi, wifiCaps)
        testScheduler.runCurrent()
        assertEquals(NetworkState(NetworkTransport.WiFi, metered = false, validated = true), state.value)
        callback.onLost(wifi)
        testScheduler.runCurrent()
        assertEquals(NetworkState(), state.value)
        callback.onCapabilitiesChanged(ShadowNetwork.newInstance(101), capabilities(NetworkCapabilities.TRANSPORT_CELLULAR))
        testScheduler.runCurrent()
        assertEquals(NetworkState(NetworkTransport.Cellular, metered = true, validated = false), state.value)
    }

    @Test
    fun theLossOfAnOlderDefaultNetworkDoesNotTakeTheNewOneOffline() = runTest {
        val state = observeNetwork()
        val callback = (manager.networkCallbacks - existing).single()
        val cellular = ShadowNetwork.newInstance(101)
        val other = ShadowNetwork.newInstance(102)
        callback.onCapabilitiesChanged(wifi, capabilities(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
        callback.onCapabilitiesChanged(cellular, capabilities(NetworkCapabilities.TRANSPORT_CELLULAR))
        callback.onLost(wifi)
        testScheduler.runCurrent()
        assertEquals(NetworkState(NetworkTransport.Cellular, metered = true, validated = false), state.value)

        // A network announced as available is the default before its capabilities arrive.
        callback.onAvailable(other)
        callback.onLost(cellular)
        testScheduler.runCurrent()
        assertEquals(NetworkState(NetworkTransport.Cellular, metered = true, validated = false), state.value)

        callback.onLost(other)
        testScheduler.runCurrent()
        assertEquals(NetworkState(), state.value)
    }

    @Test
    fun wifiWorksInAirplaneMode() = runTest {
        Settings.Global.putInt(app.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 1)
        val state = observeNetwork()
        val wifiCaps = capabilities(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        (manager.networkCallbacks - existing).single().onCapabilitiesChanged(wifi, wifiCaps)
        testScheduler.runCurrent()
        assertTrue(state.value.online)
        assertEquals(NetworkTransport.WiFi, state.value.transport)
    }

    @Test
    fun nonDefaultNetworksCanNeedSignInWhileCellularIsValidated() = runTest {
        val source = networkState(app, backgroundScope)
        backgroundScope.launch { source.state.collect {} }
        testScheduler.runCurrent()
        val defaultCallback = (manager.networkCallbacks - existing).single()
        defaultCallback.onCapabilitiesChanged(
            checkNotNull(connectivity.activeNetwork),
            capabilities(NetworkCapabilities.TRANSPORT_CELLULAR, NetworkCapabilities.NET_CAPABILITY_VALIDATED),
        )
        backgroundScope.launch { source.captivePortal.collect {} }
        testScheduler.runCurrent()

        val portal = capabilities(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
        val unvalidated = capabilities(NetworkCapabilities.TRANSPORT_WIFI)
        val anotherWifi = ShadowNetwork.newInstance(102)
        publishCapabilities(wifi, unvalidated)
        assertFalse(source.captivePortal.value)
        publishCapabilities(wifi, portal)
        assertEquals(NetworkState(NetworkTransport.Cellular, metered = true, validated = true), source.state.value)
        assertTrue(source.captivePortal.value)

        publishCapabilities(anotherWifi, portal)
        publishCapabilities(wifi, unvalidated)
        assertTrue(source.captivePortal.value)
        publishCapabilities(anotherWifi, unvalidated)
        assertFalse(source.captivePortal.value)
    }

    private fun TestScope.publishCapabilities(network: Network, capabilities: NetworkCapabilities) {
        manager.setNetworkCapabilities(network, capabilities)
        shadowOf(Looper.getMainLooper()).idle()
        testScheduler.runCurrent()
    }

    @Test
    fun stateKeepsOneCallbackForTheOwnersLifetimeAndPortalsOnlyWhileObserved() = runTest {
        val state = networkState(app, backgroundScope)
        testScheduler.runCurrent()
        val callback = (manager.networkCallbacks - existing).single()
        val first = backgroundScope.launch { state.state.collect {} }
        val second = backgroundScope.launch { state.state.collect {} }
        testScheduler.runCurrent()
        assertEquals(setOf(callback), manager.networkCallbacks - existing)
        first.cancel()
        second.cancel()
        testScheduler.advanceTimeBy(10_000)
        assertEquals(setOf(callback), manager.networkCallbacks - existing)

        val portal = backgroundScope.launch { state.captivePortal.collect {} }
        testScheduler.runCurrent()
        assertEquals(2, (manager.networkCallbacks - existing).size)
        portal.cancel()
        testScheduler.advanceTimeBy(5_001)
        assertEquals(setOf(callback), manager.networkCallbacks - existing)
        backgroundScope.cancel()
        testScheduler.runCurrent()
        assertEquals(existing, manager.networkCallbacks)
    }

    @Test
    fun valueIsCurrentWithoutACollector() = runTest {
        manager.setNetworkCapabilities(
            checkNotNull(connectivity.activeNetwork),
            capabilities(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.NET_CAPABILITY_NOT_METERED, NetworkCapabilities.NET_CAPABILITY_VALIDATED),
        )
        val state = networkState(app, backgroundScope).state
        // Seeded from the current default network before anything is delivered.
        assertEquals(NetworkState(NetworkTransport.WiFi, metered = false, validated = true), state.value)

        testScheduler.runCurrent()
        val callback = (manager.networkCallbacks - existing).single()
        callback.onCapabilitiesChanged(ShadowNetwork.newInstance(101), capabilities(NetworkCapabilities.TRANSPORT_CELLULAR))
        testScheduler.runCurrent()
        assertEquals(NetworkState(NetworkTransport.Cellular, metered = true, validated = false), state.value)
        callback.onLost(ShadowNetwork.newInstance(101))
        testScheduler.runCurrent()
        assertEquals(NetworkState(), state.value)
    }

    @Test
    fun theSeededNetworkLostBeforeAnyOtherCallbackGoesOffline() = runTest {
        val seeded = checkNotNull(connectivity.activeNetwork)
        manager.setNetworkCapabilities(seeded, capabilities(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.NET_CAPABILITY_VALIDATED))
        val state = networkState(app, backgroundScope).state
        testScheduler.runCurrent()
        assertTrue(state.value.online)

        (manager.networkCallbacks - existing).single().onLost(seeded)
        testScheduler.runCurrent()
        assertEquals(NetworkState(), state.value)
    }

    @Test
    fun aDefaultNetworkGoneBeforeRegistrationReadsOffline() = runTest {
        manager.setNetworkCapabilities(checkNotNull(connectivity.activeNetwork), capabilities(NetworkCapabilities.TRANSPORT_WIFI))
        val state = networkState(app, backgroundScope).state
        assertTrue(state.value.online)

        // Gone after the seed was read and before the callback was registered: Android reports nothing for it.
        manager.setDefaultNetworkActive(false)
        testScheduler.runCurrent()
        assertEquals("one callback registered", 1, (manager.networkCallbacks - existing).size)
        assertEquals(NetworkState(), state.value)
    }

    @Test
    @Config(shadows = [BestMatchingConnectivity::class])
    fun anIpv6DefaultRouteIsOnlyAnIpv6RouteToEverywhere() = runTest {
        val seen = mutableListOf<Pair<Boolean, Boolean>>() // Whether it has a NAT64 prefix, whether it has the route.
        val follow = launch { connectivity.followBootstrapDns(MutableStateFlow(0L)) { _, _, _, nat64, _, route -> seen += (nat64 != null) to route } }
        testScheduler.runCurrent()
        val callback = (manager.networkCallbacks - existing).single()
        callback.onAvailable(wifi)
        callback.onLinkPropertiesChanged(wifi, link())
        callback.onLinkPropertiesChanged(wifi, link(route("2001:db8::", 64, null)))
        callback.onLinkPropertiesChanged(wifi, link(route("0.0.0.0", 0, "192.0.2.1")))
        callback.onLinkPropertiesChanged(wifi, link(DEFAULT6))
        callback.onLinkPropertiesChanged(wifi, link().apply { nat64Prefix = IpPrefix(InetAddress.getByName("fd00:64::"), 96) })
        callback.onLost(wifi)
        // No route, an on-link IPv6 prefix, an IPv4 default route, the IPv6 default route, a NAT64 prefix alone, and none at all.
        assertEquals(listOf(false to false, false to false, false to false, false to true, true to false, false to true), seen)
        follow.cancelAndJoin()
    }

    @Test
    fun theLiveReadHasTheSameIpv6RouteFlag() {
        val network = checkNotNull(connectivity.activeNetwork)
        manager.setNetworkCapabilities(network, capabilities(NetworkCapabilities.TRANSPORT_WIFI))
        manager.setLinkProperties(network, link())
        assertFalse(connectivity.activeBootstrapDns().ipv6Route)
        manager.setLinkProperties(network, link(DEFAULT6))
        assertTrue(connectivity.activeBootstrapDns().ipv6Route)
        manager.setLinkProperties(network, link().apply { nat64Prefix = IpPrefix(InetAddress.getByName("fd00:64::"), 96) })
        assertFalse(connectivity.activeBootstrapDns().ipv6Route)
        assertFalse(connectivity.activeBootstrapDns().lacksIpv6())
    }

    private fun link(vararg routes: RouteInfo) = LinkProperties().apply {
        setDnsServers(listOf(InetAddress.getByName("192.0.2.53")))
        routes.forEach { addRoute(it) }
    }

    private fun TestScope.observeNetwork(): StateFlow<NetworkState> {
        val state = networkState(app, backgroundScope).state
        backgroundScope.launch { state.collect {} }
        testScheduler.runCurrent()
        return state
    }

    private fun capabilities(transport: Int, vararg extra: Int): NetworkCapabilities {
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addTransportType(transport)
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        extra.forEach { shadowOf(caps).addCapability(it) }
        return caps
    }

    private companion object {
        val DEFAULT6 = route("::", 0, "fe80::1")
    }
}

/** A route as Android reports one: to [prefix]/[length] through [gateway] (null on-link); its constructor is hidden from the SDK. */
internal fun route(prefix: String, length: Int, gateway: String?): RouteInfo = ReflectionHelpers.callConstructor(
    RouteInfo::class.java,
    ClassParameter.from(IpPrefix::class.java, IpPrefix(InetAddress.getByName(prefix), length)),
    ClassParameter.from(InetAddress::class.java, gateway?.let(InetAddress::getByName)),
    ClassParameter.from(String::class.java, null),
)
