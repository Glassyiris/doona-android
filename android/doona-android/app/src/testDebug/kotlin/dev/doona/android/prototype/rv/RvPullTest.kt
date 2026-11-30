package dev.doona.android.prototype.rv

import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.designsystem.rv.RvPullDown
import dev.doona.android.designsystem.rv.RvPullLook
import dev.doona.android.designsystem.rv.RvPullState
import dev.doona.android.designsystem.rv.RvTheme
import dev.doona.android.designsystem.rv.SEPARATOR
import dev.doona.android.designsystem.rv.rememberRvPullState
import dev.doona.android.feature.nodes.RV_PICKER
import dev.doona.android.prototype.rv.data.RvData
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 活動's pull-down to the node picker and back (brief rv-gestures G1, G2; pull6, pull3's P2), on a clock the test drives:
 * the nodes page comes down whole, its foot under the finger from its first pixel and past the threshold, and 活動
 * recedes ahead of it; short of the threshold it springs back up in about the measured 167 ms; let go where momentum
 * would carry it past the threshold (a long pull, or a flick past the dead zone), or a tap on 活動's 節點 pill, the page
 * drops, lands a little past the screen's foot, no more than [RvMotion.dropOver], rests and confirms with a tick; a flick
 * up cancels a long pull; the threshold ticks each time it is crossed outward; back, the system's predictive back and a
 * pull down at the page's top take it back up with no tick; a touch catches it on its way; at animator scale 0 it settles
 * at once.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class RvPullTest {
    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val utc = Utc()

    private val taps = RvTaps()
    private lateinit var back: OnBackPressedDispatcher
    private var slop = 0.dp
    private lateinit var pull: RvPullState

    @After
    fun animatorScaleBack() = rvAnimatorScale(1f)

    @Test
    fun theSheetComesDownWithTheFingerFromItsFirstPixel() {
        val height = sheet()
        compose.runOnIdle { assertTrue("at rest nothing is placed", !pull.placed && pull.depth == 0f) }
        drag(activity(), SHORT_OF_IT, release = false)
        compose.mainClock.advanceTimeByFrame()
        // The touch slop is the only travel the sheet does not follow.
        compose.runOnIdle {
            assertTrue("placed while the finger pulls", pull.placed)
            assertEquals("the sheet's foot is under the finger", px(START + SHORT_OF_IT - slop), pull.reach * height(), px(NEAR.dp))
        }
        activity().performTouchInput {
            advanceEventTime(REST_MS)
            up()
        }
        compose.mainClock.advanceTimeBy(RvMotion.SNAP_MS * 2L)
        compose.runOnIdle { assertTrue("let go at rest short of the threshold, it goes back up and away", !pull.placed && !pull.open) }
    }

    @Test
    fun theSheetFollowsTheFingerPastTheThresholdAndActivityRecedesAheadOfIt() {
        val height = sheet()
        drag(activity(), FAR, release = false)
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle {
            // Within a step of the finger, where it is on the screen: not the distance it has moved from the top.
            assertEquals("under the finger past the threshold too", px(START + FAR - slop), pull.reach * height(), px(FAR / STEPS))
            assertTrue("活動 recedes ahead of the sheet: ${pull.depth} at ${pull.reach}", pull.depth > pull.reach)
            assertTrue("nothing opens while the finger is down", !pull.open)
        }
        assertEquals(listOf(HapticFeedbackType.GestureThresholdActivate), taps.kinds)
    }

    @Test
    fun aPullPastTheThresholdDropsThePage() {
        app()
        drag(activity(), FAR)
        compose.mainClock.advanceTimeBy(RvMotion.REVEAL_MS / 2L)
        val height = compose.onRoot().getBoundsInRoot().height
        val half = pickerTop()
        assertTrue("half way the page $half is still coming down", half < 0.dp && half > -height)
        compose.mainClock.advanceTimeBy(RvMotion.REVEAL_MS * 2L)
        assertEquals(0f, pickerTop().value, NEAR)
        assertEquals("the threshold, then the landing", listOf(HapticFeedbackType.GestureThresholdActivate, HapticFeedbackType.Confirm), taps.kinds)
    }

    @Test
    fun aTapOnTheNodesPillDropsThePageALittlePastTheFootThenItRests() {
        app()
        pill().performClick()
        val lowest = lowestTop()
        assertTrue("it lands a little past the screen's foot: $lowest", lowest > NEAR.dp && lowest <= RvMotion.dropOver)
        assertEquals("then rests", 0f, pickerTop().value, NEAR)
        assertEquals("one confirming tick as it lands", listOf(HapticFeedbackType.Confirm), taps.kinds)
    }

    @Test
    fun aHardFlingLandsNoFurtherThanTheOvershoot() {
        app()
        flick(activity(), FLING, FLING_MS)
        val lowest = lowestTop()
        assertTrue("past the foot by $lowest at most ${RvMotion.dropOver}", lowest > 0.dp && lowest <= RvMotion.dropOver)
        assertEquals("then rests", 0f, pickerTop().value, NEAR)
    }

    @Test
    fun aShortPullSpringsBackInAboutTheMeasuredTime() {
        val height = sheet()
        drag(activity(), SHORT_OF_IT)
        compose.mainClock.advanceTimeBy(RvMotion.SNAP_MS / 3L)
        compose.runOnIdle { assertTrue("it takes its time", pull.reach * height() > px(NEAR.dp)) }
        compose.mainClock.advanceTimeBy(RvMotion.SNAP_MS.toLong())
        compose.runOnIdle { assertTrue("back at rest, nothing open", pull.reach == 0f && !pull.open) }
        assertEquals("no tick short of the threshold", emptyList<HapticFeedbackType>(), taps.kinds)
        // The picker is composed now, hidden: the next pull is still 活動's.
        drag(activity(), FAR, release = false)
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { assertTrue("a second pull brings the page down too: ${pull.reach}", pull.reach > HALF) }
    }

    @Test
    fun aPullLetGoStillMovingOpensShortOfTheThreshold() {
        sheet()
        // About 200 dp/s at the end: projected half a second on, past the threshold.
        drag(activity(), SHORT_OF_IT, release = false)
        activity().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(RvMotion.REVEAL_MS * 2L)
        compose.runOnIdle { assertTrue("momentum carries it open", pull.open && pull.shown.value == 1f) }
        assertEquals("the threshold was never reached; the landing ticks", listOf(HapticFeedbackType.Confirm), taps.kinds)
    }

    @Test
    fun aFlickUpCancelsAPullPastTheThreshold() {
        val height = sheet()
        drag(activity(), FAR, release = false)
        activity().performTouchInput {
            steps(-FLING.toPx() / FLICK_STEPS, FLICK_STEPS, FLING_MS)
            up()
        }
        compose.mainClock.advanceTimeBy(RvMotion.RETURN_MS * 2L)
        compose.runOnIdle { assertTrue("thrown back up, it goes away: ${pull.reach * height()}", !pull.open && !pull.placed) }
    }

    @Test
    fun aFastFlingOpensShortOfTheThreshold() {
        app()
        flick(activity(), FLING, FLING_MS)
        compose.mainClock.advanceTimeBy(RvMotion.REVEAL_MS * 2L)
        assertEquals("a fling past the dead zone opens", 0f, pickerTop().value, NEAR)
        assertEquals("the threshold was never reached; the landing ticks", listOf(HapticFeedbackType.Confirm), taps.kinds)
    }

    @Test
    fun aFlickInsideTheDeadZoneOpensNothing() {
        app()
        flick(activity(), FLICK, FLICK_MS)
        compose.mainClock.advanceTimeBy(RvMotion.REVEAL_MS * 2L)
        compose.onAllNodesWithTag(RV_PICKER).assertCountIs(0, "a flick inside the dead zone is not a pull")
    }

    @Test
    fun theThresholdTicksEachTimeItIsCrossedOutward() {
        app()
        drag(activity(), FAR, release = false)
        compose.mainClock.advanceTimeByFrame()
        drag(activity(), -FAR, release = false, startAt = null)
        compose.mainClock.advanceTimeByFrame()
        drag(activity(), FAR, release = false, startAt = null)
        compose.mainClock.advanceTimeByFrame()
        assertEquals(List(2) { HapticFeedbackType.GestureThresholdActivate }, taps.kinds)
    }

    @Test
    fun backWhileItComesInTurnsItBack() {
        app()
        drag(activity(), FAR)
        compose.mainClock.advanceTimeBy(RvMotion.REVEAL_MS / 4L)
        compose.runOnIdle { back.onBackPressed() }
        compose.mainClock.advanceTimeBy(RvMotion.RETURN_MS * 2L)
        compose.onAllNodesWithTag(RV_PICKER).assertCountIs(0, "back mid-drop runs it back")
        assertEquals("it never landed: no confirming tick", listOf(HapticFeedbackType.GestureThresholdActivate), taps.kinds)
    }

    @Test
    fun aTouchWhileItComesInCatchesIt() {
        app()
        drag(activity(), FAR)
        compose.mainClock.advanceTimeBy(RvMotion.REVEAL_MS / 4L)
        compose.onRoot().performTouchInput { down(center) }
        compose.mainClock.advanceTimeByFrame()
        val caught = pickerTop()
        compose.mainClock.advanceTimeBy(RvMotion.REVEAL_MS / 2L)
        assertEquals("a finger holds it where it was", caught.value, pickerTop().value, NEAR)
        drag(compose.onRoot(), -FAR, startAt = null)
        compose.mainClock.advanceTimeBy(RvMotion.RETURN_MS * 2L)
        compose.onAllNodesWithTag(RV_PICKER).assertCountIs(0, "pushed back up, it closes")
    }

    @Test
    fun aPullDownAtThePickersTopClosesIt() {
        app()
        open()
        val title = pickerTitle().getUnclippedBoundsInRoot().top
        drag(picker(), FAR, release = false)
        compose.mainClock.advanceTimeByFrame()
        val moved = pickerTitle().getUnclippedBoundsInRoot().top - title
        assertTrue("the list follows the finger with resistance: $moved", moved > RvMotion.pullCommit && moved < FAR)
        val ticks = listOf(HapticFeedbackType.GestureThresholdActivate, HapticFeedbackType.Confirm, HapticFeedbackType.GestureThresholdActivate)
        assertEquals("the closing threshold ticks too", ticks, taps.kinds)
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(RvMotion.RETURN_MS * 2L)
        compose.onAllNodesWithTag(RV_PICKER).assertCountIs(0, "the picker has closed")
        assertEquals("nothing on close", ticks, taps.kinds)
    }

    @Test
    fun predictiveBackMovesThePageUpWithTheGesture() {
        app()
        open()
        val height = compose.onRoot().getBoundsInRoot().height
        compose.runOnIdle {
            back.dispatchOnBackStarted(BackEventCompat(EDGE_X, EDGE_Y, 0f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackProgressed(BackEventCompat(EDGE_X * 2, EDGE_Y, HALF, BackEventCompat.EDGE_LEFT))
        }
        compose.mainClock.advanceTimeByFrame()
        assertEquals("half the gesture, half the way up", (-height * HALF).value, pickerTop().value, NEAR)
        compose.runOnIdle { back.dispatchOnBackCancelled() }
        compose.mainClock.advanceTimeBy(RvMotion.REVEAL_MS * 2L)
        assertEquals("a cancel brings it down again", 0f, pickerTop().value, NEAR)
        assertEquals("with no second confirming tick", listOf(HapticFeedbackType.GestureThresholdActivate, HapticFeedbackType.Confirm), taps.kinds)
        compose.runOnIdle {
            back.dispatchOnBackStarted(BackEventCompat(EDGE_X, EDGE_Y, 0f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackProgressed(BackEventCompat(EDGE_X * 2, EDGE_Y, HALF, BackEventCompat.EDGE_LEFT))
        }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { back.onBackPressed() }
        compose.mainClock.advanceTimeBy(RvMotion.RETURN_MS * 2L)
        compose.onAllNodesWithTag(RV_PICKER).assertCountIs(0, "a committed back closes it")
    }

    @Test
    fun atAnimatorScaleZeroItSettlesAtOnce() {
        rvAnimatorScale(0f)
        app()
        val rest = heroTop()
        drag(activity(), SHORT_OF_IT)
        compose.mainClock.advanceTimeByFrame()
        assertEquals("a short pull is back at once", rest.value, heroTop().value, NEAR)
        drag(activity(), FAR, release = false)
        compose.mainClock.advanceTimeByFrame()
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.advanceTimeByFrame()
        assertEquals("a long one opens at once", 0f, pickerTop().value, NEAR)
        compose.runOnIdle { back.onBackPressed() }
        compose.mainClock.advanceTimeByFrame()
        compose.onAllNodesWithTag(RV_PICKER).assertCountIs(0, "back closes it at once")
        assertEquals("the threshold still ticks", HapticFeedbackType.GestureThresholdActivate, taps.kinds.first())
    }

    @Test
    fun closingDoesNotComposeThePickerEachFrame() {
        var compositions = 0
        lateinit var state: RvPullState
        compose.setContent {
            RvTheme(seedColorScheme(Seed.Cyan.argb, false), false) {
                state = rememberRvPullState(open = true)
                // As the sample's picker does, this one takes the motion's close and stretch.
                RvPullDown(state, activity = { Box(Modifier.fillMaxSize()) }) { motion ->
                    SideEffect { compositions++ }
                    Box(Modifier.fillMaxSize().clickable(onClick = motion.close).graphicsLayer { translationY = motion.stretch() })
                }
            }
        }
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeByFrame()
        val before = compositions
        compose.runOnIdle { state.close() }
        compose.mainClock.advanceTimeBy(RvMotion.RETURN_MS * 2L)
        assertEquals("closed", 0f, state.shown.value)
        assertTrue("the close moves the picker by its layer, not by composing it (${compositions - before} times)", compositions - before <= 1)
    }

    @Test
    fun aPickerComposedAheadIsHiddenUntilItOpens() {
        var composed = false
        lateinit var state: RvPullState
        compose.setContent {
            RvTheme(seedColorScheme(Seed.Cyan.argb, false), false) {
                state = rememberRvPullState()
                RvPullDown(state, activity = { Box(Modifier.fillMaxSize()) }) {
                    SideEffect { composed = true }
                    Box(Modifier.fillMaxSize().testTag(SHEET).clickable {})
                }
            }
        }
        compose.runOnIdle { state.warmUp() }
        compose.waitForIdle()
        assertTrue("composed ahead", composed)
        compose.onAllNodesWithTag(SHEET).assertCountIs(0, "and hidden from accessibility and touch")
        compose.runOnIdle { state.reveal() }
        compose.waitForIdle()
        compose.onAllNodesWithTag(SHEET).assertCountIs(1, "revealed, it is there")
    }

    @Test
    fun closingKeepsThePickerComposed() {
        var disposed = 0
        lateinit var state: RvPullState
        compose.setContent {
            RvTheme(seedColorScheme(Seed.Cyan.argb, false), false) {
                state = rememberRvPullState(open = true)
                RvPullDown(state, activity = { Box(Modifier.fillMaxSize()) }) {
                    DisposableEffect(Unit) { onDispose { disposed++ } }
                    Box(Modifier.fillMaxSize().testTag(SHEET))
                }
            }
        }
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { state.close() }
        compose.mainClock.advanceTimeBy(RvMotion.RETURN_MS * 2L)
        assertEquals("closed", 0f, state.shown.value)
        assertEquals("the close's last frame disposes nothing", 0, disposed)
        compose.onAllNodesWithTag(SHEET).assertCountIs(0, "closed, the picker is hidden")
    }

    @Test
    fun aPullComposesThePickerAheadSoItsRevealComposesNoRows() {
        app()
        drag(activity(), FAR, release = false)
        compose.mainClock.advanceTimeBy(HOLD_MS)
        compose.onAllNodesWithTag(RV_PICKER).assertCountIs(0, "composed while the finger pulls, the picker is hidden")
        activity().performTouchInput { up() }
        compose.mainClock.advanceTimeByFrame()
        assertEquals("the reveal's first frame has every row", RvData.nodes.size, rows())
    }

    @Test
    fun activitysSecondHoldsWhileThePullOrThePickerCoversIt() {
        var second by mutableIntStateOf(0)
        var progress by mutableFloatStateOf(0f)
        var shown = -1
        val look = RvPullLook({ progress }, null)
        compose.setContent { shown = rememberShownSecond({ second }, look) }
        compose.runOnIdle { second = 1 }
        compose.runOnIdle { assertEquals("uncovered, the run's second", 1, shown) }
        compose.runOnIdle {
            progress = 0.5f
            second = 2
        }
        compose.runOnIdle { assertEquals("covered, the second it had", 1, shown) }
        compose.runOnIdle { progress = 0f }
        compose.runOnIdle { assertEquals("back, it catches up", 2, shown) }
    }

    private fun rows(): Int = RvData.nodes.sumOf { compose.onAllNodes(hasText(it.name) and hasAnyAncestor(hasTestTag(RV_PICKER))).fetchSemanticsNodes().size }

    /** 活動's pull over a bare picker, its state in [pull]; returns the screen's height in pixels as laid out. */
    private fun sheet(): () -> Int {
        var height = 0
        compose.setContent {
            slop = with(LocalDensity.current) { LocalViewConfiguration.current.touchSlop.toDp() }
            CompositionLocalProvider(LocalHapticFeedback provides taps) {
                RvTheme(seedColorScheme(Seed.Cyan.argb, false), false) {
                    pull = rememberRvPullState()
                    RvPullDown(pull, activity = { Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).onSizeChanged { height = it.height }) }) {
                        Box(Modifier.fillMaxSize())
                    }
                }
            }
        }
        compose.mainClock.autoAdvance = false
        return { height }
    }

    private fun px(dp: Dp): Float = with(compose.density) { dp.toPx() }

    private fun app(options: RvMotionOptions = RvMotionOptions()) {
        compose.setContent {
            back = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            slop = with(LocalDensity.current) { LocalViewConfiguration.current.touchSlop.toDp() }
            CompositionLocalProvider(LocalHapticFeedback provides taps) { RvPreviewApp(options, RvSampleStart()) }
        }
        compose.mainClock.autoAdvance = false
    }

    private fun open() {
        drag(activity(), FAR)
        compose.mainClock.advanceTimeBy(RvMotion.REVEAL_MS * 2L)
    }

    private fun activity() = compose.onAllNodes(hasScrollAction()).onFirst()

    private fun picker() = compose.onNode(hasScrollAction() and hasAnyAncestor(hasTestTag(RV_PICKER)))

    /** 活動's 節點 pill. */
    private fun pill() = compose.onNode(hasText(rvText(R.string.rv_nodes_title)) and hasClickAction() and !hasAnyAncestor(hasTestTag(RV_PICKER)))

    private fun pickerTitle() = compose.onNode(hasText(rvText(R.string.rv_nodes_title)) and hasAnyAncestor(hasTestTag(RV_PICKER)))

    private fun heroTop(): Dp = compose.onNodeWithText(rvText(R.string.backend_connected) + SEPARATOR + rvText(R.string.rv_mode_rule)).getUnclippedBoundsInRoot().top

    private fun pickerTop(): Dp = compose.onNodeWithTag(RV_PICKER).getUnclippedBoundsInRoot().top

    /** Runs a drop frame by frame until it has rested, and returns the lowest its top came. */
    private fun lowestTop(): Dp {
        var lowest = -compose.onRoot().getBoundsInRoot().height
        repeat(DROP_FRAMES) {
            compose.mainClock.advanceTimeByFrame()
            if (compose.onAllNodesWithTag(RV_PICKER).fetchSemanticsNodes().isNotEmpty()) lowest = maxOf(lowest, pickerTop())
        }
        return lowest
    }

    /**
     * Drags [node] by [by] (down when positive) in small steps a frame apart; touches down at [startAt] first unless it is
     * null (the finger is already down), and when [release] rests [REST_MS] and lets go, so nothing carries on.
     */
    private fun drag(node: SemanticsNodeInteraction, by: Dp, release: Boolean = true, startAt: Dp? = START) {
        node.performTouchInput {
            if (startAt != null) down(Offset(centerX, startAt.toPx()))
            steps(by.toPx() / STEPS, STEPS, FRAME_MS)
            if (release) {
                advanceEventTime(REST_MS)
                up()
            }
        }
    }

    /** A quick flick of [by] in four moves [ms] apart. */
    private fun flick(node: SemanticsNodeInteraction, by: Dp, ms: Long) {
        node.performTouchInput {
            down(Offset(centerX, START.toPx()))
            steps(by.toPx() / FLICK_STEPS, FLICK_STEPS, ms)
            up()
        }
    }

    private fun TouchInjectionScope.steps(step: Float, count: Int, ms: Long) = repeat(count) { moveBy(Offset(0f, step), delayMillis = ms) }

    private companion object {
        val START = 300.dp
        val SHORT_OF_IT = 64.dp
        val FAR = 300.dp
        val FLING = 64.dp
        val FLICK = 20.dp
        const val STEPS = 20
        const val FRAME_MS = 16L

        /** Longer than the 40 ms after which a velocity tracker takes a finger for stopped. */
        const val REST_MS = 50L
        const val SHEET = "sheet"

        /** A finger held at the end of a pull long enough for the picker's rows to come in, a row a frame. */
        const val HOLD_MS = 1_500L
        const val FLICK_STEPS = 4

        /** 64 dp in 40 ms (1600 dp/s: projected well past the threshold) and 20 dp in 16 ms (inside the dead zone). */
        const val FLING_MS = 10L
        const val FLICK_MS = 4L
        const val NEAR = 1.5f

        /** Frames enough for a drop to land and rest: about a second. */
        const val DROP_FRAMES = 60
        const val EDGE_X = 10f
        const val EDGE_Y = 900f
        const val HALF = 0.5f
    }
}
