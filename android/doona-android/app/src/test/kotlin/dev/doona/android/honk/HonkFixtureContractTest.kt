package dev.doona.android.honk

import dev.doona.android.engine.Mode
import dev.doona.android.feature.diagnostics.dnsQuery
import dev.doona.android.feature.diagnostics.flushDnsCache
import dev.doona.android.feature.diagnostics.overview
import dev.doona.android.feature.model.RvGeoInterval
import dev.doona.android.feature.settings.RvLogLevel
import dev.doona.android.feature.traffic.RV_TRAFFIC_RANGE_SECONDS
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.io.File
import kotlin.time.Duration

/**
 * Every fixture under `src/test/resources/honk/` is a body honk's native API can send: it validates against the response
 * schema of its operation in honk's OpenAPI document (`native_api_openapi.yaml`, copied from honk f0b53535f).
 * [FIXTURES] names the operation of each file; a file it does not name fails, so a new fixture comes with its operation.
 * Every body the app's writers send validates against its operation's request schema.
 */
class HonkFixtureContractTest {
    private val spec: Map<*, *> = checkNotNull(javaClass.getResourceAsStream("/native_api_openapi.yaml")).use {
        Yaml(SafeConstructor(LoaderOptions().apply { codePointLimit = SPEC_LIMIT })).load<Map<*, *>>(it)
    }

    @Test
    fun everyFixtureMatchesHonksSchema() {
        val root = File(checkNotNull(javaClass.getResource("/honk")).toURI())
        val files = root.walk().filter { it.isFile }.map { it.relativeTo(root).path.removeSuffix(".json") }.sorted().toList()
        assertTrue("no fixtures under honk/", files.isNotEmpty())
        val problems = files.flatMap { name ->
            val target = FIXTURES.entries.filter { it.key.matches(name) }.map { it.value }
            if (target.size != 1) return@flatMap listOf("$name: named by ${target.size} entries of FIXTURES, not 1")
            val body = Json.parseToJsonElement(File(root, "$name.json").readText())
            Validator().apply { check(schemaOf(target.single()), body, name) }.problems
        } + listOf(
            "GET /api/v1/nodes 200" to HonkFixtures.emptyNodes,
            "PUT /api/v1/groups/{group_id}/selection 200" to HonkFixtures.SELECTED,
        ).flatMap { (route, body) ->
            Validator().apply { check(schemaOf(route), Json.parseToJsonElement(body), route) }.problems
        }
        assertEquals("", problems.joinToString("\n"))
    }

    @Test
    fun runtimeAcceptsAtMost64Degradations() {
        val runtime = Json.parseToJsonElement(HonkFixtures.body("runtime/runtime-example")) as JsonObject
        val schema = schemaOf("GET /api/v1/runtime 200")
        for (size in 64..65) {
            val entries = List(size) { Json.parseToJsonElement("""{"component":"component-$it","since":"2026-08-15T10:00:00Z","code":"degraded","message":"Unavailable"}""") }
            val body = JsonObject(runtime + ("degradations" to JsonArray(entries)))
            assertEquals(size == 64, Validator().apply { check(schema, body, "runtime") }.problems.isEmpty())
        }
    }

    /**
     * Each 流量詳情 range asks for its whole window, with honk's own cap on the points apart from it, within what honk
     * advertises (`capabilities/available`: 3600 s, 600 points).
     */
    @Test
    fun everyTrafficRangeAsksForAHistoryHonkServes() {
        val limits = (Json.parseToJsonElement(HonkFixtures.body("capabilities/available")) as JsonObject).let { (it["resources"] as JsonObject)["traffic_history"] as JsonObject }
        var asked = ""
        val api = object : NativeApi {
            override fun call(method: String, path: String, body: String?, headers: Map<String, String>): NativeResponse {
                asked = path.substringAfter('?')
                return NativeResponse(200, HonkFixtures.body("runtime/traffic-history-example"))
            }
        }
        val queries = RV_TRAFFIC_RANGE_SECONDS.map { seconds ->
            NativeRuntime(api).history(seconds)
            asked
        }
        val expected = listOf("60" to "60", "300" to "300", "900" to "600", "3600" to "600").map { (window, points) -> "window_seconds=$window&max_points=$points" }
        assertEquals(expected, queries)
        for (query in queries) {
            val (window, points) = query.split('&').map { it.substringAfter('=').toLong() }
            assertTrue(query, window <= (limits["max_window_seconds"] as JsonPrimitive).long && points <= (limits["max_points"] as JsonPrimitive).long)
        }
    }

