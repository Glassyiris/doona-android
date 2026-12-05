package dev.doona.android.honk

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

// honk's catalog resources as its native API sends them (native_api_openapi.yaml, components/schemas): providers,
// nodes, groups and the operations that create, refresh or delete them. Names follow honk's schemas; fields the app
// reads nothing from are left out. Timestamps stay RFC 3339 text and 64-bit counters decimal text, as honk sends them.

@Serializable
internal class ProviderList(val providers: List<Provider>, @SerialName("next_cursor") val nextCursor: String?)

/**
 * [format] is the format of the last accepted subscription body (`clash`, `sing_box`, `sip008`, `uri` or `records`) and
 * [userAgent] the User-Agent its fetches send, listener secrets masked; both null for an inline provider.
 */
@Serializable
internal class Provider(
    val id: String,
    val name: String,
    val kind: ProviderKind,
    @SerialName("url_redacted") val urlRedacted: String?,
    @SerialName("node_count") val nodeCount: Int,
    @SerialName("updated_at") val updatedAt: String?,
    @SerialName("expires_at") val expiresAt: String?,
    val traffic: ProviderTraffic?,
    val status: ProviderStatus,
    @SerialName("last_error") val lastError: SafeError?,
    val download: ProviderDownload? = null,
    val format: String? = null,
    @SerialName("user_agent") val userAgent: String? = null,
)

/**
 * The route a subscription's fetches take: `routing`, `group` (the group [groupId]) or `direct`; null for file and
 * inline providers.
 */
@Serializable
internal class ProviderDownload(val route: String, @SerialName("group_id") val groupId: String? = null)

@Serializable
internal enum class ProviderKind {
    @SerialName("subscription")
    Subscription,

    @SerialName("file")
    File,

    @SerialName("inline")
    Inline,
}

@Serializable
internal enum class ProviderStatus {
    @SerialName("ok")
    Ok,

    @SerialName("stale")
    Stale,

    @SerialName("error")
    Error,
}

/** Each figure is null when the subscription's `subscription-userinfo` header left it out. */
@Serializable
internal class ProviderTraffic(
    @SerialName("upload_bytes") val uploadBytes: String?,
    @SerialName("download_bytes") val downloadBytes: String?,
    @SerialName("total_bytes") val totalBytes: String?,
)

/** [details] is free-form; a failed fetch names its `stage` there. */
@Serializable
internal class SafeError(val code: String, val message: String, val details: JsonObject? = null)

@Serializable
internal class NodeList(val nodes: List<Node>, @SerialName("next_cursor") val nextCursor: String?)

/**
 * Built-ins have no [providerId]; configured nodes use the inline provider. [server], [port] and [tls] are the configured
 * endpoint, null for built-ins and chains; [hops] are a chain's node names from entry to exit, null for any other node.
 */
@Serializable
internal class Node(
    val id: String,
    val name: String,
    val protocol: String?,
    @SerialName("stream_transport") val streamTransport: String? = null,
    @SerialName("subscription_tag") val subscriptionTag: String?,
    @SerialName("provider_id") val providerId: String? = null,
    @SerialName("group_ids") val groupIds: List<String>,
    val health: List<HealthObservation>,
    val server: String? = null,
    val port: Int? = null,
    val tls: Boolean? = null,
    val hops: List<String>? = null,
) {
    /** The probe the pages show: the latest over TCP, else the latest over any network. */
    val latestProbe: HealthObservation? get() = health.maxWithOrNull(compareBy({ it.transport == Transport.Tcp }, { epochMs(it.observedAt) }))
}

@Serializable
internal class HealthObservation(
    val transport: Transport,
    val state: HealthState,
    @SerialName("latency_ms") val latencyMs: Double?,
    /** The average of the last ten probes; null until there are ten. */
    @SerialName("avg10_ms") val avg10Ms: Double? = null,
    @SerialName("observed_at") val observedAt: String,
    val error: String?,
)

@Serializable
internal enum class Transport {
    @SerialName("tcp")
    Tcp,

    @SerialName("udp")
    Udp,
}

@Serializable
internal enum class HealthState {
    @SerialName("healthy")
    Healthy,

    @SerialName("unavailable")
    Unavailable,

    @SerialName("unknown")
    Unknown,
}

/** One entry of `GET /groups`; [exit] is the name of the group's configured exit node. */
@Serializable
internal class GroupSummary(val id: String, val name: String, val exit: String? = null)

/** Group ids last as long as the honk process: never store them. */
@Serializable
internal class Group(
    val id: String,
    val name: String,
    val icon: String?,
    val policy: GroupPolicy,
    val members: List<GroupMember>,
    val runtime: GroupRuntime,
    val capabilities: GroupCapabilities,
)

/** [native] is the policy as the configuration writes it, such as `min_moving_avg`. */
@Serializable
internal class GroupPolicy(val kind: PolicyKind, val native: String)

@Serializable
internal enum class PolicyKind {
    @SerialName("selector")
    Selector,

    @SerialName("urltest")
    UrlTest,

