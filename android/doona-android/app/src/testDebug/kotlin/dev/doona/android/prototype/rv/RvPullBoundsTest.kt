package dev.doona.android.prototype.rv

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.designsystem.rv.RvPullDown
import dev.doona.android.designsystem.rv.RvPullState
import dev.doona.android.designsystem.rv.RvTheme
import dev.doona.android.designsystem.rv.rememberRvPullState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The node picker's state across a change of the animation scale (m-15) and its settling at the ends (m-16): turning
 * animations off leaves an open picker open, and the close after it is instant; a fast fling near the open end lands
 * drawn no more than [RvMotion.OPEN_OVER] larger than the screen and rests open, and one near the closed end settles
 * there, never past it; a short pull flung back up lands at rest, never above it.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class RvPullBoundsTest {
    /** The system's animation scale as Compose sees it: a change recomposes what reads it, as on the phone. */
    private val scale = object : MotionDurationScale {
        var factor by mutableFloatStateOf(1f)
        override val scaleFactor: Float get() = factor
    }

    @get:Rule
    val compose = createComposeRule(scale)

    private lateinit var state: RvPullState

    @After
    fun animatorScaleBack() = rvAnimatorScale(1f)

    @Test
    fun turningAnimationsOffLeavesAnOpenPickerOpen() {
        picker()
        compose.runOnIdle { state.reveal() }
        compose.waitForIdle()
        val first = state
        rvAnimatorScale(0f)
        scale.factor = 0f
        compose.waitForIdle()
        assertSame("the same state, not a new closed one", first, state)
        assertTrue("still open", state.open)
        assertEquals(1f, state.shown.value)
        compose.runOnIdle { state.close() }
        assertEquals("and the new scale reached it: the close is instant", 0f, state.shown.value)
    }

    @Test
    fun aFastFlingNearAnEndSettlesThereNeverPast() {
        picker()
        compose.mainClock.autoAdvance = false
        val height = compose.runOnIdle { state.height }
        compose.runOnIdle {
            state.grab()
            state.drag(height * NEARLY)
            state.letGo(FLING)
        }
        // Scaled about the screen's top left (this bare picker has no pill), the mark's left edge is its scale times its own.
        var largest = 0f
        repeat(FRAMES) {
            compose.mainClock.advanceTimeByFrame()
            largest = maxOf(largest, compose.onNodeWithTag(MARK_TAG).getBoundsInRoot().left / MARK)
        }
        assertTrue("past full, drawn no more than ${RvMotion.OPEN_OVER} larger: $largest", largest > 1f && largest <= 1f + RvMotion.OPEN_OVER + SCALE_NEAR)
        assertEquals(1f, state.shown.value)
        compose.runOnIdle {
            state.grab()
            state.drag(-height * NEARLY)
            state.letGo(-FLING)
        }
        val closing = frames(1f) { minOf(it, state.shown.value) }
        assertTrue("closed, not past it: $closing", closing >= 0f)
        assertEquals(0f, state.shown.value)
    }

    @Test
    fun aShortPullFlungBackUpLandsAtRest() {
        picker()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle {
            state.opening.connection.onPostScroll(Offset.Zero, Offset(0f, SHORT_PX), NestedScrollSource.UserInput)
            state.opening.release(-FLING)
        }
        val lowest = frames(SHORT_PX) { minOf(it, state.opening.pulled) }
        assertTrue("at rest, not above it: $lowest", lowest >= 0f)
        assertEquals(0f, state.opening.pulled)
    }

    /** [FRAMES] frames, folding [fold] over each from [from]. */
    private fun frames(from: Float = 0f, fold: (Float) -> Float): Float {
        var seen = from
        repeat(FRAMES) {
            compose.mainClock.advanceTimeByFrame()
            seen = compose.runOnIdle { fold(seen) }
        }
        return seen
    }

    private fun picker() {
        compose.setContent {
            RvTheme(seedColorScheme(Seed.Cyan.argb, false), false) {
                state = rememberRvPullState()
                RvPullDown(state, activity = { Box(Modifier.fillMaxSize()) }) {
                    Box(Modifier.fillMaxSize()) { Box(Modifier.padding(start = MARK, top = MARK).size(MARK).testTag(MARK_TAG)) }
                }
            }
        }
        compose.waitForIdle()
    }

    private companion object {
        const val NEARLY = 0.9f
        const val FLING = 50_000f
        const val SHORT_PX = 120f
        const val FRAMES = 60
        val MARK = 100.dp
        const val MARK_TAG = "mark"

        /** A layer's bounds come back within about a hundredth of a dp: a thousandth of [MARK]. */
        const val SCALE_NEAR = 0.001f
    }
}