    /** Each writer in honk/ sends its body once; honk answers 503 so the write stops there. */
    @Test
    fun everyRequestBodyMatchesHonksSchema() = runBlocking {
        val sent = mutableListOf<HonkFake.Call>()
        val api = object : NativeApi {
            override fun call(method: String, path: String, body: String?, headers: Map<String, String>): NativeResponse {
                sent += HonkFake.Call(method, path, body, headers)
                return NativeResponse(503, HonkExamples.UNAVAILABLE)
            }
        }
        val writes = catalogRequestWriters(api) + runtimeRequestWriters(api)
        val problems = writes.flatMapIndexed { index, write ->
            val before = sent.size
            val _ = runCatching { write() }
            val calls = sent.drop(before).filter { it.method != "GET" }
            if (calls.isEmpty()) return@flatMapIndexed listOf("write $index sent nothing")
            calls.flatMap { call ->
                val at = "${call.method} ${call.path}"
                val schema = requestSchemaOf(call.method, call.path.substringBefore('?'), call.headers["Content-Type"] ?: "application/json")
                when {
                    schema != null -> Validator().apply { check(schema, Json.parseToJsonElement(call.body ?: "null"), at) }.problems

                    // honk takes nothing or an empty object where its operation reads no body (body.rs, no_inputs).
                    call.body == null || call.body == "{}" -> emptyList()

                    else -> listOf("$at: a body for an operation that takes none")
                }
            }
        }
        assertEquals("", problems.joinToString("\n"))
    }

    private fun catalogRequestWriters(api: NativeApi): List<suspend () -> Unit> {
        val config = nativeJson.decodeFromString(HonkGroupConfig.serializer(), HonkFixtures.body("groups/group-proxy"))
        val entry = nativeJson.decodeFromString(HonkConfig.serializer(), HonkFixtures.body("config/editable")).main
        val edited = config.copy(policy = HonkGroupPolicy("urltest", "min_moving_avg"), name = "proxy-2", config = config.config.copy(memberIds = listOf("group-jp"), exit = "hk-01"))
        return listOf(
            { NativeCatalog(api).addProvider("訂閱", "https://example.com/sub", null) },
            { NativeCatalog(api).addProvider("訂閱", "https://example.com/sub", "clash-verge/v2") },
            { NativeCatalog(api).removeProvider("s1") },
            { NativeCatalog(api).addNode("香港 01", "ss://YWVzLTI1Ni1nY206cGFzcw@203.0.113.7:8388#hk") },
            { NativeCatalog(api).addChain("hk-via-jp", listOf("jp-01", "hk-01")) },
            { NativeCatalog(api).removeNode("node-hk-01") },
            { NativeCatalog(api).select("group-proxy", "node-hk-01", SelectionNetwork.Both) },
            { NativeCatalog(api).clearSelection("group-proxy", SelectionNetwork.Both) },
            { NativeCatalog(api).refreshProvider("s1") },
            { NativeCatalog(api).editProvider("s1", buildJsonObject { put("route", "direct") }) },
            { NativeCatalog(api).previewLinks("ss://YWVzLTI1Ni1nY206cGFzcw@203.0.113.7:8388#hk\n") },
            { NativeConfig(api).replace("main", "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", "global {}\n") },
            { NativeConfig(api).validate(listOf("config.dae" to "global {}\n", "nodes.dae" to "node {}\n")) },
            { NativeConfig(api).validate(listOf("config.dae" to "global {}\n"), includeDiff = true) },
            { NativeConfig(api).create("rules/new.dae", "") },
            { NativeConfig(api).create("rules/new.dae", "", includeIn = entry) },
            { NativeGroupConfig(api).write("group-proxy", config, edited) },
            { val _ = NativeGroupConfig(api).createGroup(HonkGroupCreate("jp", HonkGroupPolicy("urltest", "urltest"), listOf("node-hk-01"))) },
            { val _ = NativeGroupConfig(api).createGroup(HonkGroupCreate("pick", HonkGroupPolicy("selector", "selector"), listOf("node-hk-01"), "hk-01", "node-hk-01", "direct")) },
        )
    }

