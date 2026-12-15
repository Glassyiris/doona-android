package dev.doona.android.feature.policies

import dev.doona.android.engine.ErrorCode
import dev.doona.android.honk.HonkFixtures
import dev.doona.android.honk.HonkTraceInput
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeResponse
import dev.doona.android.honk.Transport
import dev.doona.android.vpn.tunCarries
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 路由測試 on honk's contract examples: `POST /routing/trace` with the `/rules` of the same generation. */
@OptIn(ExperimentalCoroutinesApi::class)
class RouteTraceViewModelTest {
    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun honk() = HonkFixtures.running().apply {
        on("GET", "/api/v1/config", 200, HonkFixtures.body("config/editable"))
        on("POST", "/api/v1/routing/trace", 200, HonkFixtures.body("routing-trace/indeterminate"))
        on("POST", "/api/v1/dns/query?detail=full", 200, """{"results":[]}""")
    }

    @Test
    fun `an indeterminate trace reports missing inputs even when a later rule matched`() {
        val honk = honk()
        val vm = RouteTraceViewModel(honk, ::tunCarries, Dispatchers.Unconfined)
        vm.query(RvTraceQuery("198.51.100.20", "443"))
        vm.trace()
        val expected = RvTraceResult("", 0, "", null, captured = true, skipped = "routing.dae" to 12, missingInputs = listOf("pname"))
        assertEquals(expected, vm.uiState.value.result)
        val sent = honk.calls.single { it.path == "/api/v1/routing/trace" }.body
        assertEquals("""{"input":{"network":"tcp","dst_port":443,"dst_ip":"198.51.100.20"}}""", sent)
    }

    @Test
    fun `a rule on domains does not match an address typed alone`() {
        val honk = honk().apply { on("POST", "/api/v1/routing/trace", 200, HonkFixtures.body("routing-trace/indeterminate").replace("\"pname\"", "\"domain\"")) }
        val vm = RouteTraceViewModel(honk, ::tunCarries, Dispatchers.Unconfined)
        vm.query(RvTraceQuery("198.51.100.20", "443"))
        vm.trace()
        val result = checkNotNull(vm.uiState.value.result)
        assertEquals(null, result.skipped)
        assertTrue(result.text.isNotEmpty())
        assertEquals("proxy", result.target)
    }

    @Test
    fun `a domain goes with the address DNS gives it`() {
        val honk = honk().apply { on("POST", "/api/v1/dns/query?detail=full", 200, DNS_ANSWER) }
        val vm = RouteTraceViewModel(honk, ::tunCarries, Dispatchers.Unconfined)
        vm.query(RvTraceQuery("example.org", "443"))
        vm.trace()
        val sent = honk.calls.single { it.path == "/api/v1/routing/trace" }.body
        assertEquals("""{"input":{"network":"tcp","dst_port":443,"domain":"example.org","dst_ip":"198.51.100.20"}}""", sent)
    }

