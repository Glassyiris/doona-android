package dev.doona.android.feature.stats

import dev.doona.android.feature.activity.HonkProfile
import dev.doona.android.feature.activity.readHonkProfile
import dev.doona.android.feature.model.RvSplit
import dev.doona.android.feature.model.rvUsageDays
import dev.doona.android.honk.ActivityHonkFixtures
import dev.doona.android.honk.ActivityHonkFixtures.scoring
import dev.doona.android.honk.FakeHonk
import dev.doona.android.honk.Group
import dev.doona.android.honk.HonkFixtures
import dev.doona.android.honk.HonkUsage
import dev.doona.android.honk.HonkUsageBucket
import dev.doona.android.honk.NativeCatalog
import dev.doona.android.honk.NativeRouting
import dev.doona.android.honk.OutboundKind
import dev.doona.android.honk.OutboundTraffic
import dev.doona.android.honk.nativeJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** 統計's mapping over the RV sample as honk serves it ([ActivityHonkFixtures.sample]); the sample's now is Sunday 10:24 UTC. */
class StatsMappingTest {
    private val profile = profile(ActivityHonkFixtures.sample())

    private fun profile(honk: FakeHonk) = readHonkProfile(NativeCatalog(honk), NativeRouting(honk))

    private fun input(
        profile: HonkProfile? = this.profile,
        zone: ZoneId = ZoneOffset.UTC,
        range: RvStatsRange = RvStatsRange.Today,
        subscriptionId: String? = null,
        firstDay: DayOfWeek = DayOfWeek.MONDAY,
        outbounds: List<OutboundTraffic>? = null,
        usage: HonkUsage? = null,
    ) = StatsInput(profile, SAMPLE_NOW, zone, range, subscriptionId, firstDay, outbounds, usage)

    @Test
    fun `the sample's providers, nodes and main node, without daily data`() {
        val state = rvStatsState(input())
        assertEquals(listOf("Harbor Cloud", "Lantern Net"), state.subscriptions.map { it.name })
        assertTrue(state.subscriptions.all { it.totalBytes?.signum() == 1 })
        assertEquals(48, state.nodes.size)
        assertEquals("n-0001938f00000000", state.selectedId)
        assertNull(state.today)
        assertNull(state.yesterdaySoFar)
        assertNull(state.split)
        assertNull(state.score)
        assertNull(state.period)
    }

    @Test
    fun `the split is direct against every group and node since honk started, without block`() {
        val outbounds = listOf(
            OutboundTraffic("direct", OutboundKind.Builtin, up = ULong.MAX_VALUE, down = ULong.MAX_VALUE),
            OutboundTraffic("block", OutboundKind.Builtin, up = 0u, down = 500u),
            OutboundTraffic("Streaming", OutboundKind.Group, up = ULong.MAX_VALUE, down = 250u),
            OutboundTraffic("Taipei 04", OutboundKind.Node, up = 0u, down = ULong.MAX_VALUE - 250u),
        )
        val both = "36893488147419103230".toBigInteger()
        val split = checkNotNull(rvStatsState(input(outbounds = outbounds)).split)
        assertEquals(RvSplit(proxyBytes = both, directBytes = both), split)
        assertEquals(0.5f, split.proxyShare, 0f)
        // Nothing carried yet: the card's empty state.
        assertNull(rvStatsState(input(outbounds = listOf(OutboundTraffic("direct", OutboundKind.Builtin, 0u, 0u)))).split)
    }

    @Test
    fun `the time of day is local, so a half-hour zone moves the running total's end`() {
        val state = rvStatsState(input(zone = ZoneId.of("Asia/Kolkata")))
        // 10:24 UTC is 15:54 in Kolkata (UTC+05:30): hour 15, 54 minutes in, not 24.
        assertEquals(15.9f, state.nowHour, 1e-4f)
    }

