package dev.doona.android.feature.model

import dev.doona.android.honk.HealthObservation
import dev.doona.android.honk.HealthState
import dev.doona.android.honk.Node
import dev.doona.android.honk.ProbeResultItem
import dev.doona.android.honk.Provider
import kotlin.math.roundToInt

/**
 * honk's [node] as the pages show it. honk reports each node's last probe, not a series, so the history is that one
 * result: its latency, a timeout for a node honk found unavailable, none before a probe. honk's nodes carry no server,
 * port or TLS, so the node reads as not [RvNode.described] and has no share link. Its trend is the probe's latency less
 * the average of its last ten (owner, q-latency-trend 2026-11-26); none before ten. [providers] names the subscription
 * by id; a node added by its link ([isInline]) is 組態內. A page that has just tested the node passes that test's result as
 * [tested], which stands for the last probe.
 */
internal fun rvNode(node: Node, providers: Map<String, Provider>, places: NodePlaces, tested: HealthObservation? = null): RvNode {
    val placed = places.of(node.name)
    val inline = node.isInline()
    val probe = tested ?: node.latestProbe
    // honk-gap:node-history
    val history = when (probe?.state) {
        HealthState.Healthy -> listOfNotNull(probe.latencyMs?.roundToInt())
        HealthState.Unavailable -> listOf(null)
        HealthState.Unknown, null -> emptyList()
    }
    val trend = probe?.takeIf { it.state == HealthState.Healthy }?.let { p -> p.latencyMs?.let { ms -> node.latestProbe?.avg10Ms?.let { (ms - it).roundToInt() } } }
    return RvNode(
        id = node.id,
        name = node.name,
        short = placed.short,
        place = placed.place,
        city = placed.city,
        protocol = node.protocol?.let(::protocolName).orEmpty(),
        // honk-gap:node-host
        host = "",
        port = 0,
        transport = node.streamTransport?.let(::transportName).orEmpty(),
        tls = false,
        subscription = if (inline) "" else providers[node.providerId]?.name.orEmpty(),
        subscriptionId = if (inline) RV_INLINE else node.providerId,
        history = history,
        // honk-gap:node-share
        shareable = false,
        trendMs = trend,
    )
}

/** A test's results by the node each ended on; where honk measured a node more than once, its healthy measurement. */
internal fun List<ProbeResultItem>.byLeaf(): Map<String, HealthObservation> =
    groupBy { it.leafNodeId ?: it.memberId }.mapValues { (_, items) -> items.minWith(compareBy({ it.state != HealthState.Healthy }, { it.latencyMs })).observation() }

/** Whether [this] was written into the configuration (組態內): honk's inline provider. A built-in has no provider. */
internal fun Node.isInline(): Boolean = providerId == "inline"

/** A transport as the pages name it (gRPC, WebSocket), from honk's lower-case id; an id not listed is shown as sent. */
internal fun transportName(id: String): String = TRANSPORTS[id] ?: id

private val TRANSPORTS = mapOf(
    "tcp" to "TCP",
    "ws" to "WebSocket",
    "grpc" to "gRPC",
    "h2" to "HTTP/2",
    "http" to "HTTP",
    "quic" to "QUIC",
    "httpupgrade" to "HTTPUpgrade",
    "xhttp" to "XHTTP",
)