    private fun runtimeRequestWriters(api: NativeApi): List<suspend () -> Unit> {
        val group = nativeJson.decodeFromString(Group.serializer(), HonkFixtures.body("groups/group-proxy"))
        val geo = nativeJson.decodeFromString(GeoData.serializer(), HonkFixtures.body("geodata/loaded"))
        return listOf(
            { NativeRuntime(api).setMode(Mode.Global, HonkModePin("group", "group-proxy")) },
            { NativeRuntime(api).setMode(Mode.Rule) },
            { NativeSettings(api).setGeoInterval(RvGeoInterval.Weekly) },
            { NativeSettings(api).setGeoInterval(RvGeoInterval.Off) },
            { NativeSettings(api).setSubscriptionAutoUpdate(true) },
            { NativeSettings(api).setGeoSources(geoip = listOf("https://example.com/geoip.dat")) },
            { NativeSettings(api).resetGeoSources() },
            { NativeSettings(api).updateGeo(geo, Duration.ZERO) },
            { val _ = NativeSettings(api).overrideLogLevel(RvLogLevel.Info) },
            { val _ = NativeSettings(api).overrideLogLevel(RvLogLevel.Info, ifMatch = "6f1c2f4e-5b3a-4c1e-9a53-0d6f1f2b7a11") },
            { NativeConnections(api).close("conn-1") },
            { api.dnsQuery("example.com", bypass = false) },
            { api.flushDnsCache() },
            { NativeProbes(api).node("node-hk-01") },
            { NativeProbes(api).groups(emptyList(), listOf(Node("11111111-1111-4111-8111-111111111111", "hk", "vless", subscriptionTag = null, providerId = "inline", groupIds = emptyList(), health = emptyList()))) },
            { NativeProbes(api).groups(listOf(group)) },
            { NativeProbes(api).nodeExitIp("node-hk-01") },
            { NativeProbes(api).groupExitIp("group-proxy") },
            { NativeRouting(api).trace(HonkTraceInput(Transport.Tcp, 443, domain = "example.com")) },
            { NativeRouting(api).trace(HonkTraceInput(Transport.Udp, 53, dstIp = "192.0.2.1")) },
            { NativeRevisions(api).activate(3) },
            { NativeRevisions(api).rename(3, "回家前") },
            { NativeRevisions(api).rename(3, null) },
        )
    }

