package dev.doona.android.feature.model

import dev.doona.android.designsystem.rv.RvPlace
import dev.doona.android.honk.Group
import dev.doona.android.honk.HealthObservation
import dev.doona.android.honk.HealthState
import dev.doona.android.honk.HonkFixtures
import dev.doona.android.honk.Node
import dev.doona.android.honk.NodeList
import dev.doona.android.honk.ProbeResultItem
import dev.doona.android.honk.ProbeStability
import dev.doona.android.honk.Provider
import dev.doona.android.honk.Transport
import dev.doona.android.honk.memberStability
import dev.doona.android.honk.nativeJson
import org.junit.Assert.assertEquals
import org.junit.Test

class HonkNodesTest {
    @Test
    fun aNodeOfHonksInlineProviderIsAddedByItsLink() {
        val providers = listOf(provider("inline", "inline", "inline"), provider("s1", "Harbor Cloud", "subscription")).associateBy { it.id }

        val inline = rvNode(node("inline"), providers, NOWHERE)
        val harbor = rvNode(node("s1"), providers, NOWHERE)
        val none = rvNode(node(null), providers, NOWHERE)

        assertEquals(true, inline.inline)
        assertEquals(false, none.inline)
        assertEquals("s1" to "Harbor Cloud", harbor.subscriptionId to harbor.subscription)
    }

    @Test
    fun aChainKeepsItsHopsAndNoEndpointAndHasNoShareLink() {
        val (hk, chain) = nativeJson.decodeFromString(NodeList.serializer(), HonkFixtures.body("nodes/chain")).nodes.map { rvNode(it, emptyMap(), NOWHERE) }
        assertEquals(listOf("example.com", 443, true, null, true), listOf(hk.host, hk.port, hk.tls, hk.hops, hk.shareable))
        assertEquals(listOf(null, null, null, listOf("hk-01", "jp-01"), false), listOf(chain.host, chain.port, chain.tls, chain.hops, chain.shareable))
    }

    @Test
    fun latestTcpProbeUsesTheInstantRatherThanTheArrayOrderOrLocalTime() {
        fun sample(time: String, ms: Int, transport: String) = """{"transport":"$transport","warmth":"cold","state":"healthy","latency_ms":$ms,"observed_at":"$time","error":null}"""
        val observations = listOf(sample("2026-11-22T08:00:00+03:00", 10, "tcp"), sample("2026-11-22T06:00:00Z", 20, "tcp"), sample("2026-11-22T07:00:00Z", 30, "udp"))
        assertEquals(20, rvNode(node("inline", observations.joinToString()), emptyMap(), NOWHERE).latencyMs)
    }

    @Test
    fun aNodeShowsItsColdEndToEndCheckNotHonksLaterTcpConnectOrWarmCheck() {
        fun sample(time: String, state: String, ms: Int?, measurement: String, warmth: String = "cold") =
            """{"transport":"tcp","warmth":"$warmth","state":"$state","latency_ms":$ms,"observed_at":"$time","error":null,"measurement":"$measurement"}"""
        val http = sample("2026-11-22T06:00:00Z", "healthy", 180, "http_headers")
        val connected = sample("2026-11-22T07:00:00Z", "healthy", 12, "tcp_connect")
        val refused = sample("2026-11-22T07:00:00Z", "unavailable", null, "tcp_connect")
        val warm = sample("2026-11-22T07:00:00Z", "healthy", 10, "http_headers", "unknown")

        assertEquals(listOf(180), rvNode(node("inline", "$http,$connected,$warm"), emptyMap(), NOWHERE).history)
        assertEquals(emptyList<Int?>(), rvNode(node("inline", warm), emptyMap(), NOWHERE).history)
        assertEquals(emptyList<Int?>(), rvNode(node("inline", connected), emptyMap(), NOWHERE).history)
        assertEquals(listOf(null), rvNode(node("inline", refused), emptyMap(), NOWHERE).history)
    }

    /** IPv6 checks that all fail do not make a node that answers over IPv4 unsteady. */
    @Test
    fun aNodesStabilityIsHonksOverTcpWhereItAnswersMore() {
        fun sample(transport: String, stability: String?) = """{"transport":"$transport","state":"healthy","latency_ms":20,"observed_at":"2026-11-22T06:00:00Z","error":null${stability?.let { ""","stability":$it""" }.orEmpty()}}"""
        val udp = sample("udp", """{"window":10,"attempts":10,"successes":10,"jitter_ms":1}""")
        val v4 = sample("tcp", """{"window":10,"attempts":10,"successes":9,"jitter_ms":4.5}""")
        val v6 = sample("tcp", """{"window":10,"attempts":10,"successes":0,"jitter_ms":null}""")

        assertEquals(ProbeStability(10, 9, 4.5), rvNode(node("inline", "$udp,$v4,$v6"), emptyMap(), NOWHERE).stability)
        assertEquals(ProbeStability(10, 10, 1.0), rvNode(node("inline", udp), emptyMap(), NOWHERE).stability)
        assertEquals(null, rvNode(node("inline", sample("tcp", null)), emptyMap(), NOWHERE).stability)
    }

