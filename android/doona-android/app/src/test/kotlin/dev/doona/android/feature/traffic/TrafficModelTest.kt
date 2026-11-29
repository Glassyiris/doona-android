package dev.doona.android.feature.traffic

import dev.doona.android.honk.RuntimeTraffic
import dev.doona.android.honk.TrafficHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** [trafficChart], [trafficSession] and [trafficState]: 流量詳情 from honk's traffic and its samples. */
class TrafficModelTest {
    /** [count] one-second samples ending at [END], down `from, from+1, …`, up ten times that. */
    private fun history(count: Int) = TrafficHistory(
        observedAt = END,
        sampledAt = List(count) { END - (count - 1 - it) * 1_000L },
        up = List(count) { it.toULong() * 10u },
        down = List(count) { it.toULong() },
    )

    private val traffic = RuntimeTraffic(sinceEpochMs = END - 100_000, upRate = 7u, downRate = 42u, upTotal = 1_000u, downTotal = 5_000u)

    @Test
    fun theLiveMinuteIsTheLastSixtySamples() {
        val chart = trafficChart(RV_TRAFFIC_LIVE, history(600))!!
        assertEquals((540..599).map(Int::toFloat), chart.down)
        assertEquals(END, chart.sampledAt.last())
    }

    @Test
    fun fiveMinutesAveragesFiveSamplesAPointAndKeepsTheMean() {
        val chart = trafficChart(1, history(600))!!
        assertEquals(RV_TRAFFIC_POINTS, chart.down.size)
        assertEquals("the first point is samples 300..304", 302f, chart.down.first())
        assertEquals((300..599).average(), chart.down.average(), 1e-3)
    }

    @Test
    fun anHourWithTenMinutesOfSamplesLeavesTheMinutesBeforeThemAGap() {
        val chart = trafficChart(3, history(600))!!
        assertEquals(RV_TRAFFIC_POINTS, chart.down.size)
        assertEquals(50, chart.down.indexOfFirst { it.isFinite() })
        assertEquals("the first minute with samples is samples 0..59", 29.5f, chart.down[50])
    }

    @Test
    fun downloadAndUploadEachKeepTheirOwnValues() {
        val chart = trafficChart(RV_TRAFFIC_LIVE, history(60))!!
        assertEquals(chart.down.map { it * 10 }, chart.up)
        assertEquals(chart.up, chart.values(upload = true))
    }

    @Test
    fun aSampleHonkCouldNotRateLeavesAGap() {
        val times = listOf(END - 120_000, END - 60_000, END - 45_000, END)
        val history = TrafficHistory(END, times, listOf(1u, 2u, null, 4u), listOf(8u, 16u, 32u, 64u))
        val chart = trafficChart(RV_TRAFFIC_LIVE, history)!!
        assertEquals(listOf(14, 59), chart.down.indices.filter { chart.down[it].isFinite() })
        assertEquals(listOf(32f, 64f), chart.down.filter { it.isFinite() })
        assertEquals(times.takeLast(2), chart.sampledAt.filterNotNull())
        assertEquals(listOf(4f), chart.up.filter { it.isFinite() })
        assertNull(trafficChart(RV_TRAFFIC_LIVE, history.copy(observedAt = END + 60_000)))
    }

    @Test
    fun noSampleIsNoChart() {
        assertNull(trafficChart(RV_TRAFFIC_LIVE, history(0)))
    }

    @Test
    fun theSessionRunsFromHonksCountersWithHonksPeaksOfTheWindow() {
        val session = trafficSession(traffic, history(600).copy(peakUp = 9_990u, peakDown = 999u), END)!!
        assertEquals(100L, session.seconds)
        assertEquals(50.toBigDecimal(), session.averageDown)
        assertEquals("honk's peak before thinning, not the samples' highest", 999uL, session.peakDown)
        assertEquals(9_990uL, session.peakUp)
        assertEquals(5_000uL, session.downTotal)
    }

    @Test
    fun aSessionThatHasJustStartedHasNoInfiniteAverage() {
        val session = trafficSession(traffic.copy(sinceEpochMs = END), null, END)!!
        assertNull(session.peakDown)
        assertEquals(0L, session.seconds)
        assertEquals(5_000.toBigDecimal(), session.averageDown)
    }

    @Test
    fun beforeHonkCountsThereIsNoSession() {
        assertNull(trafficSession(traffic.copy(sinceEpochMs = null), null, END))
        assertNull(trafficState(RV_TRAFFIC_LIVE, TrafficRead(null, null), null, END, END).session)
    }

    @Test
    fun aFailedReadKeepsTheLastChart() {
        val previous = trafficChart(RV_TRAFFIC_LIVE, history(60))
        val state = trafficState(RV_TRAFFIC_LIVE, TrafficRead(traffic, null), previous, END, END)
        assertSame(previous, state.chart)
        assertEquals(42uL, state.downRate)
        assertEquals(7uL, state.upRate)
    }

    @Test
    fun aSuccessfulEmptyHistoryClearsTheLastChart() {
        val previous = trafficChart(RV_TRAFFIC_LIVE, history(60))
        assertNull(trafficState(RV_TRAFFIC_LIVE, TrafficRead(traffic, history(0)), previous, END, END).chart)
    }

    private companion object {
        const val END = 1_800_000_000_000L
    }
}