    /** The fields honk b17561d6e added decode from the fixtures, which the first test holds to its schemas. */
    @Test
    fun theFieldsHonkAddedDecode() {
        fun <T> decode(serializer: KSerializer<T>, name: String): T = nativeJson.decodeFromString(serializer, HonkFixtures.body(name))
        val (hk, chain) = decode(NodeList.serializer(), "nodes/chain").nodes
        assertEquals(listOf("example.com", 443, true, null), listOf(hk.server, hk.port, hk.tls, hk.hops))
        assertEquals(listOf(null, null, null, listOf("hk-01", "jp-01")), listOf(chain.server, chain.port, chain.tls, chain.hops))
        val provider = decode(ProviderList.serializer(), "providers/list").providers.first()
        assertEquals(listOf("uri", "honk/0.1.0"), listOf(provider.format, provider.userAgent))
        assertEquals(false, decode(ProviderEdit.serializer(), "provider-edit/renamed").nodesCleared)
        assertEquals("hk-01", decode(NodeShareLink.serializer(), "share-link/node-hk-01").link.substringAfter('#'))
        assertEquals(listOf<String?>(null), decode(ListSerializer(GroupSummary.serializer()), "groups/list").map { it.exit })
        val group = decode(HonkGroupConfig.serializer(), "groups/group-proxy").config
        assertEquals(listOf("node-hk-01", "group-jp"), group.memberIds)
        assertEquals(null, group.exit)
        assertTrue("exit" in decode(Group.serializer(), "groups/group-proxy").capabilities.mutableConfig)
        val score = decode(Group.serializer(), "groups/score")
        assertEquals(listOf("1284", "96", "7", "2"), score.runtime.score?.let { listOf(it.connectionsStarted, it.trialsSucceeded, it.trialsFailed, it.trialsCancelled) })
        assertEquals(listOf(3L, 1L, 1L, 1L), score.runtime.score?.coverage?.let { listOf(it.candidates, it.evaluated, it.unevaluated, it.pending) })
        assertEquals(listOf("evaluated", "pending"), score.members.map { it.coverage?.state })
        assertEquals("availability", score.members.last().coverage?.question)
        val revision = decode(HonkRevision.serializer(), "revisions/detail-3")
        assertEquals("before rules", revision.name)
        assertEquals(listOf<Int?>(null), revision.files.map { it.parent })
        assertEquals(null, decode(HonkRevisions.serializer(), "revisions/list").revisions.first().name)
        val rule = decode(HonkRules.serializer(), "rules/running").rules.first()
        assertEquals(listOf("8192", "65536"), listOf(rule.uploadBytes, rule.downloadBytes))
        assertEquals(listOf(10042L, null), decode(ConnectionListDto.serializer(), "connections/connections-example").let { it.tcp + it.udp }.map { it.ownerUid })
        assertEquals(false, decode(GeoData.serializer(), "geodata/loaded").updating)
        assertEquals(true, decode(RuntimeSettings.serializer(), "runtime-settings/current").subscriptions?.autoUpdate)
        assertEquals("rule", decode(RuntimeDto.serializer(), "runtime/runtime-example").mode)
        val history = decode(TrafficHistoryDto.serializer(), "runtime/traffic-history-example")
        assertEquals(listOf("8192", "32768"), listOf(history.peakUpload, history.peakDownload))
        val mode = decode(HonkRuntimeMode.serializer(), "runtime-mode/global-group")
        assertEquals(listOf("global", "group-proxy", true), listOf(mode.mode, mode.target?.id, mode.target?.available))
        assertEquals(null, decode(HonkRuntimeMode.serializer(), "runtime-mode/rule").target)
        val days = decode(HonkUsage.serializer(), "usage/day").buckets
        assertEquals(listOf("2026-08-14", "2026-08-15"), days.map { it.date })
        assertEquals("1288490188", days.first().downloadBytes)
        assertEquals(listOf<String?>(null, null), decode(HonkUsage.serializer(), "usage/hour").buckets.map { it.date })
    }

    /** The fields and replies honk be5883166 added decode from the fixtures. */
    @Test
    fun theFieldsHonkBe588316AddedDecode() {
        fun <T> decode(serializer: KSerializer<T>, name: String): T = nativeJson.decodeFromString(serializer, HonkFixtures.body(name))
        val provider = decode(ProviderList.serializer(), "providers/list").providers.first()
        assertEquals(listOf(86400, false, null), listOf(provider.updateInterval, provider.refreshing, provider.refreshOperationId))
        assertEquals(listOf("source-main", 2, null), listOf(provider.source?.sourceId, provider.source?.span?.startLine, provider.source?.uaSpan))
        assertEquals(6, decode(Group.serializer(), "groups/group-proxy").source?.span?.startLine)
        val node = decode(Node.serializer(), "node-detail/node-hk-01")
        assertEquals(listOf(45.0, 41.0), node.health.single().history.map { it.latencyMs })
        val probe = decode(Operation.serializer(ProbeResult.serializer()), "operations/probe-complete").result!!.results
        assertEquals(listOf(null, SocketOsError.NetworkUnreachable), probe.map { it.socketError?.osError })
        assertEquals(listOf(97L, 0L), decode(HonkUsage.serializer(), "usage/hour").buckets.map { it.connections })
        assertEquals(1L, decode(HonkRevisions.serializer(), "revisions/restored").revisions.single().restoredFrom)
        assertEquals("6f1c2f4e-5b3a-4c1e-9a53-0d6f1f2b7a11", decode(RuntimeSettings.serializer(), "runtime-settings/level-overridden").log?.levelVersion)
        assertEquals(null, decode(RuntimeSettings.serializer(), "runtime-settings/current").log?.levelVersion)
        val rules = decode(HonkRules.serializer(), "rules/running")
        assertEquals(listOf(26, "source-routing", 14), listOf(rules.rules.first().source?.span?.endColumn, rules.fallbackAnchor?.sourceId, rules.fallbackAnchor?.insertAt?.startLine))
        val dns = decode(HonkDnsRules.serializer(), "dns-rules/running")
        assertEquals(listOf(43, 46), listOf(dns.requestFallbackAnchor?.insertAt?.startLine, dns.responseFallbackAnchor?.insertAt?.startLine))
        val counters = decode(HonkDnsStats.serializer(), "dns-stats/running").counters
        assertEquals(listOf(1200L, 300L, Long.MAX_VALUE), listOf(counters["cache_hit"], counters["cache_miss"], counters["outcome_error"]))
        val upstreams = decode(HonkDnsUpstreams.serializer(), "dns-upstreams/running").upstreams
        assertEquals(listOf<Int?>(3, null), upstreams.map { it.source?.span?.startLine })
        val preview = decode(HonkNodeLinkPreview.serializer(), "node-preview/mixed")
        assertEquals(listOf("hk", "unknown-protocol"), listOf(preview.importable.single().name, preview.skipped.single().code))
        val diff = decode(HonkValidation.serializer(), "config-validate/diff").diff!!
        assertEquals(listOf("hk-02", 2), listOf(diff.nodes.items.single().name, diff.routing.items.single().after))
        assertEquals(null, decode(HonkValidation.serializer(), "config-validate/valid").diff)
    }

