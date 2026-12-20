package dev.doona.android.feature.diagnostics

import dev.doona.android.R
import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import dev.doona.android.engine.InstalledApp
import dev.doona.android.engine.InstalledApps
import dev.doona.android.feature.model.RvLabel
import dev.doona.android.feature.policies.isFallbackRule
import dev.doona.android.honk.HonkRevisions
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeCatalog
import dev.doona.android.honk.NativeRuntime
import dev.doona.android.honk.capabilities
import dev.doona.android.honk.epochMs
import dev.doona.android.honk.expect
import dev.doona.android.honk.expectOk
import dev.doona.android.honk.nativeJson
import dev.doona.android.honk.read
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.net.URLEncoder

// One read per honk route the diagnostic pages show (crates/honk-core/tests/fixtures/native_api_openapi.yaml). Blocking:
// run them on Dispatchers.IO. A missing field stays null and the page shows 「—」.

/** `GET /flows`: honk's flows, newest first, with the coverage honk reports. */
internal fun NativeApi.flows(): RvFlows {
    val (last, flows) = paginate(FLOWS, FlowsDto.serializer(), FlowsDto::flows, FlowsDto::nextCursor)
    val names = nodeNames()
    return RvFlows(flows.map { it.toFlow(names = names) }, flowMap(flows, names), last.coverage.map { (scope, value) -> RvCoverage(RvLabel.Text(scope), coverageLabel(value)) })
}

private fun <P, T> NativeApi.paginate(basePath: String, serializer: DeserializationStrategy<P>, items: (P) -> List<T>, nextCursor: (P) -> String?): Pair<P, List<T>> {
    var page = read("GET", basePath, serializer)
    val all = buildList {
        addAll(items(page))
        while (true) {
            page = read("GET", "$basePath&cursor=" + encode(nextCursor(page) ?: break), serializer)
            addAll(items(page))
        }
    }
    return page to all
}

private const val FLOWS = "/api/v1/flows?limit=1000&detail=full"

private const val SETTINGS = "/api/v1/runtime/settings"

/** `GET /runtime/settings`: the flow recorder's mode (`recording.flows.mode`), null when honk does not list it. */
internal fun NativeApi.flowRecording(): RvLabel? = read("GET", SETTINGS, SettingsDto.serializer()).recording?.flows?.mode?.let {
    token(it, "auto" to R.string.rv_diag_automatic, "on" to R.string.ui_on, "off" to R.string.ui_off)
}

/** `GET /flows/{id}`: one flow with its trace, and its app when [apps] knows the one that owns it. */
internal fun NativeApi.flow(id: String, apps: InstalledApps): RvFlow {
    val dto = read("GET", "/api/v1/flows/$id", FlowDto.serializer())
    return dto.toFlow(dto.input?.uid?.let(apps::owner), nodeNames())
}

/** honk's node names by id, which a flow's chain holds; empty when honk does not list its nodes. */
private fun NativeApi.nodeNames(): Map<String, String> = runCatching { NativeCatalog(this).nodes().associate { it.id to it.name } }.getOrDefault(emptyMap())

/** `GET /flows/{id}`: its target and port as 連線 titles the flow; null when honk gives no target. */
internal fun NativeApi.flowTarget(id: String): String? {
    val flow = read("GET", "/api/v1/flows/$id", FlowDto.serializer()).toFlow()
    return flow.target?.plus(flow.port?.let { ":$it" }.orEmpty())
}

/** `POST /dns/query?detail=full` (honk sends answers only in full detail) for [domain] in [RV_DNS_TYPES], [bypass] skipping the cache. */
internal fun NativeApi.dnsQuery(domain: String, bypass: Boolean): List<RvDnsResult> {
    val body = buildJsonObject {
        put("domain", domain)
        put("type", buildJsonArray { RV_DNS_TYPES.forEach { add(JsonPrimitive(it)) } })
        put("cache_mode", if (bypass) "bypass" else "normal")
    }
    return read("POST", "/api/v1/dns/query?detail=full", DnsQueryDto.serializer(), Json.encodeToString(JsonObject.serializer(), body)).results.map { r ->
        RvDnsResult(r.question.name, r.type, r.status, r.cached, r.upstream, RvLabel.Text(r.route.source), r.route.rule, r.elapsedMs, r.answers.map { it.toAnswer(r.question.name) })
    }
}

