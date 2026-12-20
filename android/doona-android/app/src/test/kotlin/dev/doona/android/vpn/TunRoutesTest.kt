package dev.doona.android.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TunRoutesTest {
    private fun routed(address: String): Boolean = TunRoutes.IPV4.any { Ipv4Prefix.parseAddress(address) in it }

    @Test
    fun tunMtuStaysAt65535() {
        assertEquals(65535, TunRoutes.MTU)
    }

    @Test
    fun publicAddressesAreRouted() {
        listOf("1.1.1.1", "8.8.8.8", "100.64.0.1", "223.255.255.255", "172.32.0.1", "192.169.0.1").forEach {
            assertTrue("$it routed", routed(it))
        }
    }

    @Test
    fun lanLinkLocalLoopbackAndMulticastAreNot() {
        listOf(
            "10.0.0.1",
            "172.20.0.1",
            "192.168.8.161",
            "169.254.1.1",
            "224.0.0.251",
            "255.255.255.255",
            "127.0.0.1",
            "0.0.0.0",
        ).forEach { assertFalse("$it not routed", routed(it)) }
    }

    @Test
    fun theTunsOwnSubnetAndDnsAreRouted() {
        assertTrue(routed(TunRoutes.ADDRESS))
        assertTrue(routed(TunRoutes.DNS))
        assertTrue(Ipv4Prefix.parse("172.19.0.0/30") in TunRoutes.IPV4)
        assertFalse(routed("172.19.0.4"))
    }

    @Test
    fun routesCoverExactlyTheComplementAndTheTun() {
        val routes = TunRoutes.IPV4
        // Prefixes are disjoint or nested, so disjoint routes overlapping no excluded prefix, with the right total,
        // cover exactly the complement.
        val outsideTun = routes - TunRoutes.TUN
        outsideTun.forEach { route -> TunRoutes.EXCLUDED.forEach { assertFalse("$route vs $it", route in it || it in route) } }
        val excluded = TunRoutes.EXCLUDED.sumOf { 1L shl (32 - it.length) }
        assertEquals((1L shl 32) - excluded, outsideTun.sumOf { 1L shl (32 - it.length) })
    }

    @Test
    fun routesAreMinimal() {
        val routes = TunRoutes.IPV4
        assertEquals(routes.size, routes.toSet().size)
        for (a in routes) {
            for (b in routes) {
                if (a == b) continue
                assertFalse("$b inside $a", b in a)
                if (a.length == b.length && a.length > 0) {
                    assertFalse("$a and $b merge", b in Ipv4Prefix.of(a.address, a.length - 1))
                }
            }
        }
    }

    private fun routed6(address: String): Boolean = TunRoutes.IPV6.any { checkNotNull(Ipv6Prefix.parseAddress(address)) in it }

    @Test
    fun globalIpv6AndNat64AreRouted() {
        listOf("2001:4860:4860::8888", "2606:4700:4700::1111", "3fff:ffff::1", "64:ff9b::808:808", "64:ff9b:1::808:808", TunRoutes.ADDRESS6).forEach {
            assertTrue("$it routed", routed6(it))
        }
    }

    @Test
    fun aNetworksOwnNat64PrefixIsRoutedWhenNoRouteCoversIt() {
        assertEquals(null, TunRoutes.nat64Route(null))
        assertEquals(null, TunRoutes.nat64Route("2001:db8:64:0:0:0:0:0/96"))
        assertEquals(Ipv6Prefix.parse("fd00:64::/96"), TunRoutes.nat64Route("fd00:64:0:0:0:0:0:0/96"))
    }

    @Test
    fun localIpv6StaysOutside() {
        listOf("::1", "::", "fe80::1", "fd00::1", "fc00::1", "ff02::fb", "::ffff:c0a8:101", "4000::1", "fdfe:dcba:9876::4").forEach {
            assertFalse("$it not routed", routed6(it))
        }
    }

    @Test
    fun ipv6AddressesParseInEveryCompressedForm() {
        val full = checkNotNull(Ipv6Prefix.parseAddress("2001:db8:0:0:0:0:0:1"))
        listOf("2001:db8::1", "2001:DB8::0:1", "2001:db8:0::0:1").forEach { assertTrue(it, full.contentEquals(Ipv6Prefix.parseAddress(it))) }
        assertTrue(ByteArray(16).contentEquals(Ipv6Prefix.parseAddress("::")))
        listOf("1::2::3", "2001:db8::1:2:3:4:5:6", "1:2:3:4:5:6:7", "12345::", "g::", ":1::", "::ffff:1.2.3.4", "fe80::1%wlan0", "-1::").forEach {
            assertEquals(it, null, Ipv6Prefix.parseAddress(it))
        }
        assertEquals("2000:0:0:0:0:0:0:0/3", Ipv6Prefix.parse("2fff::1/3").toString())
    }

    @Test
    fun tunCarriesAnswersForBothFamilies() {
        assertEquals(true, tunCarries("1.1.1.1"))
        assertEquals(false, tunCarries("192.168.1.1"))
        assertEquals(true, tunCarries("2001:db8::1"))
        assertEquals(false, tunCarries("fe80::1"))
        assertEquals(false, tunCarries("fe80::1%wlan0"))
        assertEquals(null, tunCarries("example.com"))
    }
}
