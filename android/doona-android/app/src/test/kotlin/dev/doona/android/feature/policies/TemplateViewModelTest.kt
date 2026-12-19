@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.doona.android.feature.policies

import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.model.RvChange
import dev.doona.android.feature.model.RvRuleMatch
import dev.doona.android.feature.model.RvRuleSource
import dev.doona.android.feature.model.rvTemplate
import dev.doona.android.honk.FakeHonk
import dev.doona.android.honk.HonkFixtures
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeConfig
import dev.doona.android.honk.NativeResponse
import dev.doona.android.honk.PolicyHonkFixtures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 範本 and its review on honk serving the RV sample ([PolicyHonkFixtures]). */
class TemplateViewModelTest {
    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `範本 lists doona's templates, marks the one honk runs, and a failed read says so until 重試`() = runTest {
        val honk = PolicyHonkFixtures.rvSample().apply { on("GET", "/api/v1/config", 503, HonkFixtures.body("errors/snapshot-unavailable")) }
        val vm = TemplateViewModel(honk, io = UnconfinedTestDispatcher(testScheduler))
        advanceUntilIdle()
        assertEquals(ErrorCode.ReadFailed, vm.uiState.value.failure)
        assertNull(vm.uiState.value.templates)

        honk.on("GET", "/api/v1/config", 200, HonkFixtures.body("config/rv-sample"))
        vm.retry()
        advanceUntilIdle()
        assertNull(vm.uiState.value.failure)
        assertEquals(RvRuleSource.Template(rvTemplate("cn-direct")), vm.uiState.value.source)
        assertEquals(LISTED.map { rvTemplate(it) }, vm.uiState.value.templates)
    }

    @Test
    fun `without a GeoSite file honk loaded, every template that reads GeoSite needs one`() = runTest {
        val honk = PolicyHonkFixtures.handWritten().apply { on("GET", "/api/v1/geodata", 404, """{"error":{"code":"capability_not_supported","message":"Unavailable"},"request_id":"geo"}""") }
        val vm = TemplateViewModel(honk, io = UnconfinedTestDispatcher(testScheduler))
        advanceUntilIdle()
        assertEquals(RvRuleSource.File, vm.uiState.value.source)
        assertEquals(LISTED.map { rvTemplate(it, needsGeosite = it in HonkTemplates.ids) }, vm.uiState.value.templates)
    }

    @Test
    fun `套用 writes the template into the routing's file, waits for honk, then leaves, and a stale file stays failed until 套用 succeeds`() = runTest {
        val honk = PolicyHonkFixtures.handWritten().apply {
            val profile = Json.parseToJsonElement(HonkFixtures.body("config/rv-sample-hand")).jsonObject
            val main = profile.getValue("sources").jsonArray.single().jsonObject
            val content = main.getValue("content").jsonPrimitive.content + "\ninclude { apple.dae }\n"
            val include = Json.parseToJsonElement(
                """{"id":"source-apple","path":"apple.dae","kind":"include","content_sha256":"962e34f9477c7cbca6c8c164dcebc5c5902061c8c2a52f5b1c9cfab8876105a9","writable":true,"loaded_at":"2026-08-15T09:30:00Z","content":"group { apple { policy: fixed(0) } }\n","line_count":1}""",
            )
            val sources = JsonArray(listOf(JsonObject(main + ("content" to JsonPrimitive(content))), include))
            on("GET", "/api/v1/config", 200, JsonObject(profile + ("sources" to sources)).toString())
            on("GET", "/api/v1/groups", 200, PolicyHonkFixtures.handGroups("apple"))
            on("PUT", "/api/v1/config/sources/source-main", 412, HonkFixtures.body("errors/stale-revision"))
            on("GET", "/api/v1/operations/op-config-01", 200, HonkFixtures.body("operations/reload-complete"))
        }
        val vm = TemplateImpactViewModel(honk, "services", HELD, io = UnconfinedTestDispatcher(testScheduler))
        advanceUntilIdle()
        assertEquals(RvRuleSource.File, vm.uiState.value.impact?.from)
        var left = 0
        vm.apply { left++ }
        advanceUntilIdle()
        assertEquals(ErrorCode.Busy, vm.uiState.value.failure)
        assertEquals(0, left)

        honk.on("PUT", "/api/v1/config/sources/source-main", 202, HonkFixtures.body("config-replace/queued"))
        vm.apply { left++ }
        advanceUntilIdle()
        assertEquals(2, honk.calls.count { it.method == "PUT" })
        assertNull(vm.uiState.value.failure)
        assertEquals(1, left)
        val put = honk.calls.last { it.method == "PUT" }
        assertEquals("\"${config(honk).main.sha256}\"", put.headers["If-Match"])
        val written = Json.parseToJsonElement(put.body!!).jsonObject.getValue("content").jsonPrimitive.content
        assertEquals(false, written.lines().any { it.trim() == "apple {" })
        assertEquals(true, written.lines().any { it.trim() == "telegram {" })
    }

