package dev.doona.android.prototype.rv

import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.annotation.StringRes
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.designsystem.rv.SEPARATOR
import dev.doona.android.feature.nodes.RV_PICKER
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt

/**
 * The sample's motion, on a clock the test drives (goldens cannot show motion; the pull-down is [RvPullTest]'s): at
 * animator scale 0 a push, the pull-down and the connect sequence finish at once and the haptic ticks still come; a cancelled predictive back leaves the pushed page as it was, a committed one pops;
 * connecting runs 未連線 → 連線中 → 已連線 → 中斷連線中 → 未連線 with one tick each way, and a failed connect says why.
 * `proto-rv-push-frames-light`, `proto-rv-pop-frames-light` and `proto-rv-back-frames-light`: the stats page sliding in
 * over 活動, out again, and a predictive back at 30 % and 60 % of the gesture then released.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class RvMotionTest : MotionDurationScale {
    override var scaleFactor by mutableFloatStateOf(1f)

    @get:Rule
    val compose = createComposeRule(effectContext = this)

    @get:Rule
    val utc = Utc()

    private val taps = RvTaps()
    private lateinit var back: OnBackPressedDispatcher

    @After
    fun animatorScaleBack() = rvAnimatorScale(1f)

    @Test
    fun turningAnimationsBackOnUpdatesTheOpenTheme() {
        rvAnimatorScale(0f)
        scaleFactor = 0f
        var instant = false
        compose.rvContent(dark = false) { instant = dev.doona.android.designsystem.rv.Rv.motion.instant }
        compose.runOnIdle {
            assertEquals(true, instant)
            rvAnimatorScale(1f)
            scaleFactor = 1f
        }
        compose.runOnIdle { assertEquals(false, instant) }
    }

    @Test
    fun aPushTakesItsTimeAtScaleOne() {
        app()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription(text(R.string.rv_stats)).performClick()
        compose.mainClock.advanceTimeBy(FRAMES_MS)
        compose.onAllNodesWithText(text(R.string.rv_search_nodes)).assertCountIs(1, "活動 is still moving out")
        compose.mainClock.advanceTimeBy(RvMotion.TAB_MS * 2L)
        compose.onAllNodesWithText(text(R.string.rv_search_nodes)).assertCountIs(0, "活動 has gone")
    }

    @Test
    fun animatorScaleZeroMakesEveryTransitionInstant() {
        rvAnimatorScale(0f)
        app()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription(text(R.string.rv_stats)).performClick()
        compose.mainClock.advanceTimeBy(FRAMES_MS)
        compose.onAllNodesWithText(text(R.string.rv_search_nodes)).assertCountIs(0, "the push is over at once")
        compose.onNodeWithContentDescription(text(R.string.ui_back)).performClick()
        compose.mainClock.advanceTimeBy(FRAMES_MS)
        compose.onAllNodesWithContentDescription(text(R.string.ui_back)).assertCountIs(0, "the pop is over at once")
        pull(PULL_LONG)
        compose.mainClock.advanceTimeBy(FRAMES_MS)
        assertEquals("the pull-down opens at once", 0f, compose.onNodeWithTag(RV_PICKER).getUnclippedBoundsInRoot().top.value, EDGE)
    }

    @Test
    fun animatorScaleZeroStillTicks() {
        rvAnimatorScale(0f)
        app(RvSampleStart(connected = false))
        compose.mainClock.autoAdvance = false
        connectAction().performClick()
        compose.mainClock.advanceTimeBy(RV_CONNECT_MS + FRAMES_MS)
        compose.onAllNodesWithText(caption(R.string.status_starting)).assertCountIs(0, "the old state does not linger")
        compose.onNodeWithText(caption(R.string.backend_connected)).assertExists()
        assertEquals(listOf(HapticFeedbackType.Confirm), taps.kinds)
    }

    @Test
    fun cancellingPredictiveBackRestoresThePage() {
        app()
        compose.onNodeWithContentDescription(text(R.string.rv_stats)).performClick()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle {
            back.dispatchOnBackStarted(BackEventCompat(EDGE_X, EDGE_Y, 0f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackProgressed(BackEventCompat(EDGE_X * 2, EDGE_Y, HALF, BackEventCompat.EDGE_LEFT))
        }
        compose.mainClock.advanceTimeBy(FRAMES_MS)
        compose.onAllNodesWithText(text(R.string.rv_search_nodes)).assertCountIs(1, "活動 shows under the page while the finger is down")
        compose.runOnIdle { back.dispatchOnBackCancelled() }
        compose.mainClock.advanceTimeBy(SETTLE_MS)
        compose.onAllNodesWithText(text(R.string.rv_search_nodes)).assertCountIs(0, "the page is back and 活動 is gone")
        compose.onNodeWithContentDescription(text(R.string.ui_back)).assertExists()
    }

    @Test
    fun committingPredictiveBackPops() {
        app()
        compose.onNodeWithContentDescription(text(R.string.rv_stats)).performClick()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle {
            back.dispatchOnBackStarted(BackEventCompat(EDGE_X, EDGE_Y, 0f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackProgressed(BackEventCompat(EDGE_X * 2, EDGE_Y, HALF, BackEventCompat.EDGE_LEFT))
        }
        compose.mainClock.advanceTimeBy(FRAMES_MS)
        compose.runOnIdle { back.onBackPressed() }
        compose.mainClock.advanceTimeBy(SETTLE_MS)
        compose.onAllNodesWithContentDescription(text(R.string.ui_back)).assertCountIs(0, "the page has gone")
        compose.onNodeWithText(text(R.string.rv_search_nodes)).assertExists()
    }

    @Test
    fun pushFrames() {
        app()
        compose.mainClock.autoAdvance = false
        val shots = mutableListOf("活動" to compose.rvCapture())
        compose.onNodeWithContentDescription(text(R.string.rv_stats)).performClick()
        strip("push", shots)
    }

    @Test
    fun popFrames() {
        stats()
        val shots = mutableListOf("統計" to compose.rvCapture())
        compose.runOnIdle { back.onBackPressed() }
        strip("pop", shots)
    }

    /** The finger at 30 % and 60 % of the way scrubs the pop; let go, it goes on from the 60 % frame with no jump. */
    @Test
    fun predictiveBackFrames() {
        stats()
        val shots = mutableListOf("統計" to compose.rvCapture())
        val lefts = mutableListOf<Float>()
        compose.runOnIdle { back.dispatchOnBackStarted(BackEventCompat(EDGE_X, EDGE_Y, 0f, BackEventCompat.EDGE_LEFT)) }
        BACK_AT.forEach { progress ->
            compose.runOnIdle { back.dispatchOnBackProgressed(BackEventCompat(EDGE_X, EDGE_Y, progress, BackEventCompat.EDGE_LEFT)) }
            compose.mainClock.advanceTimeBy(FRAMES_MS)
            lefts += pageLeft()
            shots += "back ${(progress * PERCENT).roundToInt()} %" to compose.rvCapture()
        }
        compose.runOnIdle { back.onBackPressed() }
        val start = compose.mainClock.currentTime
        compose.mainClock.advanceTimeByFrame()
        lefts += pageLeft()
        RELEASE_MS.forEach { at ->
            compose.mainClock.advanceTimeBy(start + at - compose.mainClock.currentTime)
            shots += "let go +${compose.mainClock.currentTime - start} ms" to compose.rvCapture()
        }
        assertTrue("the page goes right with the finger, then on from there: $lefts", lefts[0] > 0f && lefts.zipWithNext().all { (a, b) -> b >= a - 1f })
        rvStrip(shots, shots.first().second.height / 2, dark = false).captureRoboImage("$SHOTS/proto-rv-back-frames-light.png")
    }

    @Test
    fun connectingRunsThroughItsStatesWithOneTickEachWay() {
        app(RvSampleStart(connected = false))
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(FRAMES_MS)
        compose.onNodeWithText(caption(R.string.status_stopped)).assertExists()
        connectAction().performClick()
        compose.mainClock.advanceTimeBy(RvMotion.FADE_MS + FRAMES_MS)
        compose.onNodeWithText(caption(R.string.status_starting)).assertExists()
        compose.onAllNodesWithText(caption(R.string.status_stopped)).assertCountIs(0, "未連線 has faded out")
        assertEquals("no tick until connected", emptyList<HapticFeedbackType>(), taps.kinds)
        compose.mainClock.advanceTimeBy(RV_CONNECT_MS)
        compose.onNodeWithText(caption(R.string.backend_connected)).assertExists()
        assertEquals(listOf(HapticFeedbackType.Confirm), taps.kinds)
        compose.onNodeWithText(text(R.string.rv_disconnect)).performClick()
        compose.mainClock.advanceTimeBy(RvMotion.FADE_MS + FRAMES_MS)
        compose.onNodeWithText(caption(R.string.status_stopping)).assertExists()
        compose.mainClock.advanceTimeBy(RV_STOP_MS + RvMotion.FADE_MS)
        compose.onNodeWithText(caption(R.string.status_stopped)).assertExists()
        assertEquals(listOf(HapticFeedbackType.Confirm, HapticFeedbackType.Confirm), taps.kinds)
    }

    @Test
    fun aFailedConnectSaysItFailedWithAReject() {
        app(RvSampleStart(connected = false, fails = true))
        compose.mainClock.autoAdvance = false
        connectAction().performClick()
        compose.mainClock.advanceTimeBy(RV_CONNECT_MS + RvMotion.FADE_MS + FRAMES_MS)
        compose.onNodeWithText(caption(R.string.vpn_status_failed)).assertExists()
        assertEquals(listOf(HapticFeedbackType.Reject), taps.kinds)
    }

    /** The stats page pushed over 活動 and at rest, on a paused clock. */
    private fun stats() {
        app()
        compose.onNodeWithContentDescription(text(R.string.rv_stats)).performClick()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
    }

    /** [shots], then the move under way at [STRIP_MS] after it starts, as one strip of the window's top half. */
    private fun strip(kind: String, shots: MutableList<Pair<String, ImageBitmap>>) {
        val start = compose.mainClock.currentTime
        STRIP_MS.forEach { at ->
            compose.mainClock.advanceTimeBy(start + at - compose.mainClock.currentTime)
            shots += "+${compose.mainClock.currentTime - start} ms" to compose.rvCapture()
        }
        val mid = shots[2].second
        assertFalse("the $kind's third frame is part-way, neither end", rvSame(mid, shots.first().second) || rvSame(mid, shots.last().second))
        rvStrip(shots, shots.first().second.height / 2, dark = false).captureRoboImage("$SHOTS/proto-rv-$kind-frames-light.png")
    }

    /** The left edge of the stats page's back button, which moves with the page. */
    private fun pageLeft(): Float = compose.onNodeWithContentDescription(text(R.string.ui_back)).getUnclippedBoundsInRoot().left.value

    private fun app(start: RvSampleStart = RvSampleStart()) = compose.setContent {
        back = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
        CompositionLocalProvider(LocalHapticFeedback provides taps) { RvPreviewApp(RvMotionOptions(), start) }
    }

    /** Drags 活動 down by [by] in small steps a frame apart (slow, so no fling), and lets go. */
    private fun pull(by: Dp) {
        compose.onAllNodes(hasScrollAction()).onFirst().performTouchInput {
            val step = by.toPx() / PULL_STEPS
            down(Offset(centerX, PULL_FROM.toPx()))
            repeat(PULL_STEPS) { moveBy(Offset(0f, step), delayMillis = FRAME_MS) }
            up()
        }
    }

    /** 活動's 連線 action: the nav's 連線 tab has the same text, and a tab is selectable. */
    private fun connectAction() = compose.onNode(hasText(text(R.string.rv_connect)) and !isSelectable())

    private fun text(@StringRes id: Int) = rvText(id)

    /** 活動's caption in a state: the state, then the mode (規則). */
    private fun caption(@StringRes state: Int) = text(state) + SEPARATOR + text(R.string.rv_mode_rule)

    private companion object {
        val PULL_LONG = 300.dp
        val PULL_FROM = 300.dp
        const val PULL_STEPS = 20
        const val FRAME_MS = 16L
        const val FRAMES_MS = 50L
        const val SETTLE_MS = 600L
        const val EDGE = 0.5f
        const val EDGE_X = 10f
        const val EDGE_Y = 900f
        const val HALF = 0.5f
        const val PERCENT = 100
        val SHOTS = System.getProperty("doona.shots") ?: "src/test/screenshots"

        /** A push's or a pop's frames: from its first frames to well past its spring's end. */
        val STRIP_MS = listOf(50L, 100L, 150L, 250L, 600L)
        val BACK_AT = listOf(0.3f, 0.6f)
        val RELEASE_MS = listOf(50L, 100L, 300L)
    }
}
