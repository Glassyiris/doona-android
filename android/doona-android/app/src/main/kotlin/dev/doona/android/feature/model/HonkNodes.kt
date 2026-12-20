package dev.doona.android.feature.model

import dev.doona.android.honk.ColdSamples
import dev.doona.android.honk.HealthObservation
import dev.doona.android.honk.HealthState
import dev.doona.android.honk.Node
import dev.doona.android.honk.ProbeResultItem
import dev.doona.android.honk.ProbeStability
import dev.doona.android.honk.Provider
import dev.doona.android.honk.Transport
import dev.doona.android.honk.epochMs
import dev.doona.android.honk.timed
import kotlin.math.roundToInt

/**
 * honk's [node] as the pages show it. honk's list reports each node's last probe, not a series, so the history is that one
 * result: its latency, a timeout for a node honk found unavailable, none before a probe. A built-in (no provider) and a
 * chain (its hops) have no share link. Its trend is the probe's latency less
 * the average of its last ten that the same observation gives (owner, q-latency-trend 2026-11-26); none before ten, and
 * none for [tested], which carries no average. [providers] names the subscription
 * by id; a node added by its link ([isInline]) is 組態內. A page that has just tested the node passes that test's result as
 * [tested], which stands for the last probe. [inGroups], by node, stands in for a stability of fewer
 * rounds.
 */
internal fun rvNode(node: Node, providers: Map<String, Provider>, places: NodePlaces, tested: HealthObservation? = null, inGroups: Map<String, ProbeStability> = emptyMap()): RvNode {
    val placed = places.of(node.name)
    val inline = node.isInline()
    val probe = tested ?: node.latestProbe
    // honk-gap:node-history
    val history = when (probe?.state) {
        HealthState.Healthy -> listOfNotNull(probe.latencyMs?.roundToInt())
        HealthState.Unavailable -> listOf(null)
        HealthState.Unknown, null -> emptyList()
    }
    val trend = probe?.takeIf { it.state == HealthState.Healthy }?.let { p -> p.latencyMs?.let { ms -> p.avg10Ms?.let { (ms - it).roundToInt() } } }
    return RvNode(
        id = node.id,
        name = node.name,
        short = placed.short,
        place = placed.place,
        city = placed.city,
        protocol = node.protocol?.let(::protocolName).orEmpty(),
        host = node.server,
        port = node.port,
        transport = node.streamTransport?.let(::transportName).orEmpty(),
        tls = node.tls,
        subscription = if (inline) "" else providers[node.providerId]?.name.orEmpty(),
        subscriptionId = if (inline) RV_INLINE else node.providerId,
        history = history,
        shareable = node.providerId != null && node.hops == null,
        trendMs = trend,
        hops = node.hops,
        stability = listOfNotNull(node.stability, inGroups[node.id]).maxByOrNull { it.attempts },
    )
}

/**
 * [node] as its own page shows it: the last [DETAIL_TESTS] successes honk's [detail] keeps for the check the pages time,
 * oldest first, with their times. honk keeps no failures there, so [node]'s last probe ([testedAt]) follows them when it
 * is newer, a timeout included. With no such sample, or no [detail], [node] and [testedAt] stand as they are.
 */
internal fun rvNodeDetail(node: RvNode, testedAt: List<Long>, detail: Node?): Pair<RvNode, List<Long>> {
    val samples = detail?.health.orEmpty()
        .filter { timed(it.measurement, it.warmth) && it.history.isNotEmpty() }
        .maxWithOrNull(compareBy({ it.transport == Transport.Tcp }, { epochMs(it.observedAt) }))
        ?.history ?: return node to testedAt
    val newer = testedAt.lastOrNull()?.takeIf { it > epochMs(samples.last().observedAt) }
    var history: List<Int?> = samples.map { it.latencyMs.roundToInt() }
    var times = samples.map { epochMs(it.observedAt) }
    if (newer != null) {
        history = history + node.latencyMs
        times = times + newer
    }
    return node.copy(history = history.takeLast(DETAIL_TESTS), trendMs = null) to times.takeLast(DETAIL_TESTS)
}

private const val DETAIL_TESTS = 10

/**
 * A test's results by node: each node's own HTTP measurement over TCP, where the member probed is the node itself. A
 * result through a member group measures that group's path and stays out, so a node never shows another path's latency.
 * Where honk measured a node more than once (each IP version, or as a member of two groups), its healthy, fastest one.
 */
internal fun List<ProbeResultItem>.byNode(): Map<String, HealthObservation> =
    ColdSamples.best(filter { it.memberId == it.leafNodeId })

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