    @Test
    fun `a failed validation request invalidates the previous review until a successful check`() = runTest {
        val honk = PolicyHonkFixtures.handWritten().apply {
            on("PUT", "/api/v1/config/sources/source-main", 202, HonkFixtures.body("config-replace/queued"))
            on("GET", "/api/v1/operations/op-config-01", 200, HonkFixtures.body("operations/reload-complete"))
        }
        val vm = TemplateImpactViewModel(honk, "services", HELD, io = UnconfinedTestDispatcher(testScheduler))
        honk.on("POST", "/api/v1/config/validate", 503, HonkFixtures.body("errors/temporarily-unavailable"))
        vm.load()
        advanceUntilIdle()
        var applied = 0
        vm.apply { applied++ }
        advanceUntilIdle()
        assertEquals(ErrorCode.Busy, vm.uiState.value.failure)
        assertEquals(0, honk.calls.count { it.method == "PUT" })
        assertEquals(0, applied)

        honk.on("POST", "/api/v1/config/validate", 200, HonkFixtures.body("config-validate/rv-sample-hand"))
        vm.load()
        advanceUntilIdle()
        vm.apply { applied++ }
        advanceUntilIdle()
        assertEquals(1, honk.calls.count { it.method == "PUT" })
        assertEquals(1, applied)
    }

    @Test
    fun `an older successful validation cannot supersede a failed retry`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val honk = PolicyHonkFixtures.handWritten()
        val validate = "/api/v1/config/validate"
        lateinit var vm: TemplateImpactViewModel
        val api = object : NativeApi by honk {
            override fun call(method: String, path: String, body: String?, headers: Map<String, String>): NativeResponse {
                val response = honk.call(method, path, body, headers)
                if (method == "POST" && path == validate && response.status == 200) {
                    honk.on("POST", validate, 503, HonkFixtures.body("errors/temporarily-unavailable"))
                    vm.load()
                    runCurrent()
                    assertEquals(ErrorCode.Busy, vm.uiState.value.failure)
                }
                return response
            }
        }
        vm = TemplateImpactViewModel(api, "services", HELD, io = StandardTestDispatcher(testScheduler))
        advanceUntilIdle()

