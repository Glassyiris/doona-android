package dev.doona.android.prototype.rv

import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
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
import androidx.compose.ui.unit.width
import androidx.compose.ui.util.lerp
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.designsystem.rv.RvPullDown
import dev.doona.android.designsystem.rv.RvPullLook
import dev.doona.android.designsystem.rv.RvPullState
import dev.doona.android.designsystem.rv.RvTheme
import dev.doona.android.designsystem.rv.SEPARATOR
import dev.doona.android.designsystem.rv.rememberRvPullState
import dev.doona.android.designsystem.rv.rvPullAnchor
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
 * 活動's pull-down to the node picker and back (brief rv-gestures G1, G2; pull4, Revolut's home pull), on a clock the
 * test drives: 活動 holds still and washes out as the finger travels, full at the threshold; short of it the wash springs
 * back in about the measured 167 ms; let go where momentum would carry it past the threshold (a long pull, or a flick
 * past the dead zone, or a tap on the pill) the picker's page grows out of 活動's 節點 pill, its centre fixed, a little
 * past full, and rests with one confirming tick; a flick up cancels a long pull;
 * the threshold ticks each time it is crossed outward; back, the system's predictive back and a pull down at the
 * picker's top take it back into the pill, with no tick; a touch catches it on its way; at animator scale 0 it settles at once.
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
    fun activityHoldsStillUnderThePull() {
        app()
        val rest = heroTop()
        drag(activity(), FAR, release = false)
        compose.mainClock.advanceTimeByFrame()
        assertEquals("活動 does not move with the finger", rest.value, heroTop().value, NEAR)
        compose.onAllNodesWithTag(RV_PICKER).assertCountIs(0, "nothing comes in while the finger is down")
    }

    @Test
    fun theWashFollowsTheFingerAndIsFullAtTheThreshold() {
        sheet()
        compose.runOnIdle { assertTrue("at rest nothing is drawn", !pull.drawn && pull.look == 0f) }
        // The touch slop is the only travel the pull does not follow.
        drag(activity(), RvMotion.pullDead + (RvMotion.pullCommit - RvMotion.pullDead) / 2 + slop, release = false)
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { assertEquals("half way from the dead zone to the threshold, half washed", HALF, pull.look, LOOK_NEAR) }
        drag(activity(), FAR, release = false, startAt = null)
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle {
            assertEquals("full past the threshold", 1f, pull.look)
            assertTrue("nothing opens while the finger is down", !pull.open && !pull.drawn)
        }
        assertEquals(listOf(HapticFeedbackType.GestureThresholdActivate), taps.kinds)
    }

    @Test
    fun thePickerGrowsOutOfActivitysNodesPill() {
        app()
        val anchor = anchor()
        assertTrue("a small pill: ${anchor.width}", anchor.width < width() / 2)
        drag(activity(), FAR)
        compose.mainClock.advanceTimeBy(RvMotion.REVEAL_MS / 4L)
        val half = bounds(RV_PICKER)
        with(compose.density) {
            val scale = half.width.toPx() / width()
            assertTrue("on its way: $scale", scale > anchor.width / width() && scale < 1f)
            assertEquals("the pill's centre is fixed across", anchor.center.x * (1f - scale), half.left.toPx(), NEAR)
            assertEquals("and down", anchor.center.y * (1f - scale), half.top.toPx(), NEAR)
        }
    }

    @Test
    fun aTapOnTheNodesPillOpensThePicker() {
        app()
        pill().performClick()
        compose.mainClock.advanceTimeBy(RvMotion.REVEAL_MS * 2L)
        assertEquals("open, the whole screen", width(), with(compose.density) { bounds(RV_PICKER).width.toPx() }, NEAR)
        assertEquals("one confirming tick once it rests", listOf(HapticFeedbackType.Confirm), taps.kinds)
    }

    @Test
    fun theOpenLandsALittlePastFullThenRests() {
        sheet()
        val center = anchor().center.x
        compose.runOnIdle { pull.reveal() }
        // Scaled about the pill's centre: the mark's left edge sits its scale times as far left of that centre.
        var largest = 0f
        repeat(SETTLE_FRAMES) {
            compose.mainClock.advanceTimeByFrame()
            largest = maxOf(largest, (center - px(bounds(MARK).left)) / (center - px(MARK_AT)))
        }
        assertTrue("a little past full: $largest", largest > 1f + OVER_SEEN && largest <= 1f + RvMotion.OPEN_OVER + SCALE_NEAR)
        assertEquals("then rests", px(MARK_AT), px(bounds(MARK).left), NEAR)
        assertEquals(listOf(HapticFeedbackType.Confirm), taps.kinds)
    }

    @Test
    fun theReleaseGrowsThePageOutOfThePill() {
        sheet()
        val anchor = anchor()
        drag(activity(), FAR)
        compose.mainClock.advanceTimeBy(RvMotion.REVEAL_MS / 4L)
        val screen = width()
        val half = bounds(SHEET)
        with(compose.density) {
            val scale = half.width.toPx() / screen
            assertTrue("on its way, between the pill's width and the screen's: $scale", scale > anchor.width / screen && scale < 1f)
            // Scaled about the pill's centre: that point stays where it is.
            assertEquals("the pill's centre is fixed across", anchor.center.x * (1f - scale), half.left.toPx(), NEAR)
            assertEquals("and down", anchor.center.y * (1f - scale), half.top.toPx(), NEAR)
        }
        compose.mainClock.advanceTimeBy(RvMotion.REVEAL_MS * 2L)
        val open = bounds(SHEET)
        assertEquals("open, the whole screen", 0f, open.left.value, NEAR)
        assertEquals(0f, open.top.value, NEAR)
        compose.runOnIdle { assertTrue("open, 活動 stays washed under it", pull.open && pull.look == 1f) }
        assertEquals("the threshold, then the rest", listOf(HapticFeedbackType.GestureThresholdActivate, HapticFeedbackType.Confirm), taps.kinds)
    }

    @Test
    fun aShortPullSpringsBackInAboutTheMeasuredTime() {
        sheet()
        drag(activity(), SHORT_OF_IT)
        compose.mainClock.advanceTimeBy(RvMotion.SNAP_MS / 3L)
        compose.runOnIdle { assertTrue("it takes its time", pull.look > 0f) }
        compose.mainClock.advanceTimeBy(RvMotion.SNAP_MS.toLong())
        compose.runOnIdle { assertTrue("back sharp, nothing open", pull.look == 0f && !pull.open && !pull.drawn) }
        assertEquals("no tick short of the threshold", emptyList<HapticFeedbackType>(), taps.kinds)
        // The picker is composed now, hidden round the pill: the next pull is still 活動's.
        drag(activity(), FAR, release = false)
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { assertEquals("a second pull washes 活動 out too", 1f, pull.look) }
    }

    @Test
    fun aPullLetGoStillMovingOpensShortOfTheThreshold() {
        sheet()
        // About 200 dp/s at the end: projected half a second on, past the threshold.
        drag(activity(), SHORT_OF_IT, release = false)
        activity().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(RvMotion.REVEAL_MS * 2L)
        compose.runOnIdle { assertTrue("momentum carries it open", pull.open && pull.shown.value == 1f) }
        assertEquals("the threshold was never reached; the rest ticks", listOf(HapticFeedbackType.Confirm), taps.kinds)
    }

    @Test
    fun aFlickUpCancelsAPullPastTheThreshold() {
        sheet()
        drag(activity(), FAR, release = false)
        activity().performTouchInput {
            steps(-FLING.toPx() / FLICK_STEPS, FLICK_STEPS, FLING_MS)
            up()
        }
        compose.mainClock.advanceTimeBy(RvMotion.RETURN_MS * 2L)
        compose.runOnIdle { assertTrue("thrown back up, it goes away: ${pull.look}", !pull.open && !pull.drawn && pull.look == 0f) }
    }

    @Test
    fun aFastFlingOpensShortOfTheThreshold() {
        sheet()
        flick(activity(), FLING, FLING_MS)
        compose.mainClock.advanceTimeBy(RvMotion.REVEAL_MS * 2L)
        compose.runOnIdle { assertTrue("a fling past the dead zone opens", pull.open && pull.shown.value == 1f) }
        assertEquals("the threshold was never reached; the rest ticks", listOf(HapticFeedbackType.Confirm), taps.kinds)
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
        compose.mainClock.advanceTimeBy(RvMotion.REVEAL_MS * 2L)
        compose.onAllNodesWithTag(RV_PICKER).assertCountIs(0, "back mid-reveal runs it back")
        assertEquals("turned round, it never rested open", listOf(HapticFeedbackType.GestureThresholdActivate), taps.kinds)
    }

    @Test
    fun aTouchWhileItComesInCatchesIt() {
        app()
        drag(activity(), FAR)
        compose.mainClock.advanceTimeBy(RvMotion.REVEAL_MS / 8L)
        compose.onRoot().performTouchInput { down(center) }
        compose.mainClock.advanceTimeByFrame()
        val caught = bounds(RV_PICKER).width
        compose.mainClock.advanceTimeBy(RvMotion.REVEAL_MS / 2L)
        assertEquals("a finger holds it where it was", caught.value, bounds(RV_PICKER).width.value, NEAR)
        drag(compose.onRoot(), -UP, startAt = null)
        compose.mainClock.advanceTimeBy(RvMotion.REVEAL_MS * 2L)
        compose.onAllNodesWithTag(RV_PICKER).assertCountIs(0, "pushed back up, it closes")
        assertEquals("caught, it never rested open", listOf(HapticFeedbackType.GestureThresholdActivate), taps.kinds)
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
        compose.mainClock.advanceTimeBy(RvMotion.REVEAL_MS * 2L)
        compose.onAllNodesWithTag(RV_PICKER).assertCountIs(0, "the picker has closed")
        assertEquals("nothing on close", ticks, taps.kinds)
    }

    @Test
    fun predictiveBackMovesThePageWithTheGesture() {
        app()
        val anchor = anchor()
        open()
        val screen = width()
        compose.runOnIdle {
            back.dispatchOnBackStarted(BackEventCompat(EDGE_X, EDGE_Y, 0f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackProgressed(BackEventCompat(EDGE_X * 2, EDGE_Y, HALF, BackEventCompat.EDGE_LEFT))
        }
        compose.mainClock.advanceTimeByFrame()
        val half = with(compose.density) { bounds(RV_PICKER).width.toPx() }
        assertEquals("half the gesture, half the way into the pill", lerp(anchor.width, screen, HALF), half, NEAR)
        compose.runOnIdle { back.dispatchOnBackCancelled() }
        compose.mainClock.advanceTimeBy(RvMotion.REVEAL_MS * 2L)
        assertEquals("a cancel opens it again", screen, with(compose.density) { bounds(RV_PICKER).width.toPx() }, NEAR)
        assertEquals("with no second confirming tick", listOf(HapticFeedbackType.GestureThresholdActivate, HapticFeedbackType.Confirm), taps.kinds)
        compose.runOnIdle {
            back.dispatchOnBackStarted(BackEventCompat(EDGE_X, EDGE_Y, 0f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackProgressed(BackEventCompat(EDGE_X * 2, EDGE_Y, HALF, BackEventCompat.EDGE_LEFT))
        }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { back.onBackPressed() }
        compose.mainClock.advanceTimeBy(RvMotion.REVEAL_MS * 2L)
        compose.onAllNodesWithTag(RV_PICKER).assertCountIs(0, "a committed back closes it")
    }

    @Test
    fun atAnimatorScaleZeroItSettlesAtOnce() {
        rvAnimatorScale(0f)
        sheet()
        drag(activity(), SHORT_OF_IT)
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { assertEquals("a short pull is back at once", 0f, pull.look) }
        drag(activity(), FAR, release = false)
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { assertEquals("the finger still drives the wash", 1f, pull.look) }
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { assertEquals("a long one opens at once", 1f, pull.shown.value) }
        compose.runOnIdle { back.onBackPressed() }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { assertTrue("back closes it at once", !pull.drawn && pull.shown.value == 0f) }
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

    /** 活動's pull over a bare picker tagged [SHEET], its state in [pull]. */
    private fun sheet() {
        compose.setContent {
            back = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            slop = with(LocalDensity.current) { LocalViewConfiguration.current.touchSlop.toDp() }
            CompositionLocalProvider(LocalHapticFeedback provides taps) {
                RvTheme(seedColorScheme(Seed.Cyan.argb, false), false) {
                    pull = rememberRvPullState()
                    RvPullDown(
                        pull,
                        activity = { look ->
                            Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                                Box(Modifier.padding(start = PILL_START, top = PILL_TOP).size(PILL_WIDTH, PILL_HEIGHT).rvPullAnchor(look).testTag(ANCHOR))
                            }
                        },
                    ) {
                        Box(Modifier.fillMaxSize().testTag(SHEET)) { Box(Modifier.padding(start = MARK_AT, top = MARK_AT).size(MARK_AT).testTag(MARK)) }
                    }
                }
            }
        }
        compose.mainClock.autoAdvance = false
    }

    private fun px(dp: Dp): Float = with(compose.density) { dp.toPx() }

    /** The screen's width in pixels. */
    private fun width(): Float = px(compose.onRoot().getBoundsInRoot().right)

    /** 活動's 節點 pill, or the bare sheet's stand-in tagged [ANCHOR]. */
    private fun pill() = compose.onNode(hasTestTag(ANCHOR) or (hasText(rvText(R.string.rv_nodes_title)) and hasClickAction() and !hasAnyAncestor(hasTestTag(RV_PICKER))))

    /** The pill in pixels, read at rest, before the pull grows it by [RvMotion.ANCHOR_GROW]. */
    private fun anchor(): Rect = with(compose.density) {
        val pill = pill().getBoundsInRoot()
        Rect(pill.left.toPx(), pill.top.toPx(), pill.right.toPx(), pill.bottom.toPx())
    }

    private fun pickerTitle() = compose.onNode(hasText(rvText(R.string.rv_nodes_title)) and hasAnyAncestor(hasTestTag(RV_PICKER)))

    /** Where [tag] is drawn, its layer's scale included: the unclipped bounds keep its unscaled size. */
    private fun bounds(tag: String) = compose.onNodeWithTag(tag).getBoundsInRoot()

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

    private fun heroTop(): Dp = compose.onNodeWithText(rvText(R.string.backend_connected) + SEPARATOR + rvText(R.string.rv_mode_rule)).getUnclippedBoundsInRoot().top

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
        const val ANCHOR = "anchor"

        /** A mark on the bare sheet, [MARK_AT] in from its top left, that shows the sheet's drawn scale. */
        const val MARK = "mark"
        val MARK_AT = 24.dp

        /** Frames for the open's spring to come to rest; [OVER_SEEN] past full is plainly an overshoot, not rounding. */
        const val SETTLE_FRAMES = 40
        const val OVER_SEEN = 0.005f
        const val SCALE_NEAR = 0.002f

        /** The sheet's stand-in for the pill: Revolut's Accounts pill's size, off the screen's centre. */
        val PILL_START = 120.dp
        val PILL_TOP = 340.dp
        val PILL_WIDTH = 105.dp
        val PILL_HEIGHT = 40.dp

        /** A finger held at the end of a pull long enough for the picker's rows to come in, a row a frame. */
        const val HOLD_MS = 1_500L
        const val FLICK_STEPS = 4

        /** 64 dp in 40 ms (1600 dp/s: projected well past the threshold) and 20 dp in 16 ms (inside the dead zone). */
        const val FLING_MS = 10L
        const val FLICK_MS = 4L
        const val NEAR = 1.5f

        /** Within a step of the finger's 20: the wash at a point of the pull. */
        const val LOOK_NEAR = 0.03f

        /** Far enough up from the screen's middle to take a caught page under half way out. */
        val UP = 420.dp

        const val EDGE_X = 10f
        const val EDGE_Y = 900f
        const val HALF = 0.5f
    }
}