    @Test
    fun `honk's hours go wholly to the local date and hour they start in`() {
        fun usage(vararg starts: String) = HonkUsage(starts.map { HonkUsageBucket(it, null, uploadBytes = "1", downloadBytes = "10") })
        // Berlin falls back at 03:00 CEST on 2026-10-25: 00:00Z and 01:00Z both start at 02:00 local, and add up.
        val berlin = rvUsageDays(usage("2026-10-24T21:00:00.000Z", "2026-10-24T22:00:00.000Z", "2026-10-25T00:00:00.000Z", "2026-10-25T01:00:00.000Z"), ZoneId.of("Europe/Berlin"))
        assertEquals(10L, berlin.getValue(LocalDate.parse("2026-10-24")).down[23])
        val fallBack = berlin.getValue(LocalDate.parse("2026-10-25"))
        assertEquals(listOf(10L, 0L, 20L, 0L), fallBack.down.take(4))
        assertEquals(2L, fallBack.up[2])
        assertNull(fallBack.connections)
        // Kolkata is UTC+05:30: 18:00Z starts at 23:30 and stays whole on the 21st; 04:00Z is the 22nd's 09:30, hour 9.
        val kolkata = rvUsageDays(usage("2026-11-21T18:00:00.000Z", "2026-11-22T04:00:00.000Z"), ZoneId.of("Asia/Kolkata"))
        assertEquals(10L, kolkata.getValue(LocalDate.parse("2026-11-21")).down[23])
        val today = rvStatsState(input(zone = ZoneId.of("Asia/Kolkata"), usage = usage("2026-11-21T18:00:00.000Z", "2026-11-22T04:00:00.000Z"))).today!!
        assertEquals("midnight to 15:54, the 22nd's 09:30 hour alone", List(16) { if (it == 9) 10L else 0L }, today.down)
    }

    @Test
    fun `before the first read there are no nodes, no subscriptions and no main node`() {
        val state = rvStatsState(input(profile = null))
        assertTrue(state.nodes.isEmpty())
        assertTrue(state.subscriptions.isEmpty())
        assertNull(state.selectedId)
    }

    @Test
    fun `a profile with no main group lists its nodes and selects none`() {
        val state = rvStatsState(input(profile = profile.run { HonkProfile(providers, nodes, groups, mainGroup = null, ruleCount) }))
        assertEquals(48, state.nodes.size)
        assertNull(state.selectedId)
    }

    @Test
    fun `a Score group's card reads what it chose per network, and honk's counters`() {
        val score = rvStatsState(input(profile = profile(ActivityHonkFixtures.sample().scoring()))).score!!
        assertEquals(listOf(1284L, 96L, 7L), listOf(score.starts, score.trialsOk, score.trialsFailed))
        val group = score.groups.single()
        assertEquals("HK", group.name)
        assertEquals("n-0001938f00000000", group.tcp.selectedId)
        assertEquals("n-0001938e00000000", group.udp.selectedId)
        assertNull(group.tcp.settled)
        assertEquals(6, group.tcp.candidates)
        assertEquals(48, group.members.size)
    }

    @Test
    fun `the Score totals sum over the Score groups, and a count that is no Long leaves its total unknown`() {
        val body = HonkFixtures.body("groups/score")
        val big = body.replace("\"trials_failed\": \"7\"", "\"trials_failed\": \"18446744073709551615\"")
        val groups = listOf(body, big).map { nativeJson.decodeFromString(Group.serializer(), it) }
        val score = rvStatsState(input(profile = HonkProfile(emptyList(), emptyList(), groups, null, 0))).score!!
        assertEquals(listOf(2568L, 192L, null), listOf(score.starts, score.trialsOk, score.trialsFailed))
    }

    @Test
    fun `a week from Monday is a day each up to today, with nothing to compare`() {
        val period = rvStatsState(input(range = RvStatsRange.Week)).period!!
        assertEquals(DAYS_PER_WEEK, period.slots)
        assertNull(period.days)
        assertEquals(6 + DAY_GONE, period.now, 1e-4f)
        assertNull(period.before)
    }

    @Test
    fun `a week from Sunday on a Sunday is today alone`() {
        val period = rvStatsState(input(range = RvStatsRange.Week, firstDay = DayOfWeek.SUNDAY)).period!!
        assertEquals(DAY_GONE, period.now, 1e-4f)
    }

    @Test
    fun `a month runs from the 1st over the month's days`() {
        val period = rvStatsState(input(range = RvStatsRange.Month)).period!!
        assertEquals(30, period.slots)
        assertNull(period.days)
        assertNull(period.before)
    }

    @Test
    fun `a picked subscription narrows the quota and the nodes to that provider's`() {
        val all = rvStatsState(input())
        val state = rvStatsState(input(subscriptionId = "s2"))
        assertEquals("s2", state.subscriptionId)
        assertEquals(listOf("s2"), state.shownSubscriptions.map { it.id })
        assertEquals(16, state.shownNodes.size)
        assertTrue(state.shownNodes.all { it.subscriptionId == "s2" })
        assertEquals(all.nodes, state.nodes)
    }

    @Test
    fun `a subscription deleted since it was picked leaves the chip at all of them`() {
        val state = rvStatsState(input(subscriptionId = "gone"))
        assertNull(state.subscriptionId)
        assertEquals(state.subscriptions, state.shownSubscriptions)
    }

    private companion object {
        /** The share of the sample's day gone at 10:24. */
        const val DAY_GONE = (10 * 60 + 24) / (24 * 60f)
    }
}