        assertEquals(ErrorCode.Busy, vm.uiState.value.failure)
        assertEquals(false, vm.uiState.value.valid)
    }

    @Test
    fun `套用 writes nothing for an invalid review and retries only the files that did not land`() = runTest {
        val ads = "qname(geosite:category-ads-all) -> reject"
        val honk = PolicyHonkFixtures.rvSample().apply {
            on("GET", "/api/v1/config", 200, PolicyHonkFixtures.namedGroups(include = ads))
            on(
                "GET",
                "/api/v1/dns/rules",
                200,
                """{"generation_id":"generation-42","request":[{"rule_id":"dns_request:0","index":0,"expression":"$ads","action":"reject","upstream":null,"source":{"file":"extra.dae","source_id":"source-extra","line":1,"column":1},"kind":"rule"}],"response":[]}""",
            )
            on("POST", "/api/v1/config/validate", 200, """{"valid":false,"diagnostics":[]}""")
            on("PUT", "/api/v1/config/sources/source-main", 202, HonkFixtures.body("config-replace/queued"))
            on("PUT", "/api/v1/config/sources/source-extra", 412, HonkFixtures.body("errors/stale-revision"))
            on("GET", "/api/v1/operations/op-config-01", 200, HonkFixtures.body("operations/reload-complete"))
        }
        val vm = TemplateImpactViewModel(honk, "services", TemplateOptions(blockAds = false, blockQuic = false), io = UnconfinedTestDispatcher(testScheduler))
        advanceUntilIdle()
        vm.apply {}
        advanceUntilIdle()
        assertEquals(ErrorCode.InvalidArgument, vm.uiState.value.failure)
        assertEquals(0, honk.calls.count { it.method == "PUT" })

        honk.on("POST", "/api/v1/config/validate", 200, HonkFixtures.body("config-validate/rv-sample-hand"))
        vm.load()
        advanceUntilIdle()
        val written = vm.uiState.value.edits.first().second
        vm.apply {}
        advanceUntilIdle()
        assertEquals(ErrorCode.Busy, vm.uiState.value.failure)
        val ids = { honk.calls.filter { it.method == "PUT" }.map { it.path.substringAfterLast('/') } }
        assertEquals(listOf("source-main", "source-extra"), ids())
        // honk keeps the first file's new text when the second is refused.
        honk.on("GET", "/api/v1/config", 200, PolicyHonkFixtures.namedGroups(edit = { written }, include = ads))

        honk.on("PUT", "/api/v1/config/sources/source-extra", 202, HonkFixtures.body("config-replace/queued"))
        var applied = 0
        vm.apply { applied++ }
        advanceUntilIdle()
        assertEquals(listOf("source-main", "source-extra", "source-extra"), ids())
        assertEquals(1, applied)
    }

    @Test
    fun `套用 does nothing before the review is read`() = runTest {
        val honk = PolicyHonkFixtures.handWritten()
        honk.on("PUT", "/api/v1/config/sources/source-main", 202, HonkFixtures.body("config-replace/queued"))
        honk.on("GET", "/api/v1/operations/op-config-01", 200, HonkFixtures.body("operations/reload-complete"))
        val vm = TemplateImpactViewModel(honk, "services", HELD, io = StandardTestDispatcher(testScheduler))
        vm.apply {}
        assertEquals(emptyList<String>(), honk.calls.filter { it.method == "PUT" }.map { it.path })
        assertNull(vm.uiState.value.impact)
        advanceUntilIdle()
        vm.apply {}
        assertEquals(true, vm.uiState.value.applying)
        vm.apply {}
        advanceUntilIdle()
        assertEquals(false, vm.uiState.value.applying)
        assertNull(vm.uiState.value.failure)
        assertEquals(1, honk.calls.count { it.method == "PUT" })
    }

    @Test
    fun `a stale second file refreshes the review before writing anything`() = runTest {
        val original = PolicyHonkFixtures.namedGroups(include = "routing {\n    domain(old.example) -> direct\n}\n")
        val honk = PolicyHonkFixtures.handWritten().apply {
            on("GET", "/api/v1/config", 200, original)
            on("PUT", "/api/v1/config/sources/source-main", 202, HonkFixtures.body("config-replace/queued"))
            on("PUT", "/api/v1/config/sources/source-extra", 412, HonkFixtures.body("errors/stale-revision"))
            on("GET", "/api/v1/operations/op-config-01", 200, HonkFixtures.body("operations/reload-complete"))
        }
        val vm = TemplateImpactViewModel(honk, "services", HELD, io = UnconfinedTestDispatcher(testScheduler))
        advanceUntilIdle()

        val config = Json.parseToJsonElement(original).jsonObject
        val (main, extra) = config.getValue("sources").jsonArray.map { it.jsonObject }
        val changed = extra.getValue("content").jsonPrimitive.content.replace("old.example", "new.example")
        val updated = JsonObject(extra + mapOf("content" to JsonPrimitive(changed), "content_sha256" to JsonPrimitive("1".repeat(64))))
        honk.on("GET", "/api/v1/config", 200, JsonObject(config + ("sources" to JsonArray(listOf(main, updated)))).toString())
        var applied = 0
        vm.apply { applied++ }
        advanceUntilIdle()

        assertTrue(honk.calls.none { it.method == "PUT" })
        assertEquals(0, applied)
        assertEquals(changed, vm.uiState.value.edits.last().first.content)
    }

    @Test
    fun `the review names the removed rule after a multiline rule in another file`() = runTest {
        val honk = PolicyHonkFixtures.handWritten().apply {
            val content = PolicyHonkFixtures.namedGroups(
                edit = { it.replace("domain(geosite:openai, geosite:anthropic)", "domain(geosite:openai,\n        geosite:anthropic)") },
                include = "routing {\n    domain(suffix: corp.example) -> direct\n}\n",
            )
            on("GET", "/api/v1/config", 200, content)
        }
        val vm = TemplateImpactViewModel(honk, "services", HELD, io = UnconfinedTestDispatcher(testScheduler))
        advanceUntilIdle()

        val removed = checkNotNull(vm.uiState.value.impact).rules.single { it.change == RvChange.Remove }.rule
        assertEquals("corp.example", (removed.match as RvRuleMatch.Value).value)
    }

    @Test
    fun `套用 replaces split routing and writes each changed source in order`() = runTest {
        val kept = "node { lab: 'socks5://10.0.0.2:1080' }\n"
        val extra = kept + "routing { domain(corp.example) -> direct }\nrouting {\n    l4proto(udp) && dport(443) -> block\n    fallback: block\n}\n"
        val honk = PolicyHonkFixtures.handWritten().apply {
            on("GET", "/api/v1/config", 200, PolicyHonkFixtures.namedGroups(edit = { "include { extra.dae }\n$it" }, include = extra))
            on("PUT", "/api/v1/config/sources/source-main", 202, HonkFixtures.body("config-replace/queued"))
            on("PUT", "/api/v1/config/sources/source-extra", 202, HonkFixtures.body("config-replace/queued"))
            on("GET", "/api/v1/operations/op-config-01", 200, HonkFixtures.body("operations/reload-complete"))
        }
        val vm = TemplateImpactViewModel(honk, "services", HELD.copy(blockQuic = true), io = UnconfinedTestDispatcher(testScheduler))
        advanceUntilIdle()
        var applied = 0
        vm.apply { applied++ }
        advanceUntilIdle()

        val puts = honk.calls.filter { it.method == "PUT" }
        assertEquals(listOf("source-main", "source-extra"), puts.map { it.path.substringAfterLast('/') })
        val (main, include) = puts.map { Json.parseToJsonElement(it.body!!).jsonObject.getValue("content").jsonPrimitive.content }
        assertTrue(main.contains("include { extra.dae }"))
        assertTrue(main.contains("l4proto(udp) && dport(443) -> block"))
        assertEquals(HonkTemplates.routing.getValue("services"), routingEntries(main).drop(1))
        assertEquals(kept + "routing {\n}\nrouting {\n}\n", include)
        val checked = honk.calls.single { it.path == "/api/v1/config/validate" }
        val candidates = Json.parseToJsonElement(checked.body!!).jsonObject.getValue("sources").jsonArray
        assertEquals(listOf(main, include), candidates.map { it.jsonObject.getValue("content").jsonPrimitive.content })
        assertEquals(1, applied)
    }

    @Test
    fun `套用 seeds DNS request rules when honk only reports the implicit fallback`() = runTest {
        val original = "dns {\n    upstream {\n        default: 'udp://192.0.2.2:53'\n        alidns: 'udp://192.0.2.1:53'\n    }\n    routing {\n        request {\n        }\n        response {\n            fallback: accept\n        }\n    }\n}"
        for (dns in listOf("", original)) {
            val honk = PolicyHonkFixtures.handWritten().apply {
                val content = PolicyHonkFixtures.namedGroups(edit = { it.substringBefore("\ndns {") + "\n$dns" })
                on("GET", "/api/v1/config", 200, content)
                on("GET", "/api/v1/dns/rules", 200, """{"generation_id":"generation-42","request":[{"rule_id":"dns_request:fallback","index":0,"expression":"fallback: default","action":"upstream","upstream":"default","source":null,"kind":"fallback"}],"response":[]}""")
                on("PUT", "/api/v1/config/sources/source-main", 202, HonkFixtures.body("config-replace/queued"))
                on("GET", "/api/v1/operations/op-config-01", 200, HonkFixtures.body("operations/reload-complete"))
            }
            val options = TemplateOptions(blockAds = dns.isNotEmpty(), blockQuic = false)
            val vm = TemplateImpactViewModel(honk, "gfw", options, io = UnconfinedTestDispatcher(testScheduler))
            advanceUntilIdle()
            var applied = 0
            vm.apply { applied++ }
            advanceUntilIdle()

            val put = honk.calls.single { it.method == "PUT" }
            val written = Json.parseToJsonElement(put.body!!).jsonObject.getValue("content").jsonPrimitive.content
            assertTrue(written.contains("qname(geosite:telegram, geosite:gfw) -> cloudflare"))
            assertTrue(written.contains("fallback: alidns"))
            assertTrue(written.contains("cloudflare: 'https://1.1.1.1/dns-query?tls_server_name=cloudflare-dns.com' -> proxy"))
            assertEquals(1, written.lineSequence().count { it.trimStart().startsWith("alidns:") })
            val adRules = written.lineSequence().count { it.trim() == "qname(geosite:category-ads-all) -> reject" }
            assertEquals(if (options?.blockAds == true) 1 else 0, adRules)
            if (dns.isEmpty()) assertFalse(written.contains("default: 'udp://223.5.5.5:53'")) else assertTrue(written.contains(dns))
            assertEquals(1, applied)
        }
    }

    private fun config(honk: FakeHonk) = NativeConfig(honk).config()
}

/** 範本's rows, in order: `global` and `single` have no configuration to write. */
private val LISTED = listOf("cn-direct", "gfw", "services", "regions", "homebound")

/** The two options as the sample's configuration has them, so the review keeps both. */
private val HELD = TemplateOptions(blockAds = true, blockQuic = false)
