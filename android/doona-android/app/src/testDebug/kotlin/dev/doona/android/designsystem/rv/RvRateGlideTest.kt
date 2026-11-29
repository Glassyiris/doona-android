package dev.doona.android.designsystem.rv

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.test.junit4.v2.createComposeRule
import dev.doona.android.prototype.rv.rvAnimatorScale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

/**
 * [rvGlidingRate] when the readings stop and start again: it drops at once, and a new session starts from its first sample.
 * With animations off it shows each reading as it is and stops there, also when they are turned off mid-glide (m-40).
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class RvRateGlideTest {
    /** The animator scale as the window reports it: set to 0 with [rvAnimatorScale] to turn animations off while shown. */
    private val scale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }

    @get:Rule
    val compose = createComposeRule(scale)

    private val format = RvFormat(Locale.TAIWAN)
    private var reading by mutableStateOf<Double?>(FAST)
    private var shown = ""

    private fun show() {
        compose.mainClock.autoAdvance = false
        compose.setContent { RvTheme(rvSystemScheme(false), false) { shown = rvGlidingRate(reading).toString() } }
        compose.mainClock.advanceTimeByFrame()
    }

    /** One frame after [value] arrives. */
    private fun next(value: Double?) {
        reading = value
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
    }

    @Test
    fun aStoppedTunnelDropsToNothingAtOnce() {
        show()
        compose.mainClock.advanceTimeBy(SETTLE_MS)
        assertEquals(format.liveRate(FAST).toString(), shown)

        next(null)

        assertEquals(RV_NO_VALUE, shown)
    }

    @Test
    fun aNewSessionStartsFromItsFirstSample() {
        show()
        compose.mainClock.advanceTimeBy(SETTLE_MS)
        next(null)
        compose.mainClock.advanceTimeBy(SETTLE_MS)

        next(SLOW)

        assertEquals(format.liveRate(SLOW).toString(), shown)
    }

    @Test
    fun withinASessionANewSecondGlides() {
        show()
        compose.mainClock.advanceTimeBy(SETTLE_MS)

        next(SLOW)

        assertNotEquals(format.liveRate(SLOW).toString(), shown)
        compose.mainClock.advanceTimeBy(SETTLE_MS)
        assertEquals(format.liveRate(SLOW).toString(), shown)
    }

    @Test
    fun withAnimationsOffANewSecondShowsAtOnceAndStays() {
        rvAnimatorScale(0f)
        show()

        next(SLOW)

        assertEquals(format.liveRate(SLOW).toString(), shown)
        compose.mainClock.advanceTimeBy(SETTLE_MS)
        assertEquals(format.liveRate(SLOW).toString(), shown)
    }

    @Test
    fun animationsTurnedOffMidGlideLandAtTheRate() {
        show()
        compose.mainClock.advanceTimeBy(SETTLE_MS)
        next(SLOW)
        compose.mainClock.advanceTimeBy(GLIDE_PART_MS)
        assertNotEquals(format.liveRate(SLOW).toString(), shown)

        rvAnimatorScale(0f)
        scale.scaleFactor = 0f
        next(SLOW)

        assertEquals(format.liveRate(SLOW).toString(), shown)
    }

    private companion object {
        const val FAST = 2_000_000.0
        const val SLOW = 500_000.0

        /** Long enough for the average to reach a rate and the number to arrive (2 s time constant, 0.1 %). */
        const val SETTLE_MS = 30_000L

        /** Part of the way: the first second's glide under way, the average still far from the rate. */
        const val GLIDE_PART_MS = 300L
    }
}