    @SerialName("loadbalance")
    LoadBalance,

    @SerialName("fallback")
    Fallback,

    @SerialName("random")
    Random,

    @SerialName("score")
    Score,

    @SerialName("fixed")
    Fixed,
}

/** [coverage] is set for the members of a Score group only. */
@Serializable
internal class GroupMember(val id: String, val name: String, val kind: MemberKind, val coverage: MemberCoverage? = null)

/**
 * A Score member's evidence: [state] is `evaluated`, `pending`, `unevaluated` or `excluded`; [question] is `none`,
 * `availability`, `response`, `qualification` or `recovery`.
 */
@Serializable
internal class MemberCoverage(val state: String, val usable: Boolean, val question: String)

@Serializable
internal enum class MemberKind {
    @SerialName("node")
    Node,

    @SerialName("group")
    Group,
}

/** [score] is set for a Score group only. */
@Serializable
internal class GroupRuntime(val selection: GroupSelections, val health: List<GroupHealthObservation>, val score: GroupScore? = null)

/** A Score group's trials summed over TCP and UDP, and how many of its candidate leaves it has verified. */
@Serializable
internal class GroupScore(
    @SerialName("connections_started") val connectionsStarted: String,
    @SerialName("trials_succeeded") val trialsSucceeded: String,
    @SerialName("trials_failed") val trialsFailed: String,
    @SerialName("trials_cancelled") val trialsCancelled: String,
    val coverage: ScoreCoverage,
)

@Serializable
internal class ScoreCoverage(val candidates: Long, val evaluated: Long, val unevaluated: Long, val pending: Long)

/** The member each network uses now; null before the group has chosen one. */
@Serializable
internal class GroupSelections(val tcp: GroupSelection?, val udp: GroupSelection?)

/** [source] is `runtime` for the group's own choice and `override` for a pin. */
@Serializable
internal class GroupSelection(
    @SerialName("member_id") val memberId: String,
    @SerialName("resolved_leaf_node_id") val resolvedLeafNodeId: String? = null,
    val source: String,
) {
    /** Whether a pin chose the member. */
    val pinned: Boolean get() = source == "override"
}

@Serializable
internal class GroupHealthObservation(
    @SerialName("member_id") val memberId: String,
    /** The node the member resolved to when honk measured it. */
    @SerialName("resolved_leaf_node_id") val leafNodeId: String? = null,
    val transport: Transport,
    val state: HealthState,
    @SerialName("latency_ms") val latencyMs: Double?,
)

/** [mutableConfig] names the fields `PATCH /groups/{id}/config` can write, such as `name`, `member_ids` and `exit`. */
@Serializable
internal class GroupCapabilities(
    @SerialName("can_select") val canSelect: Boolean,
    @SerialName("can_override") val canOverride: Boolean,
    @SerialName("mutable_config") val mutableConfig: List<String> = emptyList(),
)

/** The network a selection applies to: [Both] chooses for TCP and UDP at once. */
@Serializable
internal enum class SelectionNetwork {
    @SerialName("tcp")
    Tcp,

    @SerialName("udp")
    Udp,

    @SerialName("both")
    Both,
}

/** honk's answer to a change it runs in the background: poll [href] for the [Operation]. */
@Serializable
internal class OperationAccepted(@SerialName("operation_id") val operationId: String, val href: String)

/** An operation as `GET /operations/{id}` reports it; [result] is the created or refreshed resource. */
@Serializable
internal class Operation<T>(val status: OperationStatus, val result: T? = null, val error: SafeError? = null)

@Serializable
internal enum class OperationStatus {
    @SerialName("queued")
    Queued,

    @SerialName("running")
    Running,

    @SerialName("succeeded")
    Succeeded,

    @SerialName("failed")
    Failed,
}

/** A probe's [results]: one per member, transport and IP version honk measured. */
@Serializable
internal class ProbeResult(val results: List<ProbeResultItem>)

/** One measurement of a probe, by the member probed, the node it ended on and its [kind] (`http`, `tcp_connect`, `dns`). */
@Serializable
internal class ProbeResultItem(
    @SerialName("member_id") val memberId: String,
    @SerialName("resolved_leaf_node_id") val leafNodeId: String?,
    val kind: String,
    val transport: Transport,
    val state: HealthState,
    @SerialName("latency_ms") val latencyMs: Double?,
    @SerialName("observed_at") val observedAt: String,
    val error: String?,
) {
    fun observation() = HealthObservation(transport, state, latencyMs, observedAt = observedAt, error = error)
}

@Serializable
internal class DeleteCount(val deleted: Int)

/** `GET /x-honk/nodes/{id}/share-link`: the node as a share URI, credentials included. */
@Serializable
internal class NodeShareLink(val link: String)

/** `PATCH /x-honk/providers/{id}`: the provider, whose id can change, and whether its nodes were cleared. */
@Serializable
internal class ProviderEdit(val provider: Provider, @SerialName("nodes_cleared") val nodesCleared: Boolean)
