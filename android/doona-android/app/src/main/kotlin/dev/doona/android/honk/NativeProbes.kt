package dev.doona.android.honk

import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.random.Random

internal fun Group.nodeIds(): List<String> = members.filter { it.kind == MemberKind.Node }.map { it.id }

/** honk's probes through its native API. Blocking: run on `Dispatchers.IO`. */
internal class NativeProbes(private val api: NativeApi) {
    /**
     * Tests the nodes of each of [groups], then batches ungrouped user nodes of [nodes] (`target.type = "nodes"`,
     * up to [MAX_BATCH_NODES] per call), by HTTP over TCP, from cold, and waits until every admitted probe ends.
     * Groups with one check URL measure a node alike, so one of them tests it for all. Targets go four at a time
     * (honk runs at most four probe jobs).
     */
    suspend fun groups(groups: Collection<Group>, nodes: List<Node> = emptyList(), ids: (Group) -> List<String> = { it.nodeIds() }): List<ProbeResultItem> {
        val results = mutableListOf<ProbeResultItem>()
        val keep = { items: List<ProbeResultItem> -> synchronized(results) { results += items } }
        val groupTests = groups.groupBy { it.config?.checkUrl }.values.flatMap { alike ->
            val taken = mutableSetOf<String>()
            alike.sortedByDescending { ids(it).size }.mapNotNull { group ->
                val tested = ids(group).filter(taken::add)
                if (tested.isEmpty()) null else suspend { probeGroup(group, tested, alike, keep) }
            }
        }
        val grouped = groups.flatMapTo(mutableSetOf(), ids)
        val ungroupedIds = nodes.filter { it.providerId != null && it.id !in grouped }.map { it.id }.distinct()
        val nodeTests = ungroupedIds.chunked(MAX_BATCH_NODES).map { batch -> suspend { probeNodes(batch, keep) } }
        var failure: EngineException? = null
        for (batch in groupTests.chunked(4) + nodeTests.chunked(4)) {
            val errors = coroutineScope { batch.map { async { it() } }.awaitAll() }
            if (failure == null) failure = errors.firstOrNull { it != null }
            val busy = errors.firstOrNull { it?.code == ErrorCode.Busy }
            if (busy != null) throw failure ?: busy
        }
        failure?.let { throw it }
        return results
    }

    private suspend fun probeGroup(group: Group, ids: List<String>, alike: List<Group>, keep: (List<ProbeResultItem>) -> Unit): EngineException? =
        probeSplit(ids, MAX_MEMBERS) { batch ->
            probeBatch(batch, { groupBody(group.id, it) }, { measured ->
                alike.forEach { ColdSamples.recordGroup(it.id, measured) }
                ColdSamples.recordNodes(measured)
            }, keep)
        }

    private suspend fun probeNodes(ids: List<String>, keep: (List<ProbeResultItem>) -> Unit): EngineException? =
        probeSplit(ids, MAX_BATCH_NODES) { batch ->
            probeBatch(batch, ::nodesBody, ColdSamples::recordNodes, keep)
        }

    private suspend fun probeSplit(ids: List<String>, limit: Int, run: suspend (List<String>) -> EngineException?): EngineException? =
        eachList(ids.chunked(limit)) { list ->
            val failed = run(list)
            if (failed == null || failed.code in UNSPLIT || list.size == 1) return@eachList failed
            eachList(list.chunked(if (list.size <= TESTED_ALONE) 1 else (list.size + 1) / 2), run)
        }

    private suspend fun eachList(lists: List<List<String>>, test: suspend (List<String>) -> EngineException?): EngineException? {
        var failed: EngineException? = null
        for (list in lists) {
            val error = test(list)
            if (error?.code == ErrorCode.Busy) return error
            failed = failed ?: error
        }
        return failed
    }

    /**
     * Probes [ids] as one list, retrying deadline-skipped rows up to [TRIES] times.
     */
    private suspend fun probeBatch(
        ids: List<String>,
        makeBody: (List<String>) -> String,
        record: (List<ProbeResultItem>) -> Unit,
        keep: (List<ProbeResultItem>) -> Unit,
    ): EngineException? = attempt {
        var members = ids
        for (left in TRIES - 1 downTo 0) {
            val items = probe(makeBody(members)).unanswered(if (left > 0) AT_ONCE else Int.MAX_VALUE)
            val unmeasured = items.groupBy { it.memberId }
                .filterValues { rows -> rows.all { it.state == HealthState.Unknown } && rows.any { it.error == DEADLINE } }
                .keys
            val measured = items.filter { it.memberId !in unmeasured }
            record(measured)
            keep(measured)
            members = unmeasured.toList()
            if (members.isEmpty()) break
        }
    }

    /**
     * These results with the first [running] checks that ran out of time as nodes that did not answer: honk starts a
     * list's checks in the order of its rows, so the later ones never ran.
     */
    private fun List<ProbeResultItem>.unanswered(running: Int): List<ProbeResultItem> {
        var late = 0
        return map { if (it.error == DEADLINE && late++ < running) it.copy(state = HealthState.Unavailable) else it }
    }