    /** The fields and replies honk 477925f94 added decode from the fixtures. */
    @Test
    fun theFieldsHonk477925f94AddedDecode() {
        fun <T> decode(serializer: KSerializer<T>, name: String): T = nativeJson.decodeFromString(serializer, HonkFixtures.body(name))
        val node = decode(Node.serializer(), "node-detail/node-hk-01").health.single().stability
        assertEquals(listOf(10, 9, 4.0), listOf(node?.attempts, node?.successes, node?.jitterMs))
        val counts = decode(HonkConfig.serializer(), "config/editable").honk?.compatibility
        assertEquals(listOf(2, 1), listOf(counts?.skipped, counts?.partiallyApplied))
        val exit = decode(HonkExitIp.serializer(), "exit-ip/partial")
        assertEquals(listOf("203.0.113.7", null), listOf(exit.ipv4?.ip, exit.ipv6?.ip))
    }

    /** The fields and replies honk f0b53535f added decode from the fixtures. */
    @Test
    fun theFieldsHonkF0b53535fAddedDecode() {
        val skipped = nativeJson.decodeFromString(
            HonkNodeLinkPreview.serializer(),
            """{"importable":[],"skipped":[{"line":2,"code":"invalid-config-value","field":"nodes.tls"}],"importable_count":0,"skipped_count":1,"warnings_truncated":false}""",
        ).skipped.single()
        assertEquals("nodes.tls", skipped.field)
        val api = FakeHonk().apply {
            on("GET", "/api/v1/runtime", 200, HonkFixtures.body("runtime/runtime-example"))
            on("GET", "/api/v1/version", 200, HonkFixtures.body("version/build"))
            on("GET", "/api/v1/capabilities", 200, HonkFixtures.body("capabilities/available"))
            on("GET", "/api/v1/datapath", 200, HonkFixtures.body("datapath/userspace"))
        }
        val datapath = api.overview()
        assertEquals(listOf<Long?>(12L, 0L, 7L), listOf(datapath.preAcceptCapacityDrops, datapath.postAcceptBudgetAborts, datapath.tunWritePressureDrops))
    }

    /** The validator rejects what the schema forbids: a missing field, a wrong type, a value outside an enum. */
    @Test
    fun theValidatorRejectsBodiesOutsideTheSchema() {
        val rules = schemaOf("GET /api/v1/rules 200")
        val body = Json.parseToJsonElement(HonkFixtures.body("rules/running")).let { it as JsonObject }
        assertEquals(emptyList<String>(), Validator().apply { check(rules, body, "ok") }.problems)
        val missing = JsonObject(body - "fallback")
        assertTrue(Validator().apply { check(rules, missing, "missing") }.problems.isNotEmpty())
        val wrongType = JsonObject(body + ("generation_id" to JsonPrimitive(1)))
        assertTrue(Validator().apply { check(rules, wrongType, "type") }.problems.isNotEmpty())
        val group = schemaOf("GET /api/v1/groups/{group_id} 200")
        val detail = Json.parseToJsonElement(HonkFixtures.body("groups/group-proxy")) as JsonObject
        val policy = JsonObject(mapOf("kind" to JsonPrimitive("fastest"), "native" to JsonPrimitive("urltest")))
        assertTrue(Validator().apply { check(group, JsonObject(detail + ("policy" to policy)), "enum") }.problems.isNotEmpty())
    }