    /** honk keeps the rounds of a group's test on its member. */
    @Test
    fun aNodeWithNoRoundsOfItsOwnIsAsSteadyAsItsGroupsMember() {
        fun sample(attempts: Int) = """{"member_id":"n-1","resolved_leaf_node_id":"n-1","transport":"tcp","state":"healthy","latency_ms":20,"stability":{"attempts":$attempts,"successes":${attempts - 1},"jitter_ms":2}}"""
        fun group(attempts: Int) = nativeJson.decodeFromString(
            Group.serializer(),
            """{"id":"g$attempts","name":"g","icon":null,"policy":{"kind":"selector","native":"select"},"members":[],"runtime":{"selection":{"tcp":null,"udp":null},"health":[${sample(attempts)}]},"capabilities":{"can_select":true,"can_override":true}}""",
        )
        val inGroups = listOf(group(2), group(5)).memberStability()

        assertEquals(mapOf("n-1" to ProbeStability(5, 4, 2.0)), inGroups)
        assertEquals(5, rvNode(node("inline"), emptyMap(), NOWHERE, inGroups = mapOf(node("inline").id to inGroups.getValue("n-1"))).stability?.attempts)
    }

    @Test
    fun aNodeIsAsSteadyAsTheMoreRoundsSay() {
        val own = node("inline", """{"transport":"tcp","state":"healthy","latency_ms":20,"observed_at":"2026-11-22T06:00:00Z","error":null,"stability":{"attempts":3,"successes":3,"jitter_ms":1}}""")
        fun shown(inGroup: Int) = rvNode(own, emptyMap(), NOWHERE, inGroups = mapOf(own.id to ProbeStability(inGroup, 1, 2.0))).stability?.attempts

        assertEquals(10 to 3, shown(10) to shown(1))
    }

    @Test
    fun theTrendIsTheLatencyLessTheAverageOfTen() {
        val faster = rvNode(probed("healthy", 45.0, 51.4), emptyMap(), NOWHERE)
        val young = rvNode(probed("healthy", 45.0, null), emptyMap(), NOWHERE)
        val down = rvNode(probed("unavailable", null, 51.4), emptyMap(), NOWHERE)

        assertEquals(45 to -6, faster.latencyMs to faster.changeMs)
        assertEquals(45 to null, young.latencyMs to young.changeMs)
        assertEquals(null, down.changeMs)
        assertEquals(null, faster.withTest(40).trendMs)
        val tested = HealthObservation(Transport.Tcp, HealthState.Healthy, 30.0, observedAt = "2026-08-15T11:00:00Z", error = null)
        assertEquals("a test carries no average of ten, so no trend", 30 to null, rvNode(probed("healthy", 45.0, 51.4), emptyMap(), NOWHERE, tested).let { it.latencyMs to it.changeMs })
    }

    @Test
    fun aTestShowsEachNodesOwnMeasurementNotAGroupPathEndingOnIt() {
        fun item(member: String, leaf: String, ms: Int, family: String = "ipv4", kind: String = "http") = nativeJson.decodeFromString(
            ProbeResultItem.serializer(),
            """{"member_id":"$member","resolved_leaf_node_id":"$leaf","kind":"$kind","purpose":"data","transport":"tcp","ip_version":"$family",""" +
                """"warmth":"cold","state":"healthy","latency_ms":$ms,"health_updated":true,"error":null,"observed_at":"2026-08-15T10:00:00Z"}""",
        )
        val results = listOf(item("n-1", "n-1", 40), item("n-1", "n-1", 35, "ipv6"), item("g-JP", "n-1", 12), item("g-JP", "n-2", 20), item("n-3", "n-3", 9, kind = "dns"))
        assertEquals(mapOf("n-1" to 35.0), results.byNode().mapValues { it.value.latencyMs })
    }

    @Test
    fun byNodePrefersMeasuredHealthyOverNullLatencyAndUnknown() {
        val results = listOf(
            ProbeResultItem("n-1", "n-1", "http", Transport.Tcp, HealthState.Healthy, null, "2026-08-15T10:00:00Z", error = null),
            ProbeResultItem("n-1", "n-1", "http", Transport.Tcp, HealthState.Healthy, 42.0, "2026-08-15T10:00:00Z", error = null),
            ProbeResultItem("n-1", "n-1", "http", Transport.Tcp, HealthState.Unknown, null, "2026-08-15T10:00:00Z", error = null),
            ProbeResultItem("n-2", "n-2", "http", Transport.Tcp, HealthState.Unknown, null, "2026-08-15T10:00:00Z", error = null),
        )
        val picked = results.byNode()
        assertEquals(setOf("n-1"), picked.keys)
        assertEquals(42.0, picked.getValue("n-1").latencyMs)
        assertEquals(HealthState.Healthy, picked.getValue("n-1").state)
    }

    private fun node(providerId: String?, health: String = "") = nativeJson.decodeFromString(
        Node.serializer(),
        """{"id":"n1","name":"hk-03","protocol":"trojan","subscription_tag":null,"provider_id":${providerId?.let { "\"$it\"" }},"group_ids":[],"health":[$health]}""",
    )

    private fun probed(state: String, latency: Double?, avg10: Double?) = node(
        null,
        """{"transport":"tcp","warmth":"cold","state":"$state","latency_ms":$latency,"moving_avg_ms":null,"avg10_ms":$avg10,""" +
            """"observed_at":"2026-08-15T10:00:00Z","error":null}""",
    )

    private fun provider(id: String, name: String, kind: String) = nativeJson.decodeFromString(
        Provider.serializer(),
        """{"id":"$id","name":"$name","kind":"$kind","url_redacted":null,"node_count":1,"updated_at":null,"expires_at":null,""" +
            """"traffic":null,"status":"ok","last_error":null}""",
    )

    private companion object {
        val NOWHERE = NodePlaces { NodePlace(RvPlace.Other, null, it) }
    }
}