    private suspend fun attempt(call: suspend () -> Unit): EngineException? = try {
        call()
        null
    } catch (error: EngineException) {
        error
    }

    /** Tests node [nodeId] the same way and waits until its probe ends, for its results; a probe honk could not run fails with its error. */
    suspend fun node(nodeId: String): List<ProbeResultItem> {
        val body = probeBody {
            put("type", "node")
            put("node_id", nodeId)
        }
        return probe(body).unanswered(AT_ONCE).also(ColdSamples::recordNodes)
    }

    /**
     * The public address node [nodeId]'s traffic leaves by, over IPv4 or else IPv6 (`POST /x-honk/exit-ip`): honk asks a
     * fixed Cloudflare server through the node, for 8 seconds at most, and changes no health or selection.
     */
    fun nodeExitIp(nodeId: String): HonkExitIp = exitIp {
        put("type", "node")
        put("node_id", nodeId)
    }

    /** [nodeExitIp] of the node group [groupId] goes through now. */
    fun groupExitIp(groupId: String): HonkExitIp = exitIp {
        put("type", "group")
        put("group_id", groupId)
    }

    private fun exitIp(target: JsonObjectBuilder.() -> Unit): HonkExitIp {
        val body = buildJsonObject {
            putJsonObject("target", target)
            put("ip_version", "auto")
        }.toString()
        return api.read("POST", "/api/v1/x-honk/exit-ip", HonkExitIp.serializer(), body)
    }

    /** Runs one probe; on 429 (180/min embedded host limit), waits at least 1 s + jitter, up to [MAX_RATE_LIMIT_RETRIES] retries. */
    private suspend fun probe(body: String): List<ProbeResultItem> = ColdSamples.withActiveProbe {
        var response = api.call("POST", PROBES, body)
        var retries = 0
        while (response.status == 429) {
            if (retries++ >= MAX_RATE_LIMIT_RETRIES) throw EngineException(ErrorCode.RateLimited)
            delay(response.retryAfterSeconds.coerceAtLeast(MIN_RATE_LIMIT_WAIT_SECS) * 1_000L + Random.nextLong(0L, RATE_LIMIT_JITTER_MS))
            response = api.call("POST", PROBES, body)
        }
        val accepted = nativeJson.decodeFromString(OperationAccepted.serializer(), response.expectOk("POST", PROBES))
        val operation = api.finished(accepted.href)
        if (operation.status == OperationStatus.Failed) {
            throw EngineException(
                when (operation.error?.code) {
                    "probe_cancelled", "probe_deadline", "engine_unavailable", "probe_interrupted", "probe_cleanup_failed" -> ErrorCode.ProbeIncomplete
                    else -> operation.error?.errorCode() ?: ErrorCode.Internal
                },
            )
        }
        operation.result?.let { nativeJson.decodeFromJsonElement(ProbeResult.serializer(), it).results }.orEmpty()
    }

    private fun probeBody(extra: JsonObjectBuilder.() -> Unit = {}, target: JsonObjectBuilder.() -> Unit): String = buildJsonObject {
        putJsonObject("target", target)
        put("kind", "http")
        putJsonArray("transport") { add("tcp") }
        put("ip_version", "any")
        extra()
        put("warmth", "cold")
        put("attempt_timeout_ms", ATTEMPT_TIMEOUT_MS)
    }.toString()

    private fun groupBody(groupId: String, members: List<String>) = probeBody(
        extra = { putJsonArray("members") { members.forEach { add(it) } } },
    ) {
        put("type", "group")
        put("group_id", groupId)
    }

    private fun nodesBody(nodeIds: List<String>) = probeBody {
        put("type", "nodes")
        putJsonArray("node_ids") { nodeIds.forEach { add(it) } }
    }

    private companion object {
        const val PROBES = "/api/v1/probes"

        /** honk's limit on one group member list. */
        const val MAX_MEMBERS = 64

        /** honk's batch nodes cap: 128 dual-stack nodes = 256 MAX_RESULTS. */
        const val MAX_BATCH_NODES = 128

        /** The checks honk runs together (`URLTEST_MAX_CONCURRENT = 32`). */
        const val AT_ONCE = 32

        const val ATTEMPT_TIMEOUT_MS = 5_000

        const val TRIES = 3

        /** The largest list that, when it fails, goes again one node at a time rather than in halves. */
        const val TESTED_ALONE = 10

        /** The failures of a list that smaller lists would not avoid. */
        val UNSPLIT = setOf(ErrorCode.Busy, ErrorCode.ProbeIncomplete)

        /** honk's error for a check whose job deadline ended, or never reached. */
        const val DEADLINE = "deadline"

        const val MIN_RATE_LIMIT_WAIT_SECS = 1L
        const val MAX_RATE_LIMIT_RETRIES = 6
        const val RATE_LIMIT_JITTER_MS = 500L
    }
}
