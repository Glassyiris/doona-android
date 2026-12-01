package dev.doona.android.designsystem.rv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import dev.doona.android.R
import dev.doona.android.prototype.rv.rvAnimatorScale
import dev.doona.android.prototype.rv.rvContent
import dev.doona.android.prototype.rv.rvSame
import dev.doona.android.prototype.rv.rvStrip
import dev.doona.android.testing.drawFully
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

/**
 * The press every control shows (mo-press; the owner on mo7: 「點擊按鈕沒看到動畫呀」), on a clock the test drives:
 * - `proto-rv-press-{pill,round,primary,row}-frames-light`: a quick tap (the finger up [TAP_MS] after the down), then a
 *   press held [HOLD_MS] and let go, at the frames' times. A control shrinks and springs back a little past its size; a
 *   row does not shrink, and its highlight stays at least [RvMotion.PRESS_HOLD_MS] and fades out.
 * Then, as behaviour: a [TAP_MS] tap reaches the pressed scale and holds it to [RvMotion.PRESS_HOLD_MS] before it springs
 * back past its size; a row's highlight outlives the tap; with animations off nothing shrinks.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class RvPressMotionTest : MotionDurationScale {
    override var scaleFactor by mutableFloatStateOf(1f)

    @get:Rule
    val compose = createComposeRule(effectContext = this)

    @After
    fun animatorScaleBack() = rvAnimatorScale(1f)

    @Test
    fun framesPill() = strip(PILL)

    @Test
    fun framesRoundButton() = strip(ROUND)

    @Test
    fun framesPrimaryButton() = strip(PRIMARY)

    @Test
    fun framesRow() = strip(ROW)

    @Test
    fun aQuickTapReachesThePressedScaleBeforeItSpringsBack() {
        show()
        val pill = pressable(PILL)
        val rest = pill.width()
        val start = compose.mainClock.currentTime
        pill.performTouchInput { down(center) }
        val scales = (STEP_MS..SETTLED_MS step STEP_MS).map { t ->
            advance(start, t)
            if (t == TAP_MS) pill.performTouchInput { up() }
            t to pill.width() / rest
        }
        val held = scales.last { it.first <= RvMotion.PRESS_HOLD_MS }.second
        assertEquals("pressed still at ${RvMotion.PRESS_HOLD_MS} ms, though the finger left at $TAP_MS", RvMotion.PRESS_SCALE, held, NEAR)
        val over = scales.filter { it.first > RvMotion.PRESS_HOLD_MS }.maxOf { it.second }
        assertTrue("it springs back a little past its size: $over", over > 1f + OVER)
        assertEquals("then rests at its size", 1f, scales.last().second, NEAR)
    }

    @Test
    fun aRowsHighlightOutlivesAQuickTap() {
        show()
        val rest = capture(ROW)
        val row = pressable(ROW)
        val start = compose.mainClock.currentTime
        row.performTouchInput { down(center) }
        advance(start, TAP_MS)
        row.performTouchInput { up() }
        advance(start, ROW_SEEN_MS)
        assertFalse("the highlight is still there $ROW_SEEN_MS ms after the down", rvSame(rest, capture(ROW)))
        advance(start, SETTLED_MS)
        assertTrue("then it is gone", rvSame(rest, capture(ROW)))
    }

    @Test
    fun withAnimationsOffNothingShrinks() {
        rvAnimatorScale(0f)
        show()
        val round = pressable(ROUND)
        val rest = round.width()
        round.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(RvMotion.PRESS_MS.toLong())
        assertEquals("the state layer alone shows the press", 1f, round.width() / rest, NEAR)
        round.performTouchInput { cancel() }
    }

    /** [tag]'s control: a tap, then a held press, each from rest, as one strip. */
    private fun strip(tag: String) {
        show()
        val frames = mutableListOf("rest" to capture(tag))
        frames += press(tag, TAP_AT, TAP_MS, "")
        compose.mainClock.advanceTimeBy(SETTLED_MS)
        frames += press(tag, HOLD_AT, HOLD_MS, "held ")
        rvStrip(frames, frames.first().second.height, dark = false).captureRoboImage("$SHOTS/proto-rv-press-$tag-frames-light.png")
    }

    /** Frames at [times] ms after a down on [tag]'s control, the finger up at [upAt]; a frame at or after it is marked ↑. */
    private fun press(tag: String, times: List<Long>, upAt: Long, label: String): List<Pair<String, ImageBitmap>> {
        val node = pressable(tag)
        val start = compose.mainClock.currentTime
        node.performTouchInput { down(center) }
        var held = true
        return times.map { t ->
            if (held && t >= upAt) {
                advance(start, upAt)
                node.performTouchInput { up() }
                held = false
            }
            advance(start, t)
            "$label${if (held) "" else "↑"}+$t" to capture(tag)
        }
    }

    /** Moves the clock to [at] ms after [start], exactly: frames still come on the clock's 16 ms. */
    private fun advance(start: Long, at: Long) {
        val by = start + at - compose.mainClock.currentTime
        if (by > 0) compose.mainClock.advanceTimeBy(by, ignoreFrameDuration = true)
    }

    private fun pressable(tag: String) = compose.onNode(hasClickAction() and hasAnyAncestor(hasTestTag(tag)))

    private fun capture(tag: String): ImageBitmap {
        compose.drawFully()
        return compose.onNodeWithTag(tag).captureToImage()
    }

    /** The control's width on screen: the bounds in root carry the layer's scale. */
    private fun SemanticsNodeInteraction.width() = getBoundsInRoot().let { it.right - it.left }.value

    private fun show() {
        compose.rvContent(dark = false, gesture = false) {
            Column(Modifier.padding(RvSpace.gutter), verticalArrangement = Arrangement.spacedBy(RvSpace.cardGap)) {
                Box(Modifier.testTag(PILL).padding(PAD)) { RvFilterChip(CHIP, {}) }
                Box(Modifier.testTag(ROUND).padding(PAD)) { RvRoundButton(R.drawable.rv_sym_rule, CHIP, {}) }
                Box(Modifier.testTag(PRIMARY).width(WIDE).padding(PAD)) { RvPrimaryButton(CHIP, {}) }
                Box(Modifier.testTag(ROW).width(WIDE).padding(PAD)) { RvCard { RvRow({ RvIconDisc(R.drawable.rv_sym_rule) }, TITLE, null, onClick = {}) { RvNavEnd() } } }
            }
        }
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeByFrame()
    }

    private companion object {
        val SHOTS = System.getProperty("doona.shots") ?: "src/test/screenshots"
        const val PILL = "pill"
        const val ROUND = "round"
        const val PRIMARY = "primary"
        const val ROW = "row"
        val PAD = 12.dp
        val WIDE = 280.dp
        const val CHIP = "最近 7 天"
        const val TITLE = "規則"

        /** The quick tap's finger is down this long; the held press's this long. */
        const val TAP_MS = 40L
        const val HOLD_MS = 300L

        /** Frames after the down: rising, at the hold's end, springing back past the size, at rest. */
        val TAP_AT = listOf(16L, 40L, 64L, 96L, 128L, 176L, 240L, 400L)
        val HOLD_AT = listOf(96L, 300L, 332L, 364L, 428L, 700L)

        /** A row's highlight, held 90 ms and fading over 150 ms, is still partly there now. */
        const val ROW_SEEN_MS = 200L
        const val STEP_MS = 8L
        const val SETTLED_MS = 800L
        const val NEAR = 0.004f

        /** The return's overshoot is about 9 % of the way (0.4 % of the size); this much of it is past doubt. */
        const val OVER = 0.001f
    }
}
