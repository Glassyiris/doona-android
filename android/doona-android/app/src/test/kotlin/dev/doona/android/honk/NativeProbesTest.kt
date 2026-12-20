package dev.doona.android.honk

import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.policies.tcpLatencyMs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NativeProbesTest {
    private val api = HonkFixtures.rvSample().apply {
        on("POST", "/api/v1/probes", 202, HonkFixtures.body("probes/queued"))
        on("GET", "/api/v1/operations/op-01HZX4K8W9", 200, HonkFixtures.body("operations/probe-complete"))
    }

    @After
    fun forgetColdResults() = ColdSamples.clear()

    @Test
    fun largeGroupBatchesFinishInOrderBeforeTheUngroupedNode() = runTest {
        val source = nativeJson.decodeFromString(Group.serializer(), HonkFixtures.body("groups/group-proxy"))
        val members = (1..66).map { GroupMember("m$it", "member $it", if (it == 66) MemberKind.Group else MemberKind.Node) }
        val group = Group(source.id, source.name, source.icon, source.policy, members, source.runtime, source.capabilities)
        val lists = members.dropLast(1).map { it.id }.chunked(64)
        val targets = lists + listOf(listOf("unlisted"))
        val api = SettingsHonk()
        for ((i, ids) in targets.withIndex()) {
            val href = "/api/v1/operations/op-$i"
            api.on("POST", "/api/v1/probes", 202, HonkFixtures.body("probes/queued").replace("op-01HZX4K8W9", "op-$i"))
            val target = if (i < 2) """{"type":"group","group_id":"${group.id}"}""" else """{"type":"nodes","node_ids":["unlisted"]}"""
            val results = ids.flatMap { id -> listOf("ipv4", "ipv6").map { id to it } }.joinToString { (id, family) ->
                """{"member_id":"$id","resolved_leaf_node_id":"$id","kind":"http","purpose":"data","transport":"tcp","ip_version":"$family","warmth":"cold","state":"healthy","latency_ms":45,"health_updated":true,"error":null,"observed_at":"2026-08-15T10:00:00Z"}"""
            }
            val selections = """{"tcp":null,"udp":null}"""
            val result = """{"target":$target,"selection_changed":{"tcp":false,"udp":false},"selection_before":$selections,"selection_after":$selections,"results":[$results]}"""
            api.on("GET", href, 200, """{"operation_id":"op-$i","kind":"probe","status":"succeeded","created_at":"2026-08-15T09:59:59Z","started_at":"2026-08-15T10:00:00Z","finished_at":"2026-08-15T10:00:01Z","result":$result,"error":null}""")
        }
        NativeProbes(api).groups(listOf(group), listOf(node("m1", "inline"), node("unlisted", "inline"), node("builtin", null)))
        assertEquals(targets.indices.flatMap { listOf("/api/v1/probes", "/api/v1/operations/op-$it") }, api.calls.map { it.path })
        val bodies = api.calls.filter { it.method == "POST" }.map { Json.parseToJsonElement(it.body!!).jsonObject }
        assertEquals(lists, bodies.take(2).map { it.getValue("members").jsonArray.map { id -> id.jsonPrimitive.content } })
        val lastTarget = bodies.last().getValue("target").jsonObject
        assertEquals("nodes", lastTarget.getValue("type").jsonPrimitive.content)
        assertEquals(listOf("unlisted"), lastTarget.getValue("node_ids").jsonArray.map { it.jsonPrimitive.content })
        assertTrue(bodies.all { it.getValue("attempt_timeout_ms").jsonPrimitive.content == "5000" })
    }

    @Test
    fun aMissingUngroupedNodeDoesNotPreventOtherNodeProbes() = runTest {
        val nodes = listOf("gone", "remaining").map { node(it) }
        api.on("POST", "/api/v1/probes", 404, HonkFixtures.body("errors/group-not-found"))
        val error = runCatching { NativeProbes(api).groups(emptyList(), nodes) }.exceptionOrNull()
        assertEquals(ErrorCode.NotFound, (error as? EngineException)?.code)
        val asked = api.calls.map { Json.parseToJsonElement(it.body!!).jsonObject.getValue("target").jsonObject.getValue("node_ids").jsonArray.map { id -> id.jsonPrimitive.content } }
        assertEquals(listOf(listOf("gone", "remaining"), listOf("gone"), listOf("remaining")), asked)
    }

    @Test
    fun aColdResultStaysForTheNodeAndGroupItMeasuredWhateverHonkReportsNext() = runTest {
        val result = """{"member_id":"node-hk-01","resolved_leaf_node_id":"node-hk-01","kind":"http","purpose":"data","transport":"tcp","ip_version":"ipv4","warmth":"cold","state":"healthy","latency_ms":45,"health_updated":true,"error":null,"observed_at":"2026-08-15T10:00:00Z"}"""
        val selections = """{"tcp":null,"udp":null}"""
        val done = """{"target":{"type":"node","node_id":"node-hk-01"},"selection_changed":{"tcp":false,"udp":false},"selection_before":$selections,"selection_after":$selections,"results":[$result]}"""
        api.on("GET", "/api/v1/operations/op-01HZX4K8W9", 200, """{"operation_id":"op-01HZX4K8W9","kind":"probe","status":"succeeded","created_at":"2026-08-15T09:59:59Z","started_at":"2026-08-15T10:00:00Z","finished_at":"2026-08-15T10:00:01Z","result":$done,"error":null}""")
        val group = groups("g1").single()
        val warm = HealthObservation(Transport.Tcp, HealthState.Healthy, 12.0, observedAt = "2026-08-16T10:00:00Z", error = null, measurement = "http_round_trip", warmth = "warm")
        val node = Node("node-hk-01", "hk", "trojan", subscriptionTag = null, providerId = "inline", groupIds = emptyList(), health = listOf(warm))
        assertNull(node.latestProbe)
        assertNull(group.tcpLatencyMs())

        NativeProbes(api).groups(listOf(group), listOf(node))

        assertEquals(45.0, node.latestProbe?.latencyMs)
        assertEquals(45, group.tcpLatencyMs())
    }

    @Test
    fun aNodeProbeAsksForOneHttpRoundTripAndWaitsForItsOperation() = runTest {
        NativeProbes(api).node("n-1")

        val body = Json.parseToJsonElement(checkNotNull(api.calls.single { it.method == "POST" }.body)).jsonObject
        assertEquals("""{"target":{"type":"node","node_id":"n-1"},"kind":"http","transport":["tcp"],"ip_version":"any","warmth":"cold","attempt_timeout_ms":5000}""", body.toString())
        assertEquals(1, api.calls.count { it.path == "/api/v1/operations/op-01HZX4K8W9" })
    }

    @Test
    fun aNodeProbeHonkCouldNotRunFailsWithItsError() = runTest {
        val completed = Json.parseToJsonElement(HonkFixtures.body("operations/probe-complete")).jsonObject
        for ((code, message) in mapOf(
            "probe_cancelled" to "Probe was cancelled before measurement.",
            "probe_deadline" to "Probe deadline expired before measurement.",
            "engine_unavailable" to "Engine is not ready for this operation",
            "probe_interrupted" to "Probe worker did not complete.",
            "probe_cleanup_failed" to "Probe runtime cleanup failed.",
        )) {
            val details = if (code == "probe_cleanup_failed") completed.getValue("result") else JsonNull
            val error = JsonObject(mapOf("code" to JsonPrimitive(code), "message" to JsonPrimitive(message), "details" to details))
            val failed = JsonObject(completed + mapOf("status" to JsonPrimitive("failed"), "result" to JsonNull, "error" to error))
            api.on("GET", "/api/v1/operations/op-01HZX4K8W9", 200, failed.toString())
            val probes = NativeProbes(api)
            assertEquals(code, ErrorCode.ProbeIncomplete, (runCatching { probes.node("n-1") }.exceptionOrNull() as? EngineException)?.code)
            assertEquals(code, ErrorCode.ProbeIncomplete, (runCatching { probes.groups(groups("group-proxy")) }.exceptionOrNull() as? EngineException)?.code)
        }
    }

    @Test
    fun aRefusedGroupDoesNotAbandonAnAcceptedProbe() = runTest {
        val limited = object : NativeApi by api {
            override fun call(method: String, path: String, body: String?, headers: Map<String, String>): NativeResponse =
                if (method == "POST" && body.orEmpty().contains("\"g2\"")) {
                    NativeResponse(503, HonkFixtures.body("errors/temporarily-unavailable"))
                } else {
                    api.call(method, path, body, headers)
                }
        }
        val error = runCatching { NativeProbes(limited).groups(listOf(group("g1", listOf("n1")), group("g2", listOf("n2")))) }.exceptionOrNull()
        assertEquals(ErrorCode.Busy, (error as? EngineException)?.code)
        assertEquals(1, api.calls.count { it.path == "/api/v1/operations/op-01HZX4K8W9" })
    }

    @Test
    fun aFailedOperationDoesNotSkipTheFifthGroup() = runTest {
        val ids = (1..5).map { "g$it" }
        val posted = mutableListOf<String>()
        val routed = object : NativeApi by api {
            override fun call(method: String, path: String, body: String?, headers: Map<String, String>): NativeResponse {
                if (method != "POST") return api.call(method, path, body, headers)
                val id = Json.parseToJsonElement(checkNotNull(body)).jsonObject.getValue("target").jsonObject.getValue("group_id").toString().trim('"')
                posted += id
                val operation = HonkFixtures.body("operations/probe-complete").replace("op-01HZX4K8W9", id).replace("group-proxy", id)
                api.on("GET", "/api/v1/operations/$id", 200, if (id == "g1") FAILED.replace("op-01HZX4K8W9", id) else operation)
                return NativeResponse(202, HonkFixtures.body("probes/queued").replace("op-01HZX4K8W9", id))
            }
        }
        val error = runCatching { NativeProbes(routed).groups(ids.map { group(it, listOf("node-$it")) }) }.exceptionOrNull()
        assertEquals(ErrorCode.ProbeIncomplete, (error as? EngineException)?.code)
        assertEquals(ids, posted)
        assertEquals(5, api.calls.count { it.method == "GET" })
    }

    @Test
    fun aRefusedMemberListDoesNotSkipTheNextAndABusyHonkStopsTheNodes() = runTest {
        val lists = mutableListOf<Int>()
        val first = object : NativeApi by api {
            override fun call(method: String, path: String, body: String?, headers: Map<String, String>): NativeResponse =
                if (method == "POST" && "\"m1\"" in body.orEmpty().also { lists += Json.parseToJsonElement(it).jsonObject.getValue("members").jsonArray.size }) NativeResponse(404, HonkFixtures.body("errors/group-not-found")) else api.call(method, path, body, headers)
        }
        val source = groups("g1").single()
        val group = Group(source.id, source.name, source.icon, source.policy, (1..65).map { GroupMember("m$it", "member $it", MemberKind.Node) }, source.runtime, source.capabilities)
        assertEquals(ErrorCode.NotFound, (runCatching { NativeProbes(first).groups(listOf(group)) }.exceptionOrNull() as? EngineException)?.code)
        assertEquals("the list, its halves once, and the next", listOf(64, 32, 32, 1), lists)

        val nodes = (1..513).map { node("n$it") }
        api.on("POST", "/api/v1/probes", 503, HonkFixtures.body("errors/temporarily-unavailable"))
        api.calls.clear()
        val busy = runCatching { NativeProbes(api).groups(emptyList(), nodes) }.exceptionOrNull()
        assertEquals(ErrorCode.Busy, (busy as? EngineException)?.code)
        val posted = api.calls.filter { it.method == "POST" }.map { Json.parseToJsonElement(it.body!!).jsonObject.getValue("target").jsonObject.getValue("node_ids").jsonArray.size }
        assertEquals(listOf(128, 128, 128, 128), posted)
    }

    @Test
    fun fiveHundredNodesInFourteenGroupsAreEachTestedOncePerCheckUrl() = runTest {
        val ids = (1..500).map { "n$it" }
        val honk = Honk(busyOnce = true)
        val alike = (1..6).map { group("all$it", ids, "m-group") } + (1..7).map { group("some$it", ids.drop(it * 60).take(60)) }
        val apart = group("own", ids.take(70), checkUrl = "https://check.example")

        val results = NativeProbes(honk).groups(alike + apart, ids.map { node(it) })

        // 500 in lists of 64, the group with its own URL in two, and the one refused for a while.
        assertEquals(8 + 2 + 1, honk.posts)
        assertEquals(570, results.size)
        assertTrue("waited as long as honk said", testScheduler.currentTime in 41_000L until 41_500L)
        assertTrue(ids.all { ColdSamples.node(it) != null })
        for (group in alike) assertEquals(45.0, ColdSamples.group(group.id, "n500")?.latencyMs)
        assertNull("another URL's result", ColdSamples.group("own", "n500"))
        assertEquals(45.0, ColdSamples.group("own", "n70")?.latencyMs)
    }

    @Test
    fun aListThatRanOutOfTimeLeavesNoNodeWithoutAResult() = runTest {
        val ids = (1..64).map { "n$it" }
        val honk = Honk(silent = ids.take(35).toSet(), dualStack = true)

        NativeProbes(honk).groups(listOf(group("g", ids)))

        assertEquals("sixteen dual-stack silent nodes (32 rows) a time, then the rest", 3, honk.posts)
        assertEquals(ids.associateWith { if (it in honk.silent) HealthState.Unavailable else HealthState.Healthy }, ids.associateWith { ColdSamples.node(it)?.state })
    }

    @Test
    fun oneSilentNodeCostsNoSecondList() = runTest {
        val honk = Honk(silent = setOf("n3"))
        NativeProbes(honk).groups(listOf(group("g", (1..64).map { "n$it" })))
        assertEquals(1, honk.posts)
        assertEquals(HealthState.Unavailable, ColdSamples.node("n3")?.state)
    }

    @Test
    fun fifteenDualStackSilentNodesInSixtyFourFinishInOnePost() = runTest {
        val ids = (1..64).map { "n$it" }
        val silent = ids.take(15).toSet()
        val honk = Honk(silent = silent, dualStack = true)

        NativeProbes(honk).groups(listOf(group("g", ids)))

        assertEquals("30 dual-stack silent rows fit in AT_ONCE = 32 without retry", 1, honk.posts)
        assertEquals(ids.associateWith { if (it in silent) HealthState.Unavailable else HealthState.Healthy }, ids.associateWith { ColdSamples.node(it)?.state })
    }

    @Test
    fun twentyUngroupedNodesUseOneNodesBatchWithAttemptTimeout() = runTest {
        val ids = (1..20).map { "u$it" }
        val honk = Honk()

        val results = NativeProbes(honk).groups(emptyList(), ids.map { node(it) })

        assertEquals(1, honk.posts)
        assertEquals(20, results.size)
        val posted = Json.parseToJsonElement(honk.postedBodies.single()).jsonObject
        val target = posted.getValue("target").jsonObject
        assertEquals("nodes", target.getValue("type").jsonPrimitive.content)
        assertEquals(ids, target.getValue("node_ids").jsonArray.map { it.jsonPrimitive.content })
        assertEquals("5000", posted.getValue("attempt_timeout_ms").jsonPrimitive.content)
    }

    @Test
    fun requestTooLargeSurfacesErrorCode() = runTest {
        val payload = """{"error":{"code":"request_too_large","message":"too large","details":{"group_id":"g-big","group_name":"big","max_results":256}}}"""
        api.on("POST", "/api/v1/probes", 413, payload)
        val error = runCatching { NativeProbes(api).groups(listOf(group("big", listOf("n1")))) }.exceptionOrNull() as? EngineException
        assertEquals(ErrorCode.RequestTooLarge, error?.code)
    }

    @Test
    fun aListGoesAgainAtMostTwiceAndWhatIsLeftDidNotAnswer() = runTest {
        val ids = (1..64).map { "n$it" }
        val honk = Honk(silent = ids.toSet(), dualStack = true)
        NativeProbes(honk).groups(listOf(group("g", ids)))
        assertEquals(3, honk.posts)
        assertTrue(ids.all { ColdSamples.node(it)?.state == HealthState.Unavailable })
    }

    @Test
    fun aSmallListThatFailsIsTestedNodeByNode() = runTest {
        val honk = Honk(gone = "n2")
        val error = runCatching { NativeProbes(honk).groups(listOf(group("g", (1..10).map { "n$it" }))) }.exceptionOrNull()
        assertEquals(ErrorCode.NotFound, (error as? EngineException)?.code)
        assertEquals(11, honk.posts)
        assertEquals((1..10).map { "n$it" } - "n2", (1..10).map { "n$it" }.filter { ColdSamples.node(it) != null })
    }

    @Test
    fun aGroupShowsItsNodesNewestResultThoughAnotherGroupTestedIt() {
        val group = groups("g1").single()
        ColdSamples.recordGroup("g1", listOf(seen(HealthState.Healthy, 120.0, 1)))
        assertEquals(120, group.tcpLatencyMs())
        ColdSamples.recordNodes(listOf(seen(HealthState.Unavailable, null, 2)))
        assertNull(group.tcpLatencyMs())
    }

    @Test
    fun aRefusedProbeWaitsOneSecondAtLeast() = runTest {
        NativeProbes(Honk(busyOnce = true, retryAfter = 0)).groups(listOf(group("g", (1..150).map { "n$it" })))
        assertTrue(testScheduler.currentTime in 1_000L until 1_500L)
    }

    @Test
    fun aRateLimitedProbeFailsAfterSixRetries() = runTest {
        var posts = 0
        val limited = object : NativeApi by api {
            override fun call(method: String, path: String, body: String?, headers: Map<String, String>) =
                NativeResponse(429, "{}", retryAfterSeconds = 5).also { posts++ }
        }
        val error = runCatching { NativeProbes(limited).node("n-1") }.exceptionOrNull()
        assertEquals(ErrorCode.RateLimited, (error as? EngineException)?.code)
        assertEquals(7, posts)
    }

    @Test
    fun aGroupWithCustomCheckUrlIgnoresGlobalNodeColdSampleAndUnavailableHealth() {
        val custom = group("own", listOf("node-hk-01"), checkUrl = "https://check.example")
        ColdSamples.recordGroup("own", listOf(seen(HealthState.Healthy, 95.0, 1)))
        ColdSamples.recordNodes(listOf(seen(HealthState.Unavailable, null, 2)))
        assertEquals(95, custom.tcpLatencyMs())

        ColdSamples.clear()
        val withUnavailable = Group(
            custom.id,
            custom.name,
            custom.icon,
            custom.policy,
            custom.members,
            GroupRuntime(
                custom.runtime.selection,
                listOf(
                    GroupHealthObservation("node-hk-01", "node-hk-01", Transport.Tcp, HealthState.Unavailable, 15.0, "http_headers", "cold"),
                    GroupHealthObservation("node-hk-01", "node-hk-01", Transport.Tcp, HealthState.Healthy, 80.0, "http_headers", "cold"),
                ),
            ),
            custom.capabilities,
            config = custom.config,
        )
        assertEquals(80, withUnavailable.tcpLatencyMs())
    }

    @Test
    fun cancellingEndsATestThatWaitsForHonk() = runTest {
        var posts = 0
        val limited = object : NativeApi by api {
            override fun call(method: String, path: String, body: String?, headers: Map<String, String>) = NativeResponse(429, "{}", retryAfterSeconds = 40).also { posts++ }
        }
        val test = launch { NativeProbes(limited).groups(listOf(group("g1", listOf("a")), group("g2", listOf("b")))) }
        advanceTimeBy(45_000)
        assertEquals(4, posts)
        test.cancel()
        advanceUntilIdle()
        assertEquals(4, posts)
    }

    /**
     * honk's probes: [posts] counts them. It refuses a member group, the [gone] node and oversized lists, and the third
     * probe for [retryAfter] seconds when [busyOnce]; a [silent] node fills concurrency slots up to [atOnce].
     */
    private class Honk(
        val busyOnce: Boolean = false,
        val retryAfter: Long = 41,
        val silent: Set<String> = emptySet(),
        val gone: String? = null,
        val atOnce: Int = 32,
        val dualStack: Boolean = false,
    ) : NativeApi {
        var posts = 0
            private set
        val postedBodies = mutableListOf<String>()
        private val operations = mutableMapOf<String, String>()

        override fun call(method: String, path: String, body: String?, headers: Map<String, String>): NativeResponse {
            if (method == "GET") return NativeResponse(200, operations.getValue(path))
            posts++
            postedBodies += checkNotNull(body)
            if (busyOnce && posts == 3) return NativeResponse(429, """{"error":{"code":"rate_limited","message":"Request rate limit reached"}}""", retryAfterSeconds = retryAfter)
            val json = Json.parseToJsonElement(body).jsonObject
            val target = json.getValue("target").jsonObject
            val isNodes = target.getValue("type").jsonPrimitive.content == "nodes"
            val ids = (if (isNodes) target.getValue("node_ids") else json.getValue("members")).jsonArray.map { it.jsonPrimitive.content }
            if (ids.size > (if (isNodes) 128 else 64) || "m-group" in ids) return NativeResponse(413, HonkFixtures.body("errors/request-too-large"))
            if (gone in ids) return NativeResponse(404, HonkFixtures.body("errors/group-not-found"))
            operations["/api/v1/operations/op-$posts"] = """{"operation_id":"op-$posts","kind":"probe","status":"succeeded","result":{"results":${rowsFor(ids)}},"error":null}"""
            return NativeResponse(202, HonkFixtures.body("probes/queued").replace("op-01HZX4K8W9", "op-$posts"))
        }

        private fun rowsFor(ids: List<String>): List<String> {
            var running = 0
            val families = if (dualStack) listOf("ipv4", "ipv6") else listOf("ipv4")
            return ids.flatMap { id ->
                families.map { family ->
                    val late = running == atOnce || id in silent
                    if (late && running < atOnce) running++
                    """{"member_id":"$id","resolved_leaf_node_id":"$id","kind":"http","transport":"tcp","ip_version":"$family","state":"${if (late) "unknown" else "healthy"}","latency_ms":${if (late) null else 45},"error":${if (late) "\"deadline\"" else null},"observed_at":"2026-08-15T10:00:00Z"}"""
                }
            }
        }
    }

    private companion object {
        fun node(id: String, provider: String? = "inline") = Node(id, id, "trojan", subscriptionTag = null, providerId = provider, groupIds = emptyList(), health = emptyList())

        fun seen(state: HealthState, ms: Double?, minute: Int) =
            ProbeResultItem("node-hk-01", "node-hk-01", "http", Transport.Tcp, state, ms, "2026-08-15T10:0$minute:00Z", error = null)

        fun group(id: String, nodes: List<String>, inner: String? = null, checkUrl: String? = null): Group {
            val source = groups(id).single()
            val members = nodes.map { GroupMember(it, it, MemberKind.Node) } + listOfNotNull(inner).map { GroupMember(it, it, MemberKind.Group) }
            return Group(id, id, null, source.policy, members, source.runtime, source.capabilities, config = GroupExit(checkUrl = checkUrl))
        }

        fun groups(vararg ids: String): List<Group> {
            val source = nativeJson.decodeFromString(Group.serializer(), HonkFixtures.body("groups/group-proxy"))
            return ids.map { Group(it, source.name, source.icon, source.policy, source.members, source.runtime, source.capabilities) }
        }

        /** honk's error for a probe whose deadline passed before it measured (`native_api/probes.rs`, EXPIRED). */
        const val ERROR = """"error": {"code": "probe_deadline", "message": "Probe deadline expired before measurement.", "details": null}"""

        /** `operations/probe-complete` failed with [ERROR] before measuring: no result. */
        val FAILED = Json.parseToJsonElement(HonkFixtures.body("operations/probe-complete")).jsonObject.let { done ->
            JsonObject(done + mapOf("status" to JsonPrimitive("failed"), "result" to JsonNull, "error" to Json.parseToJsonElement(ERROR.substringAfter(": "))))
        }.toString()
    }
}
