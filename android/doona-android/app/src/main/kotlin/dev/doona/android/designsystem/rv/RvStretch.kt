package dev.doona.android.designsystem.rv

import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** A pull's distances in pixels: [commit] (the threshold), [dead] (before anything shows), [give] (the rubber band's reach). */
internal class RvPullPx(val commit: Float, val dead: Float, val give: Float)

/**
 * A downward pull at the top of a scrolling column, which is either let go (it springs back in [RvMotion.SNAP_MS]) or
 * committed ([onCommit] with the release velocity, then it springs back in [RvMotion.RETURN_MS] while the caller runs
 * its transition). [pulled] follows the finger 1:1 up to [bound] (the threshold, unless the caller moves the edge of what
 * the pull moves further out), then with rising resistance to at most [RvPullPx.give] further: the band marks a boundary.
 * Letting go commits where momentum would carry the pull ([RvMotion.PROJECTION_S] of its velocity on) passes the
 * threshold, once past [RvPullPx.dead]: a flick down commits a short pull, and a flick up cancels a long one. A spring
 * back can be caught: a touch stops it where it is and the finger carries on from there. It only starts while [enabled].
 * [RvFrames] times the finger's part as [gesture].
 */
@Stable
internal class RvStretch(
    private val scope: CoroutineScope,
    private val motion: () -> RvMotionScale,
    private val px: RvPullPx,
    private val enabled: () -> Boolean,
    private val onCommit: (velocity: Float) -> Unit,
    private val gesture: String,
    private val bound: () -> Float = { px.commit },
) {
    var pulled by mutableFloatStateOf(0f)
        private set

    /**
     * Where the finger last touched down with no pull under way, in the pulled box's pixels: a caller can keep what it
     * pulls under the finger rather than [pulled] from the top. A touch that catches a spring back leaves it, so what
     * the pull moves carries on from where it is.
     */
    var downY = 0f
        private set

    /** Past the threshold: letting go now commits. The threshold's haptic tick watches it. */
    val armed by derivedStateOf { pulled >= px.commit }

    /** 0 until [RvPullPx.dead], 1 at the threshold: Revolut's continuous progress. */
    val progress: Float get() = ((pulled - px.dead) / (px.commit - px.dead)).coerceIn(0f, 1f)

    private var travel = 0f
    private var dragged = false
    private var back: Job? = null

    val connection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (source != NestedScrollSource.UserInput || pulled <= 0f || available.y >= 0f) return Offset.Zero
            begin()
            val take = maxOf(available.y, -travel)
            follow(take)
            return Offset(0f, take)
        }

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (source != NestedScrollSource.UserInput || available.y <= 0f || !(enabled() || pulled > 0f)) return Offset.Zero
            begin()
            follow(available.y)
            return Offset(0f, available.y)
        }

        override suspend fun onPreFling(available: Velocity): Velocity {
            if (pulled <= 0f) return Velocity.Zero
            release(available.y)
            return available
        }
    }

    /** Lets the finger go: commits or springs back. */
    fun release(velocity: Float) {
        RvFrames.end(gesture)
        val commit = pulled >= px.dead && pulled + velocity * RvMotion.PROJECTION_S >= px.commit
        if (commit) onCommit(velocity)
        springBack(if (commit) RvMotion.RETURN_MS else RvMotion.SNAP_MS, velocity)
    }

    /** Drops the pull at once, as when a commit takes over its distance. */
    fun clear() {
        back?.cancel()
        pulled = 0f
        travel = 0f
    }

    /** A drag's first move: a spring back under way stops, and the band carries on from where it is. */
    private fun begin() {
        if (dragged) return
        back?.cancel()
        travel = unband(pulled)
        dragged = true
        RvFrames.begin(gesture)
    }

    private fun follow(dy: Float) {
        travel = (travel + dy).coerceAtLeast(0f)
        pulled = band(travel)
    }

    /**
     * Springs [pulled] back to 0, starting at the finger's [velocity] (through the band, so it carries on smoothly); a
     * flick up lands it at 0, never past.
     */
    private fun springBack(ms: Int, velocity: Float) {
        back?.cancel()
        val slope = bandSlope(travel)
        travel = 0f
        if (pulled <= 0f) return
        back = scope.launch { animate(pulled, 0f, velocity * slope, motion().settle(ms, RvMotion.REST_PX)) { v, _ -> pulled = v.coerceAtLeast(0f) } }
    }

    /**
     * Every touch starts a new drag. A touch on a spring back stops it where it is; one that lets go without dragging
     * sends it on again.
     */
    val catching: Modifier = Modifier.pointerInput(this) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (pulled <= 0f) downY = down.position.y
            dragged = false
            if (back?.isActive != true) return@awaitEachGesture
            back?.cancel()
            waitForUpOrCancellation(PointerEventPass.Initial)
            if (!dragged && pulled > 0f) springBack(RvMotion.SNAP_MS, 0f)
        }
    }

    val nested: Modifier = Modifier.nestedScroll(connection)

    /** Finger travel to pull: 1:1 to [bound], then rubber band up to [RvPullPx.give] beyond it. */
    private fun band(travel: Float): Float {
        val edge = bound()
        if (travel <= edge) return travel
        val over = travel - edge
        return edge + px.give * (1f - 1f / (1f + over / px.give))
    }

    private fun bandSlope(travel: Float): Float {
        val edge = bound()
        if (travel <= edge) return 1f
        val stretch = 1f + (travel - edge) / px.give
        return 1f / (stretch * stretch)
    }

    private fun unband(pulled: Float): Float {
        val edge = bound()
        if (pulled <= edge) return pulled
        val share = ((pulled - edge) / px.give).coerceAtMost(MAX_SHARE)
        return edge + px.give * (1f / (1f - share) - 1f)
    }

    private companion object {
        const val MAX_SHARE = 0.99f
    }
}