/**
 * `GET /dns/log`: a page of completed queries after [cursor]. A successful read renews automatic recording for 60
 * seconds after honk takes the snapshot. An expired cursor (410) is [ErrorCode.NotFound].
 */
internal fun NativeApi.dnsLog(cursor: String? = null): RvDnsLogPage {
    val path = "/api/v1/dns/log?limit=200" + cursor?.let { "&cursor=" + encode(it) }.orEmpty()
    val reply = call("GET", path, null)
    if (cursor != null && reply.status == 410) throw EngineException(ErrorCode.NotFound)
    val dto = nativeJson.decodeFromString(DnsLogDto.serializer(), reply.expectOk("GET", path))
    return RvDnsLogPage(dto.records.map(DnsRecordDto::toRecord), dto.total, dto.nextCursor, ids = dto.records.map { it.id })
}

/**
 * DNS 統計's records, for its latencies and rankings: up to [pages] pages of `GET /dns/log` from the newest, as one page
 * whose [RvDnsLogPage.retained] says how many honk keeps.
 */
internal fun NativeApi.dnsLogPages(pages: Int): RvDnsLogPage {
    var page = dnsLog()
    if (pages == 1 || page.next == null) return page
    val records = page.records.toMutableList()
    val ids = page.ids.toMutableList()
    repeat(pages - 1) {
        page = dnsLog(page.next ?: return@repeat)
        records += page.records
        ids += page.ids
    }
    return RvDnsLogPage(records, page.retained, page.next, ids)
}

/** [dnsLogPages], and when they hold nothing whether honk records queries at all ([RvDnsLogPage.unrecorded]). */
internal fun NativeApi.dnsLogHead(pages: Int = 1): RvDnsLogPage {
    val page = try {
        dnsLogPages(pages)
    } catch (failure: EngineException) {
        if (failure.code != ErrorCode.Unsupported) throw failure
        return RvDnsLogPage(emptyList(), 0, null, emptyList(), unrecorded = true)
    }
    if (page.records.isNotEmpty()) return page
    // The first read may be empty even when it just started the recorder.
    val active = runCatching { read("GET", SETTINGS, SettingsDto.serializer()).recording?.dnsLog?.active }.getOrNull()
    return RvDnsLogPage(page.records, page.retained, page.next, page.ids, unrecorded = active == false)
}

/** Refresh from the head through the oldest loaded record, even when new records shift the page boundaries. */
internal fun NativeApi.refreshDnsLog(held: List<RvDnsLogPage>?): List<RvDnsLogPage> {
    val head = dnsLogHead()
    if (held == null || held.size == 1 || head.next == null) return listOf(head)
    val oldest = held.asReversed().firstNotNullOf { it.ids.lastOrNull() }
    return buildList {
        var page = head
        add(page)
        while (oldest !in page.ids) {
            page = dnsLog(page.next ?: break)
            add(page)
        }
    }
}

/** `GET /dns/cache`: every entry, expired ones marked against [now], and the cache's usage. */
internal fun NativeApi.dnsCache(now: Long = System.currentTimeMillis()): RvDnsCache {
    val (last, entries) = paginate(CACHE, DnsCacheDto.serializer(), DnsCacheDto::entries, DnsCacheDto::nextCursor)
    val read = entries.map {
        val expires = epochMs(it.expiresAt)
        RvDnsCacheEntry(it.domain, it.type, it.status, expires, it.staleUntil?.let(::epochMs), expired = expires <= now)
    }
    return RvDnsCache(read, last.usage())
}

private const val CACHE = "/api/v1/dns/cache?limit=1000&include_expired=true"

/** DNS 統計's counters. */
internal fun NativeApi.dnsTotals(): RvDnsTotals {
    val stats = NativeRuntime(this).dnsStats()
    fun sum(vararg names: String) = names.sumOf { stats.counters.getValue(it) }
    return RvDnsTotals(
        epochMs(stats.counterSince),
        cached = sum("cache_hit", "cache_stale"),
        missed = sum("cache_miss"),
        answered = sum("outcome_positive", "outcome_nodata"),
        nxdomain = sum("outcome_nxdomain"),
        failed = sum("outcome_servfail", "outcome_rejected", "outcome_error"),
    )
}