    /** The JSON schema of `METHOD path status`, or of `#/components/schemas/Name`. */
    private fun schemaOf(target: String): Any {
        if (target.startsWith("#/")) return resolve(target)
        val (method, path, status) = target.split(" ")
        val paths = spec["paths"] as Map<*, *>
        val operation = ((paths[path] as Map<*, *>)[method.lowercase()] as Map<*, *>)
        var response = (operation["responses"] as Map<*, *>)[status] as Map<*, *>
        (response["\$ref"] as String?)?.let { response = resolve(it) as Map<*, *> }
        return checkNotNull(((response["content"] as Map<*, *>)["application/json"] as Map<*, *>)["schema"]) { "no schema for $target" }
    }

    /** The request schema of [method] [path] for [media], null when the operation reads no body. */
    private fun requestSchemaOf(method: String, path: String, media: String): Any? {
        val paths = spec["paths"] as Map<*, *>
        val route = (
            paths[path] ?: paths.entries.single { (template, _) ->
                Regex((template as String).replace(Regex("\\{[^}]+}"), "[^/]+")).matches(path)
            }.value
            ) as Map<*, *>
        var body = (route[method.lowercase()] as Map<*, *>)["requestBody"] as Map<*, *>? ?: return null
        (body["\$ref"] as String?)?.let { body = resolve(it) as Map<*, *> }
        return checkNotNull(((body["content"] as Map<*, *>)[media] as Map<*, *>?)?.get("schema")) { "$method $path takes no $media" }
    }

    private fun resolve(ref: String): Any = ref.removePrefix("#/").split("/").fold<String, Any>(spec) { node, key -> (node as Map<*, *>)[key]!! }

