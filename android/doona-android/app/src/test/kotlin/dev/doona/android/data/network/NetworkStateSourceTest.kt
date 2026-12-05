package dev.doona.android.data.network

import android.app.Application
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.app.FakeEngineApplication
import dev.doona.android.engine.NetworkState
import dev.doona.android.engine.NetworkTransport
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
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
        val seen = mutableListOf<UnderlyingNetwork>()
        val follow = launch { connectivity.followUnderlyingNetwork { seen += it } }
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
        assertEquals(UnderlyingNetwork(wifi.networkHandle, listOf("192.0.2.53:53")), seen.last())
        follow.cancelAndJoin()
    }

    @Implements(ConnectivityManager::class)
    class BestMatchingConnectivity : ShadowConnectivityManager() {
        lateinit var request: NetworkRequest
            private set

        @Implementation
        override fun registerBestMatchingNetworkCallback(request: NetworkRequest, callback: ConnectivityManager.NetworkCallback, handler: Handler) {
            this.request = request
            super.registerBestMatchingNetworkCallback(request, callback, handler)
        }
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
    fun sameDnsOnNewNetworkStillEmitsAndLateLossCannotClearIt() = runTest {
        val seen = mutableListOf<UnderlyingNetwork>()
        val follow = launch { connectivity.followUnderlyingNetwork { seen += it } }
        testScheduler.runCurrent()
        val callback = (manager.networkCallbacks - existing).single()
        val cell = ShadowNetwork.newInstance(101)
        val props = LinkProperties().apply {
            interfaceName = "wlan0"
            setDnsServers(listOf(InetAddress.getByName("fe80::1"), InetAddress.getByName("192.0.2.53")))
        }
        for (network in listOf(wifi, cell)) {
            manager.setLinkProperties(network, props)
            callback.onAvailable(network)
            callback.onLinkPropertiesChanged(network, props)
        }
        callback.onLost(wifi)
        val dns = listOf("[${InetAddress.getByName("fe80::1").hostAddress}%wlan0]:53", "192.0.2.53:53")
        assertEquals(listOf(UnderlyingNetwork(wifi.networkHandle, dns), UnderlyingNetwork(cell.networkHandle, dns)), seen)
        callback.onLost(cell)
        assertEquals(UnderlyingNetwork(null, emptyList()), seen.last())
        follow.cancelAndJoin()
    }

    @Test
    fun stateKeepsOneCallbackForTheOwnersLifetime() = runTest {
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
        (manager.networkCallbacks - existing).single()
        assertEquals(NetworkState(), state.value)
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
}
