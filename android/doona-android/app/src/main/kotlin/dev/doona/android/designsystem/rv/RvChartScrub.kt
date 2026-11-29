package dev.doona.android.designsystem.rv

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.abs

/**
 * The detail chart's press and drag: [onHold] is true while a finger is down, and [onScrub] gets the measured second under
 * it as it moves, read where the series is drawn ([shift]), and null when it lifts. With fewer than two known [values],
 * nothing.
 */
@Composable
internal fun Modifier.scrubbing(values: List<Float>, shift: () -> Float, onHold: (Boolean) -> Unit, onScrub: (Int?) -> Unit): Modifier {
    val samples by rememberUpdatedState(values)
    val shifted by rememberUpdatedState(shift)
    val hold by rememberUpdatedState(onHold)
    val report by rememberUpdatedState(onScrub)
    if (values.count { !it.isNaN() } < 2) return this
    return pointerInput(values.size) {
        // Read at every event rather than once: the chart can change width without changing its count.
        fun right() = size.width - RvChartSize.detailEnd.toPx()
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            RvFrames.begin(SCRUB)
            hold(true)
            report(sampleAt(down.position.x, right(), samples, shifted()))
            try {
                while (true) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    change.consume()
                    report(sampleAt(change.position.x, right(), samples, shifted()))
                }
            } finally {
                report(null)
                hold(false)
                RvFrames.end(SCRUB)
            }
        }
    }
}

private const val SCRUB = "scrub"

/**
 * The measured sample drawn nearest [x] inside the plot, [values] spanning [0, right] drawn [shift] steps right of rest;
 * of two as near, the earlier.
 */
private fun sampleAt(x: Float, right: Float, values: List<Float>, shift: Float): Int? {
    val target = x / right * values.lastIndex - shift
    var nearest: Int? = null
    var distance = 0f
    for (i in values.indices) {
        if (values[i].isNaN() || i + shift > values.lastIndex) continue
        val d = abs(i - target)
        if (nearest == null || d < distance) {
            nearest = i
            distance = d
        }
    }
    return nearest
}