    /**
     * JSON Schema 2020-12 as honk's document uses it: types, objects, arrays, strings, numbers, enum and const, and the
     * combinators. `format`, `description` and annotations are not checked.
     */
    private inner class Validator {
        val problems = mutableListOf<String>()

        fun check(schema: Any?, value: JsonElement, at: String) {
            valid(schema, value, at, record = true)
        }

        private fun valid(schema: Any?, value: JsonElement, at: String, record: Boolean): Boolean {
            if (schema == true || schema == null) return true
            if (schema == false) return fail(record, "$at: no value is allowed")
            val s = schema as Map<*, *>
            var ok = true
            fun require(condition: Boolean, problem: () -> String) {
                if (!condition) ok = fail(record, "$at: ${problem()}") && ok
            }
            (s["\$ref"] as String?)?.let { ok = valid(resolve(it), value, at, record) && ok }
            s["type"]?.let { type ->
                val types = if (type is List<*>) type.map { it as String } else listOf(type as String)
                require(types.any { isType(value, it) }) { "${kind(value)} is not $types" }
            }
            s["enum"]?.let { values -> require((values as List<*>).any { same(it, value) }) { "$value is not one of $values" } }
            if (s.containsKey("const")) require(same(s["const"], value)) { "$value is not ${s["const"]}" }
            (s["allOf"] as List<*>?)?.forEach { ok = valid(it, value, at, record) && ok }
            (s["anyOf"] as List<*>?)?.let { options -> require(options.any { valid(it, value, at, false) }) { "matches no anyOf" } }
            (s["oneOf"] as List<*>?)?.let { options ->
                val n = options.count { valid(it, value, at, false) }
                require(n == 1) { "matches $n oneOf options" }
            }
            s["not"]?.let { require(!valid(it, value, at, false)) { "matches its not" } }
            s["if"]?.let { condition ->
                val branch = if (valid(condition, value, at, false)) s["then"] else s["else"]
                if (branch != null) ok = valid(branch, value, at, record) && ok
            }
            when (value) {
                is JsonObject -> ok = obj(s, value, at, record) && ok
                is JsonArray -> ok = array(s, value, at, record) && ok
                is JsonPrimitive -> ok = primitive(s, value, at, record) && ok
            }
            return ok
        }

        private fun obj(s: Map<*, *>, value: JsonObject, at: String, record: Boolean): Boolean {
            var ok = true
            (s["required"] as List<*>?)?.forEach { if (it !in value) ok = fail(record, "$at: no $it") && ok }
            (s["minProperties"] as Int?)?.let { if (value.size < it) ok = fail(record, "$at: fewer than $it fields") && ok }
            val properties = s["properties"] as Map<*, *>? ?: emptyMap<Any, Any>()
            val patterns = (s["patternProperties"] as Map<*, *>?).orEmpty().map { (k, v) -> Regex(k as String) to v }
            for ((key, field) in value) {
                val matched = patterns.filter { it.first.containsMatchIn(key) }
                if (key in properties) ok = valid(properties[key], field, "$at.$key", record) && ok
                matched.forEach { ok = valid(it.second, field, "$at.$key", record) && ok }
                if (key !in properties && matched.isEmpty() && s.containsKey("additionalProperties")) {
                    ok = valid(s["additionalProperties"], field, "$at.$key", record) && ok
                }
            }
            return ok
        }

        private fun array(s: Map<*, *>, value: JsonArray, at: String, record: Boolean): Boolean {
            var ok = true
            s["items"]?.let { items -> value.forEachIndexed { i, item -> ok = valid(items, item, "$at[$i]", record) && ok } }
            (s["minItems"] as Int?)?.let { if (value.size < it) ok = fail(record, "$at: fewer than $it items") && ok }
            (s["maxItems"] as Int?)?.let { if (value.size > it) ok = fail(record, "$at: more than $it items") && ok }
            if (s["uniqueItems"] == true && value.toSet().size != value.size) ok = fail(record, "$at: repeated items") && ok
            s["contains"]?.let { c -> if (value.none { valid(c, it, at, false) }) ok = fail(record, "$at: contains none") && ok }
            return ok
        }

        private fun primitive(s: Map<*, *>, value: JsonPrimitive, at: String, record: Boolean): Boolean {
            var ok = true
            if (value.isString) {
                val text = value.content
                val length = text.codePointCount(0, text.length)
                (s["minLength"] as Int?)?.let { if (length < it) ok = fail(record, "$at: shorter than $it") && ok }
                (s["maxLength"] as Int?)?.let { if (length > it) ok = fail(record, "$at: longer than $it") && ok }
                (s["pattern"] as String?)?.let { if (!Regex(it).containsMatchIn(text)) ok = fail(record, "$at: '$text' does not match $it") && ok }
            } else {
                value.doubleOrNull?.let { n ->
                    (s["minimum"] as Number?)?.let { if (n < it.toDouble()) ok = fail(record, "$at: $n < $it") && ok }
                    (s["maximum"] as Number?)?.let { if (n > it.toDouble()) ok = fail(record, "$at: $n > $it") && ok }
                }
            }
            return ok
        }

        private fun fail(record: Boolean, problem: String): Boolean {
            if (record) problems += problem
            return false
        }
    }

    private fun isType(value: JsonElement, type: String): Boolean {
        val bare = (value as? JsonPrimitive)?.takeUnless { it.isString || it is JsonNull }
        return when (type) {
            "null" -> value is JsonNull
            "object" -> value is JsonObject
            "array" -> value is JsonArray
            "string" -> value is JsonPrimitive && value.isString
            "boolean" -> bare?.booleanOrNull != null
            "integer" -> bare?.longOrNull != null
            "number" -> bare?.doubleOrNull != null
            else -> error("type $type")
        }
    }

    private fun kind(value: JsonElement) = when (value) {
        is JsonNull -> "null"
        is JsonObject -> "an object"
        is JsonArray -> "an array"
        is JsonPrimitive -> if (value.isString) "a string" else "the value ${value.content}"
    }

    /** A YAML value (from the schema) equal to a JSON one. */
    private fun same(expected: Any?, value: JsonElement): Boolean = when (expected) {
        null -> value is JsonNull
        is String -> value is JsonPrimitive && value.isString && value.content == expected
        is Boolean -> value is JsonPrimitive && !value.isString && value.booleanOrNull == expected
        is Number -> value is JsonPrimitive && !value.isString && value.doubleOrNull == expected.toDouble()
        is List<*> -> value is JsonArray && value.size == expected.size && expected.indices.all { same(expected[it], value[it]) }
        is Map<*, *> -> value is JsonObject && value.size == expected.size && expected.all { (k, v) -> same(v, value[k as String] ?: return false) }
        else -> false
    }