/** The cache's usage alone, from a page of one entry: honk puts the same usage on every page. */
internal fun NativeApi.dnsCacheUsage(): RvDnsCacheUsage? = read("GET", "/api/v1/dns/cache?limit=1", DnsCacheDto.serializer()).usage()

/** `POST /dns/cache/flush`: empties the whole cache. */
internal fun NativeApi.flushDnsCache() {
    expect("POST", "/api/v1/dns/cache/flush", "{}")
}

/**
 * 總覽: `GET /runtime`, `/version`, `/runtime/memory`, `/datapath`, `/capabilities` and `/x-honk/config/revisions`, whose active
 * revision is the configuration's number (the runtime names it by a key); a failed memory or revisions read leaves its
 * rows 「—」.
 */
internal fun NativeApi.overview(): RvOverview {
    val rt = read("GET", "/api/v1/runtime", RuntimeDto.serializer())
    val version = read("GET", "/api/v1/version", VersionDto.serializer())
    val memory = runCatching { read("GET", "/api/v1/runtime/memory", MemoryDto.serializer()) }.getOrNull()
    val datapath = runCatching { read("GET", "/api/v1/datapath", DatapathDetailDto.serializer()) }.getOrNull()?.honk
    val active = runCatching { read("GET", "/api/v1/x-honk/config/revisions", HonkRevisions.serializer()).active }.getOrNull()
    val caps = capabilities()
    val metrics = (caps.resources["runtime_memory"] as? JsonObject)?.get("metrics") as? JsonArray
    val traffic = rt.traffic
    val cgroup = memory?.cgroup
    return RvOverview(
        state = token(rt.lifecycle.state, "running" to R.string.rv_diag_running),
        engine = "${version.engine.name} ${version.engine.version}",
        configRevision = active,
        uptimeS = rt.lifecycle.uptimeSeconds?.toLongOrNull(),
        cpuPercent = rt.process?.cpuPercent,
        reloadAtMs = rt.lastReload?.finishedAt?.let(::epochMs),
        reloadOk = rt.lastReload?.let { it.status == "succeeded" },
        profile = if ("full_transparency" in caps.profiles) RvLabel.Res(R.string.rv_diag_full_observability) else caps.profiles.firstOrNull()?.let(RvLabel::Text),
        api = RvApiVersion(version.api.name, version.api.major, version.api.status),
        build = version.build?.revision,
        target = version.build?.target,
        instance = rt.instanceId,
        startedAtMs = rt.lifecycle.startedAt?.let(::epochMs),
        activatedAtMs = rt.generation.activatedAt?.let(::epochMs),
        tcp = traffic.connections.tcp,
        udp = traffic.connections.udp,
        total = traffic.connections.total,
        up = traffic.bytes.upload?.toLongOrNull(),
        down = traffic.bytes.download?.toLongOrNull(),
        rateWindow = traffic.rates?.windowSeconds?.let { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() },
        counterSinceMs = traffic.counterSince?.let(::epochMs),
        scope = token(traffic.scope, "visible" to R.string.rv_diag_visible_traffic),
        rss = memory?.process?.rssBytes?.toLongOrNull(),
        cgroupUsed = cgroup?.currentBytes?.toLongOrNull(),
        cgroupLimit = cgroup?.limitBytes?.toLongOrNull(),
        cgroupLimitRead = metrics.orEmpty().any { (it as? JsonPrimitive)?.contentOrNull == "cgroup.limit_bytes" },
        cgroupScope = cgroup?.let { token(it.scope, "service" to R.string.rv_diag_this_service) },
        high = cgroup?.events?.high?.toLongOrNull(),
        oom = cgroup?.events?.oom?.toLongOrNull(),
        oomKill = cgroup?.events?.oomKill?.toLongOrNull(),
        datapathKind = token(rt.datapath.kind, "userspace" to R.string.rv_diag_userspace),
        datapathState = RvLabel.Text(rt.datapath.state),
        visibility = coverageLabel(rt.datapath.visibility),
        preAcceptCapacityDrops = datapath?.tcpAdmission?.preAcceptCapacityDrops.toCount(),
        postAcceptBudgetAborts = datapath?.tcpAdmission?.postAcceptBudgetAborts.toCount(),
        tunWritePressureDrops = datapath?.tunWritePressureDrops.toCount(),
        features = caps.resources.flatMap { (name, value) ->
            // honk's own resources come as one object of them under `x-honk`.
            if (name == "x-honk") (value as? JsonObject).orEmpty().map { (sub, v) -> "$name/$sub" to v } else listOf(name to value)
        }.map { (name, value) -> RvLabel.Text(name) to ((value as? JsonObject)?.get("available") as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() },
    )
}

/** What `GET /flows` gives 流量記錄: the flows, their map and honk's coverage. */
internal class RvFlows(val flows: List<RvFlow>, val map: RvFlowMap, val coverage: List<RvCoverage>)

/** A page of `GET /dns/log`: its records, how many honk keeps, the cursor of the next page (null at the end), and [unrecorded]: honk records nothing. */
internal class RvDnsLogPage(val records: List<RvDnsLogRecord>, val retained: Int, val next: String?, val ids: List<String>, val unrecorded: Boolean = false)

/** What `GET /dns/cache` gives: the entries and the usage (null when honk reports none). */
internal class RvDnsCache(val entries: List<RvDnsCacheEntry>, val usage: RvDnsCacheUsage?)

/** honk's [value] in doona's word when [known] names it, else as honk writes it. */
private fun token(value: String, vararg known: Pair<String, Int>): RvLabel = known.firstOrNull { it.first == value }?.let { RvLabel.Res(it.second) } ?: RvLabel.Text(value)

private fun coverageLabel(value: String) = token(value, "partial" to R.string.rv_diag_partial_2)

private fun encode(s: String): String = URLEncoder.encode(s, "UTF-8")

/** The flow map: each rule, client, outbound and node with the flows through it, busiest first. */
private fun flowMap(flows: List<FlowDto>, names: Map<String, String>): RvFlowMap {
    fun tiles(key: (FlowDto) -> String?, line: (List<FlowDto>) -> String?, code: Boolean = false) = flows.groupBy(key).mapNotNull { (k, fs) ->
        k?.let { RvMapTile(RvLabel.Text(it), line(fs)?.let(RvLabel::Text), fs.size, code = code) }
    }.sortedByDescending { it.flows }
    fun to(fs: List<FlowDto>) = fs.mapNotNull { it.outbound }.distinct().joinToString(" / ").ifEmpty { null }?.let { "→ $it" }
    return RvFlowMap(
        rules = tiles({ it.rule }, ::to, code = true).map { it.fallbackNamed() },
        devices = tiles({ it.input?.src?.let(::host) }, ::to),
        outbounds = tiles({ it.outbound }, { fs -> fs.mapNotNull { it.node(names) }.distinct().joinToString(" / ").ifEmpty { null } }),
        nodes = tiles({ it.node(names) }, { fs -> fs.mapNotNull { it.outbound }.distinct().joinToString(" / ").let { "← $it" } }),
    )
}

/** The fallback's tile in the rule pages' words, not honk's `fallback: outbound`. */
private fun RvMapTile.fallbackNamed(): RvMapTile =
    if ((title as? RvLabel.Text)?.text?.let(::isFallbackRule) == true) RvMapTile(RvLabel.Res(R.string.rv_policy_rest), line, flows) else this

/** The address of `host:port` or `[v6]:port`. */
private fun host(address: String) = address.substringBeforeLast(':').removeSurrounding("[", "]")

@Serializable
private class FlowsDto(val flows: List<FlowDto>, val coverage: Map<String, String> = emptyMap(), @SerialName("next_cursor") val nextCursor: String? = null)

@Serializable
private class FlowDto(
    val id: String,
    val revision: Int = 1,
    val network: String,
    val state: String,
    val pname: String? = null,
    @SerialName("connection_id") val connectionId: String? = null,
    val outbound: String? = null,
    val chain: List<String> = emptyList(),
    @SerialName("rule_expression") val rule: String? = null,
    @SerialName("rule_source") val ruleSource: String? = null,
    @SerialName("started_at") val startedAt: String? = null,
    @SerialName("trace_status") val traceStatus: String? = null,
    val input: FlowInputDto? = null,
    val trace: FlowTraceDto? = null,
) {
    /** The node the group picked, by name: the chain's end (a node id) when honk lists it and it is not the outbound itself. */
    fun node(names: Map<String, String>): String? = chain.lastOrNull()?.let(names::get)?.takeIf { it != outbound }

    fun toFlow(owner: InstalledApp? = null, names: Map<String, String> = emptyMap()): RvFlow {
        val dst = input?.dst
        return RvFlow(
            id = id,
            target = input?.domain ?: dst?.let(::host),
            port = dst?.substringAfterLast(':')?.toIntOrNull(),
            app = owner?.label ?: pname ?: "",
            packageName = owner?.packageName ?: pname ?: "",
            udp = network == "udp",
            rule = rule,
            out = outbound?.let { RvFlowOut(RvLabel.Text(it), node(names)) },
            state = RvFlowState.entries.firstOrNull { it.name.equals(state, ignoreCase = true) } ?: RvFlowState.Unknown,
            startedAtEpochMs = startedAt?.let(::epochMs),
            recomputed = ruleSource == "recomputed",
            complete = (trace?.status ?: traceStatus) == "complete",
            revision = revision,
            missing = trace?.missing.orEmpty().map(RvLabel::Text),
            connectionId = connectionId,
            steps = trace?.steps.orEmpty().map { step(it, names) },
            rest = rule?.let(::isFallbackRule) == true,
        )
    }
}

/** A trace step: its stage, time and elapsed microseconds, and the fields of its `data` as honk names them. */
private fun step(o: JsonObject, names: Map<String, String>): RvFlowStep {
    fun text(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull
    val facts = (o["data"] as? JsonObject).orEmpty().map { (k, v) ->
        val value = (v as? JsonPrimitive)?.content ?: v.toString()
        RvFact(RvLabel.Text(k), if (isFallbackRule(value)) RvLabel.Res(R.string.rv_policy_rest) else RvLabel.Text(names[value] ?: value))
    }
    return RvFlowStep(RvLabel.Text(text("stage").orEmpty()), text("observed_at")?.let(::epochMs), text("elapsed_us")?.toLongOrNull(), facts)
}

@Serializable
private class FlowInputDto(val src: String? = null, val dst: String? = null, val domain: String? = null, val uid: Long? = null)

@Serializable
private class FlowTraceDto(val status: String? = null, val missing: List<String> = emptyList(), val steps: List<JsonObject> = emptyList())

@Serializable
private class DnsQuestionDto(val name: String, val type: String)

@Serializable
private class DnsRouteDto(val source: String, val rule: String? = null)

@Serializable
private class DnsAnswerDto(val name: String, val type: String, val ttl: Long, val data: String) {
    fun toAnswer(asked: String) = RvDnsAnswer(name.takeUnless { it.equals(asked, ignoreCase = true) }, type, ttl, data)
}

@Serializable
private class DnsQueryDto(val results: List<DnsResultDto>)

@Serializable
private class DnsResultDto(
    val type: String,
    val cached: Boolean,
    val upstream: String? = null,
    val route: DnsRouteDto,
    val status: String,
    @SerialName("elapsed_ms") val elapsedMs: Int,
    val question: DnsQuestionDto,
    val answers: List<DnsAnswerDto> = emptyList(),
)

@Serializable
private class DnsLogDto(val total: Int, val records: List<DnsRecordDto>, @SerialName("next_cursor") val nextCursor: String? = null)

@Serializable
private class DnsRecordDto(
    val id: String,
    @SerialName("observed_at") val observedAt: String,
    val src: String? = null,
    val question: DnsQuestionDto,
    val status: String,
    val cached: Boolean,
    val upstream: String? = null,
    val route: DnsRouteDto,
    @SerialName("elapsed_ms") val elapsedMs: Int,
    val answers: List<DnsAnswerDto> = emptyList(),
) {
    fun toRecord() = RvDnsLogRecord(
        question.name, question.type, src, status, cached, upstream, RvLabel.Text(route.source), route.rule, elapsedMs, epochMs(observedAt),
        answers.map { it.toAnswer(question.name) },
    )
}

@Serializable
private class DnsCacheDto(
    val coverage: DnsCoverageDto,
    val entries: List<DnsCacheEntryDto>,
    val usage: DnsUsageDto? = null,
    @SerialName("next_cursor") val nextCursor: String? = null,
) {
    fun usage() = usage?.let { RvDnsCacheUsage(it.entries.toLong(), it.capacity?.toLongOrNull(), coverage.positive, coverage.negative, coverage.persistent) }
}

@Serializable
private class DnsCoverageDto(val positive: Boolean, val negative: Boolean, val persistent: Boolean)

@Serializable
private class DnsCacheEntryDto(
    val domain: String,
    val type: String,
    val status: String,
    @SerialName("expires_at") val expiresAt: String,
    @SerialName("stale_until") val staleUntil: String? = null,
)

@Serializable
private class DnsUsageDto(val entries: String, @SerialName("entry_capacity") val capacity: String? = null)

@Serializable
private class RuntimeDto(
    @SerialName("instance_id") val instanceId: String? = null,
    val lifecycle: LifecycleDto,
    val generation: GenerationDto,
    val datapath: DatapathDto,
    val traffic: TrafficDto,
    val process: ProcessDto? = null,
    @SerialName("last_reload") val lastReload: ReloadDto? = null,
)

@Serializable
private class LifecycleDto(val state: String, @SerialName("started_at") val startedAt: String? = null, @SerialName("uptime_seconds") val uptimeSeconds: String? = null)

@Serializable
private class GenerationDto(@SerialName("activated_at") val activatedAt: String? = null)

@Serializable
private class DatapathDto(val kind: String, val state: String, val visibility: String)

@Serializable
private class TrafficDto(
    val scope: String,
    @SerialName("counter_since") val counterSince: String? = null,
    val connections: ConnectionsDto,
    val bytes: BytesDto,
    val rates: RatesDto? = null,
)

@Serializable
private class ConnectionsDto(val tcp: Long? = null, val udp: Long? = null, val total: Long? = null)

@Serializable
private class BytesDto(val upload: String? = null, val download: String? = null)

@Serializable
private class RatesDto(@SerialName("window_seconds") val windowSeconds: Double? = null)

@Serializable
private class ProcessDto(@SerialName("cpu_percent") val cpuPercent: Double? = null)

@Serializable
private class ReloadDto(val status: String, @SerialName("finished_at") val finishedAt: String? = null)

@Serializable
private class VersionDto(val api: ApiDto, val engine: EngineDto, val build: BuildDto? = null)

@Serializable
private class ApiDto(val name: String, val major: Int, val status: String)

@Serializable
private class EngineDto(val name: String, val version: String)

@Serializable
private class BuildDto(val revision: String? = null, val target: String? = null)

@Serializable
private class MemoryDto(val process: MemoryProcessDto? = null, val cgroup: CgroupDto? = null)

@Serializable
private class MemoryProcessDto(@SerialName("rss_bytes") val rssBytes: String? = null)

@Serializable
private class CgroupDto(
    val scope: String,
    @SerialName("current_bytes") val currentBytes: String? = null,
    @SerialName("limit_bytes") val limitBytes: String? = null,
    val events: CgroupEventsDto? = null,
)

@Serializable
private class CgroupEventsDto(val high: String? = null, val oom: String? = null, @SerialName("oom_kill") val oomKill: String? = null)

@Serializable
private class SettingsDto(val recording: RecordingDto? = null)

@Serializable
private class RecordingDto(val flows: RecorderDto? = null, @SerialName("dns_log") val dnsLog: RecorderDto? = null)

@Serializable
private class RecorderDto(val mode: String, val active: Boolean? = null)

@Serializable
private class DatapathDetailDto(@SerialName("x-honk") val honk: DatapathExtensionDto? = null)

@Serializable
private class DatapathExtensionDto(
    @SerialName("tcp_admission") val tcpAdmission: TcpAdmissionDto? = null,
    @SerialName("tun_write_pressure_drops") val tunWritePressureDrops: String? = null,
)

@Serializable
private class TcpAdmissionDto(
    @SerialName("pre_accept_capacity_drops") val preAcceptCapacityDrops: String? = null,
    @SerialName("post_accept_budget_aborts") val postAcceptBudgetAborts: String? = null,
)

private fun String?.toCount(): Long? = this?.toULongOrNull()?.coerceAtMost(Long.MAX_VALUE.toULong())?.toLong()
