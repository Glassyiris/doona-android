package dev.doona.android.feature.traffic

import androidx.compose.runtime.Immutable
import java.math.BigDecimal

/** The ranges under 流量詳情's chart, 1 分, 5 分, 15 分 and 1 小時, by the seconds each spans back from now. */
// honk-gap:traffic-1h
internal val RV_TRAFFIC_RANGE_SECONDS = listOf(60, 300, 900, 3_600)

/** Every range's chart has this many points, a second each over 1 分 and a minute each over 1 小時, so its line keeps one density. */
internal const val RV_TRAFFIC_POINTS = 60

/** The range index of 1 分, the live minute. */
internal const val RV_TRAFFIC_LIVE = 0

/**
 * One range's chart, as the page draws it: the [range] (an index of [RV_TRAFFIC_RANGE_SECONDS]) it was read for, each
 * way's average bytes a second per bucket and the last actual sample time per bucket (null for a gap).
 */
@Immutable
internal data class RvTrafficChart(val range: Int, val down: List<Float>, val up: List<Float>, val sampledAt: List<Long?>) {
    fun values(upload: Boolean): List<Float> = if (upload) up else down
}

/**
 * The connection's figures for the Key stats card: each way's fastest second and average over the session, the bytes
 * each way and how many [seconds] it has run.
 */
@Immutable
internal data class RvTrafficSession(
    val peakDown: ULong?,
    val peakUp: ULong?,
    val averageDown: BigDecimal?,
    val averageUp: BigDecimal?,
    val downTotal: ULong?,
    val upTotal: ULong?,
    val seconds: Long,
)

/** Independent live readings for [sessionStart], the last history read and the session counters. */
@Immutable
internal data class RvTrafficState(val downRate: ULong?, val upRate: ULong?, val sessionStart: Long?, val chart: RvTrafficChart?, val session: RvTrafficSession?)