    @Test
    fun `two addresses are two results and each goes with its address`() {
        val answer = DNS_ANSWER.replace("""{"name":"a.example.org","type":"A","ttl":60,"data":"198.51.100.20"}""", """{"name":"a.example.org","type":"A","ttl":60,"data":"198.51.100.20"},{"name":"a.example.org","type":"AAAA","ttl":60,"data":"2001:db8::20"}""")
        val honk = honk().apply { on("POST", "/api/v1/dns/query?detail=full", 200, answer) }
        val vm = RouteTraceViewModel(honk, ::tunCarries, Dispatchers.Unconfined)
        vm.query(RvTraceQuery("example.org", "443"))
        vm.trace()
        assertEquals(listOf("198.51.100.20", "2001:db8::20"), vm.uiState.value.results.map { it.address })
        assertNull(vm.uiState.value.noAddress)
        val sent = honk.calls.filter { it.path == "/api/v1/routing/trace" }.map { it.body.orEmpty() }
        assertEquals(2, sent.size)
        assertTrue(sent[1].contains(""""dst_ip":"2001:db8::20""""))
    }

    @Test
    fun `a failed DNS query traces the domain alone and says why`() {
        val honk = honk().apply { on("POST", "/api/v1/dns/query?detail=full", 503, """{"error":{"code":"internal_error","message":"m","details":null},"request_id":"r1"}""") }
        val vm = RouteTraceViewModel(honk, ::tunCarries, Dispatchers.Unconfined)
        vm.query(RvTraceQuery("example.org", "443"))
        vm.trace()
        val ui = vm.uiState.value
        assertEquals(1, ui.results.size)
        assertNull(ui.results.single().address)
        assertTrue(ui.noAddress?.cause != null)
        assertTrue(honk.calls.single { it.path == "/api/v1/routing/trace" }.body.orEmpty().contains(""""domain":"example.org"}"""))
    }

    @Test
    fun `an address typed alone asks no DNS`() {
        val honk = honk()
        val vm = RouteTraceViewModel(honk, ::tunCarries, Dispatchers.Unconfined)
        vm.query(RvTraceQuery("198.51.100.20", "443"))
        vm.trace()
        assertTrue(honk.calls.none { it.path.startsWith("/api/v1/dns/query") })
    }

    @Test
    fun `a known outbound does not identify the matching rule`() {
        val honk = honk().apply {
            on(
                "POST",
                "/api/v1/routing/trace",
                200,
                HonkFixtures.body("routing-trace/indeterminate")
                    .replace("\"decision\": \"indeterminate\"", "\"decision\": \"determinate\"").replace("\"outbound\": null", "\"outbound\": \"direct\"")
                    .replace("\"dst_ip\": \"198.51.100.20\"", "\"dst_ip\": null").replace("dip(198.51.100.0/24)", "domain(example.org)")
                    .replace("pname(curl)", "dip(192.0.2.0/24)").replace("\"pname\"", "\"dst_ip\"").replace(" -> proxy", " -> direct"),
            )
        }
        val vm = RouteTraceViewModel(honk, ::tunCarries, Dispatchers.Unconfined)
        vm.query(RvTraceQuery("example.org", "443"))
        vm.trace()
        val result = checkNotNull(vm.uiState.value.result)
        assertEquals("direct", result.target)
        assertEquals("", result.source)
        assertEquals(listOf("dst_ip"), result.missingInputs)
    }

    @Test
    fun `a config from a later generation cannot identify the source line`() {
        val honk = honk().apply { on("GET", "/api/v1/config", 200, HonkFixtures.body("config/editable").replace("generation-42", "generation-43")) }
        honk.on("POST", "/api/v1/routing/trace", 200, HonkFixtures.body("routing-trace/lan-fallback"))
        honk.on("GET", "/api/v1/rules", 200, HonkFixtures.body("rules/running").replace("\"source\": null", "\"source\": {\"file\":\"config.dae\",\"source_id\":\"source-main\",\"line\":2,\"column\":3}"))
        val vm = RouteTraceViewModel(honk, ::tunCarries, Dispatchers.Unconfined)
        vm.query(RvTraceQuery("198.51.100.20", "443"))
        vm.trace()
        assertEquals(ErrorCode.Busy, vm.uiState.value.failure)
    }

    @Test
    fun `a reload between the trace and the rules read fails as busy, and a new destination drops the answer`() {
        val honk = honk().apply { on("GET", "/api/v1/rules", 200, HonkFixtures.body("rules/running").replace("generation-42", "generation-43")) }
        honk.on("POST", "/api/v1/routing/trace", 200, HonkFixtures.body("routing-trace/lan-fallback"))
        val vm = RouteTraceViewModel(honk, ::tunCarries, Dispatchers.Unconfined)
        vm.query(RvTraceQuery("198.51.100.20", "443"))
        vm.trace()
        assertEquals(ErrorCode.Busy, vm.uiState.value.failure)
        vm.query(RvTraceQuery("198.51.100.21", "443"))
        assertNull(vm.uiState.value.failure)
    }

    @Test
    fun `the fallback answers under 其餘流量, and LAN stays outside the tunnel`() {
        val honk = honk().apply { on("POST", "/api/v1/routing/trace", 200, HonkFixtures.body("routing-trace/lan-fallback")) }
        val vm = RouteTraceViewModel(honk, ::tunCarries, Dispatchers.Unconfined)
        vm.query(RvTraceQuery("192.168.1.20", "53", RvTraceProto.Udp))
        vm.trace()
        val result = vm.uiState.value.result
        assertEquals(RvTraceResult("", 0, "fallback: block", "block", fallback = true, captured = false), result)
    }

    @Test
    fun `a domain with no resolved address has no tunnel coverage verdict`() {
        val vm = RouteTraceViewModel(honk(), ::tunCarries, Dispatchers.Unconfined)
        vm.query(RvTraceQuery("nas.example", "443"))
        vm.trace()
        assertNull(requireNotNull(vm.uiState.value.result).captured)
    }

    @Test
    fun `a DNS failure inside HTTP 200 says why, and NODATA says there was no address`() {
        val vm = RouteTraceViewModel(honk().apply { on("POST", DNS, 200, dnsStatus("TIMEOUT")) }, ::tunCarries, Dispatchers.Unconfined)
        vm.query(RvTraceQuery("example.org", "443"))
        vm.trace()
        assertEquals(RvNoAddress(ErrorCode.DnsFailed, timedOut = true), vm.uiState.value.noAddress)
        assertNull(vm.uiState.value.results.single().address)

        val servfail = RouteTraceViewModel(honk().apply { on("POST", DNS, 200, dnsStatus("SERVFAIL")) }, ::tunCarries, Dispatchers.Unconfined)
        servfail.query(RvTraceQuery("example.org", "443"))
        servfail.trace()
        assertEquals(RvNoAddress(ErrorCode.DnsFailed), servfail.uiState.value.noAddress)

        val empty = RouteTraceViewModel(honk().apply { on("POST", DNS, 200, dnsStatus("NODATA")) }, ::tunCarries, Dispatchers.Unconfined)
        empty.query(RvTraceQuery("example.org", "443"))
        empty.trace()
        assertEquals(RvNoAddress(null), empty.uiState.value.noAddress)
    }

    @Test
    fun `an older request that ends late writes nothing and makes no trace`() {
        val honk = honk().apply { on("POST", DNS, 200, DNS_ANSWER) }
        lateinit var vm: RouteTraceViewModel
        var hooked = false
        val api = object : NativeApi by honk {
            override fun call(method: String, path: String, body: String?, headers: Map<String, String>): NativeResponse {
                if (path == DNS && !hooked) {
                    hooked = true
                    vm.query(RvTraceQuery("other.org", "443"))
                    vm.trace()
                }
                return honk.call(method, path, body, headers)
            }
        }
        vm = RouteTraceViewModel(api, ::tunCarries, Dispatchers.Unconfined)
        vm.query(RvTraceQuery("example.org", "443"))
        vm.trace()
        val ui = vm.uiState.value
        assertEquals("other.org", ui.query.host)
        assertEquals(listOf("198.51.100.20"), ui.results.map { it.address })
        assertEquals(false, ui.running)
        val sent = honk.calls.filter { it.path == TRACE }.map { it.body.orEmpty() }
        assertEquals(1, sent.size)
        assertTrue(sent.single().contains(""""domain":"other.org""""))
    }

    @Test
    fun `a 429 on a later address keeps the traced ones and counts the rest`() {
        val honk = honk().apply { on("POST", DNS, 200, dnsAnswer("198.51.100.1", "198.51.100.2", "2001:db8::1", "2001:db8::2")) }
        var traces = 0
        val api = object : NativeApi by honk {
            override fun call(method: String, path: String, body: String?, headers: Map<String, String>): NativeResponse =
                if (path == TRACE && ++traces == 3) NativeResponse(429, """{"error":{"code":"rate_limited","message":"m","details":null},"request_id":"r1"}""") else honk.call(method, path, body, headers)
        }
        val vm = RouteTraceViewModel(api, ::tunCarries, Dispatchers.Unconfined)
        vm.query(RvTraceQuery("example.org", "443"))
        vm.trace()
        val ui = vm.uiState.value
        assertEquals(listOf("198.51.100.1", "198.51.100.2"), ui.results.map { it.address })
        assertEquals(ErrorCode.RateLimited, ui.failure)
        assertEquals(2, ui.untraced)
        assertEquals(false, ui.running)
    }

    @Test
    fun `at most four addresses are traced, two of each family first, and the rest are counted`() {
        val answer = dnsAnswer("198.51.100.1", "198.51.100.1", "198.51.100.2", "198.51.100.3", "198.51.100.4", "198.51.100.5", "2001:db8::1")
        val honk = honk().apply { on("POST", DNS, 200, answer) }
        val vm = RouteTraceViewModel(honk, ::tunCarries, Dispatchers.Unconfined)
        vm.query(RvTraceQuery("example.org", "443"))
        vm.trace()
        val ui = vm.uiState.value
        assertEquals(listOf("198.51.100.1", "198.51.100.2", "198.51.100.3", "2001:db8::1"), ui.results.map { it.address })
        assertEquals(2, ui.untraced)
        assertEquals(4, honk.calls.count { it.path == TRACE })
        assertEquals(listOf("1.1.1.1", "1.1.1.2", "::1", "::2"), pick(listOf("1.1.1.1", "1.1.1.2", "1.1.1.3", "::1", "::2", "::3")))
        assertEquals(listOf("1.1.1.1", "1.1.1.2", "1.1.1.3", "1.1.1.4"), pick(listOf("1.1.1.1", "1.1.1.2", "1.1.1.3", "1.1.1.4", "1.1.1.5")))
    }

    @Test
    fun `an address goes as dst_ip and anything else as domain`() {
        assertEquals("example.com", traceInput(RvTraceQuery("example.com", "443"), ::tunCarries).domain)
        assertEquals("2001:db8::1", traceInput(RvTraceQuery("[2001:db8::1]", "443"), ::tunCarries).dstIp)
        val udp = traceInput(RvTraceQuery(" 1.1.1.1 ", "53", RvTraceProto.Udp), ::tunCarries)
        assertEquals(Triple(Transport.Udp, 53, "1.1.1.1"), Triple(udp.network, udp.dstPort, udp.dstIp))
    }
}

private const val DNS_ANSWER = """{"results":[{"type":"A","cached":false,"route":{"source":"fallback"},"status":"NOERROR","elapsed_ms":3,"question":{"name":"example.org","type":"A"},"answers":[{"name":"example.org","type":"CNAME","ttl":60,"data":"a.example.org"},{"name":"a.example.org","type":"A","ttl":60,"data":"198.51.100.20"}]}]}"""

private const val DNS = "/api/v1/dns/query?detail=full"
private const val TRACE = "/api/v1/routing/trace"

private fun dnsStatus(status: String) = """{"results":[""" + listOf("A", "AAAA").joinToString(",") {
    """{"type":"$it","cached":false,"route":{"source":"fallback"},"status":"$status","elapsed_ms":3,"question":{"name":"example.org","type":"$it"},"answers":[]}"""
} + "]}"

private fun dnsAnswer(vararg data: String) = """{"results":[{"type":"A","cached":false,"route":{"source":"fallback"},"status":"NOERROR","elapsed_ms":3,"question":{"name":"example.org","type":"A"},"answers":[""" +
    data.joinToString(",") { """{"name":"example.org","type":"${if (':' in it) "AAAA" else "A"}","ttl":60,"data":"$it"}""" } + "]}]}"