    private companion object {
        /** honk's document is about 480 KB; snakeyaml reads 3 MB by default but say so rather than rely on it. */
        const val SPEC_LIMIT = 8 * 1024 * 1024

        /** Each fixture (path under honk/, no `.json`) and the operation whose response it is. */
        val FIXTURES: Map<Regex, String> = mapOf(
            "errors/.*" to "#/components/schemas/ErrorResponse",
            "groups/(list|rv-sample|rv-sample-long|honk-groups|report-secrets)" to "GET /api/v1/groups 200",
            "groups/(group-proxy|score|(rv-sample(-long)?|honk-groups)-g-.+|report-secrets-.+)" to "GET /api/v1/groups/{group_id} 200",
            "nodes/.*" to "GET /api/v1/nodes 200",
            "node-detail/.*" to "GET /api/v1/nodes/{node_id} 200",
            "node-preview/.*" to "POST /api/v1/x-honk/nodes/preview 200",
            "dns-stats/.*" to "GET /api/v1/x-honk/dns/stats 200",
            "dns-upstreams/.*" to "GET /api/v1/x-honk/dns/upstreams 200",
            "providers/(?!created-|deleted$).*" to "GET /api/v1/providers 200",
            "providers/created-.*" to "POST /api/v1/providers 201",
            "providers/deleted" to "DELETE /api/v1/providers/{provider_id} 200",
            "rules/.*" to "GET /api/v1/rules 200",
            "dns-rules/.*" to "GET /api/v1/dns/rules 200",
            "runtime/runtime-.*" to "GET /api/v1/runtime 200",
            "runtime/outbounds-.*" to "GET /api/v1/runtime/outbounds 200",
            "runtime/traffic-history-.*" to "GET /api/v1/runtime/traffic/history 200",
            "config/.*" to "GET /api/v1/config 200",
            "config-replace/.*" to "PUT /api/v1/config/sources/{source_id} 202",
            "operations/(?!provider-(create|delete|refresh)-accepted$).*" to "GET /api/v1/operations/{operation_id} 200",
            "operations/provider-create-accepted" to "POST /api/v1/providers 202",
            "operations/provider-delete-accepted" to "DELETE /api/v1/providers/{provider_id} 202",
            "operations/provider-refresh-accepted" to "POST /api/v1/providers/{provider_id}/refresh 202",
            "probes/.*" to "POST /api/v1/probes 202",
            "exit-ip/.*" to "POST /api/v1/x-honk/exit-ip 200",
            "geodata/(loaded|packaged|rv-sample)" to "GET /api/v1/geodata 200",
            "geodata/update-queued" to "POST /api/v1/geodata/update 202",
            "geodata/update-in-flight" to "#/components/schemas/ErrorResponse",
            "revisions/(?!detail-).*" to "GET /api/v1/x-honk/config/revisions 200",
            "revisions/detail-.*" to "GET /api/v1/x-honk/config/revisions/{number} 200",
            "runtime-mode/.*" to "GET /api/v1/x-honk/runtime/mode 200",
            "usage/.*" to "GET /api/v1/x-honk/runtime/usage 200",
            "share-link/.*" to "GET /api/v1/x-honk/nodes/{node_id}/share-link 200",
            "provider-edit/.*" to "PATCH /api/v1/x-honk/providers/{provider_id} 200",
            "config-validate/.*" to "POST /api/v1/config/validate 200",
            "routing-trace/.*" to "POST /api/v1/routing/trace 200",
            "group-config/patch-queued" to "PATCH /api/v1/groups/{group_id}/config 202",
            "flows/.*" to "GET /api/v1/flows 200",
            "runtime-settings/.*" to "GET /api/v1/runtime/settings 200",
            "version/.*" to "GET /api/v1/version 200",
            "capabilities/.*" to "GET /api/v1/capabilities 200",
            "connections/connections-.*" to "GET /api/v1/connections 200",
            "connections/close-all-.*" to "DELETE /api/v1/connections 200",
            "connections/close-gone-.*" to "#/components/schemas/ErrorResponse",
            "datapath/.*" to "GET /api/v1/datapath 200",
        ).mapKeys { Regex(it.key) }
    }
}
