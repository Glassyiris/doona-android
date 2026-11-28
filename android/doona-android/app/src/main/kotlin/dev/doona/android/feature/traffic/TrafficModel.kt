package dev.doona.android.feature.traffic

import dev.doona.android.honk.NativeRuntime
import dev.doona.android.honk.RuntimeTraffic
import dev.doona.android.honk.TrafficHistory
import dev.doona.android.honk.wide
import java.math.MathContext

/** One load of honk's traffic now and of the samples it keeps; each null when its read failed. */
internal class TrafficRead(val traffic: RuntimeTraffic?, val history: TrafficHistory?)

/**
 * [range]'s chart of [RV_TRAFFIC_POINTS] points from honk's samples: the samples of the range's last seconds, each chart
 * point averaging as many of them as fit (10 over 10 分), which keeps the window's mean. honk keeps 600 s, so a longer
 * range shows those. Null with no samples; a point without any measured rate leaves a gap.
 */
internal fun trafficChart(range: Int, history: TrafficHistory): RvTrafficChart? {
    // honk-gap:traffic-1h
    val window = minOf(RV_TRAFFIC_RANGE_SECONDS[range], NativeRuntime.HISTORY_SECONDS) * MS_PER_SECOND
    val start = history.observedAt - window
    val times = history.sampledAt
    var i = times.indexOfFirst { it > start }
    if (i < 0) return null
    val down = ArrayList<Float>(RV_TRAFFIC_POINTS)
    val up = ArrayList<Float>(RV_TRAFFIC_POINTS)
    val sampledAt = List(RV_TRAFFIC_POINTS) { bucket ->
        val end = start + (bucket + 1) * window / RV_TRAFFIC_POINTS
        val first = i
        while (i < times.size && times[i] <= end) i++
        down.add(history.down.average(first, i))
        up.add(history.up.average(first, i))
        if (first == i) null else times[i - 1]
    }
    return RvTrafficChart(range, down, up, sampledAt)
}

/** The measured rates of samples [first] until [end], averaged; NaN (a gap) when none was measured. */
private fun List<ULong?>.average(first: Int, end: Int): Float = subList(first, end).mapNotNull { it?.toDouble() }.average().toFloat()

/**
 * The session's figures at [nowEpochMs]: each way's fastest sample honk keeps, the bytes since its counters started and
 * their average over the seconds since then (at least one, so a session that has just started has no infinite rate).
 * Null before honk counts.
 */
internal fun trafficSession(traffic: RuntimeTraffic, history: TrafficHistory?, nowEpochMs: Long): RvTrafficSession? {
    val since = traffic.sinceEpochMs ?: return null
    val seconds = ((nowEpochMs - since) / MS_PER_SECOND).coerceAtLeast(0)
    val over = seconds.coerceAtLeast(1).toBigDecimal()
    return RvTrafficSession(
        // honk-gap:traffic-1h
        peakDown = history?.down?.asSequence()?.filterNotNull()?.maxOrNull(),
        peakUp = history?.up?.asSequence()?.filterNotNull()?.maxOrNull(),
        averageDown = traffic.downTotal?.wide()?.toBigDecimal()?.divide(over, MathContext.DECIMAL128),
        averageUp = traffic.upTotal?.wide()?.toBigDecimal()?.divide(over, MathContext.DECIMAL128),
        downTotal = traffic.downTotal,
        upTotal = traffic.upTotal,
        seconds = seconds,
    )
}

/**
 * 流量詳情 at [nowEpochMs]: the rates, whether they are a reading (honk answered and has sampled), [range]'s chart from
 * the [read], or the [previous] chart when its samples could not be read, and the session's figures. Nothing is drawn
 * that honk did not send.
 */
internal fun trafficState(range: Int, read: TrafficRead, previous: RvTrafficChart?, nowEpochMs: Long, sessionStart: Long): RvTrafficState {
    val traffic = read.traffic
    val chart = if (read.history != null) trafficChart(range, read.history) else previous
    return RvTrafficState(traffic?.downRate, traffic?.upRate, sessionStart, chart, traffic?.let { trafficSession(it, read.history, nowEpochMs) })
}

private const val MS_PER_SECOND = 1_000L
