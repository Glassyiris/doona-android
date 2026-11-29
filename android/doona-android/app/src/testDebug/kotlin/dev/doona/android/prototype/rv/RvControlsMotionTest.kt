package dev.doona.android.prototype.rv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import dev.doona.android.R
import dev.doona.android.designsystem.rv.Rv
import dev.doona.android.designsystem.rv.RvBannerSlot
import dev.doona.android.designsystem.rv.RvCard
import dev.doona.android.designsystem.rv.RvCheckRow
import dev.doona.android.designsystem.rv.RvColorChoice
import dev.doona.android.designsystem.rv.RvFilterChip
import dev.doona.android.designsystem.rv.RvIconDisc
import dev.doona.android.designsystem.rv.RvMeterTrack
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.designsystem.rv.RvNavEnd
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvNoticeKind
import dev.doona.android.designsystem.rv.RvProgress
import dev.doona.android.designsystem.rv.RvRadio
import dev.doona.android.designsystem.rv.RvRangeRow
import dev.doona.android.designsystem.rv.RvRow
import dev.doona.android.designsystem.rv.RvSegmented
import dev.doona.android.designsystem.rv.RvSpace
import dev.doona.android.designsystem.rv.RvStatsDots
import dev.doona.android.designsystem.rv.RvTextField
import dev.doona.android.testing.drawFully
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * The library's controls changing state, on a clock the test drives (motion wave A, mo-controls):
 * - `proto-rv-controls-frames-light`: from rest, every control turns at once (a banner and a field's error come, a row's
 *   value gives way to the busy bar, the segmented pill slides to a wider part, a range chip and the radios, the check,
 *   the accent ring and the page dots change, a chip's label changes, the bars fill), at the frames' times.
 * - `proto-rv-controls-swap-frames-light`: another banner and another error take the place of the first ones; the
 *   banner's card and the message's row stay, their words fade through.
 * Then, as behaviour: a bar's screen reader value is the new one at once while its fill moves, and switching
 * animations off midway lands every part at its target.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class RvControlsMotionTest : MotionDurationScale {
    override var scaleFactor by mutableFloatStateOf(1f)

    @get:Rule
    val compose = createComposeRule(effectContext = this)

    private var step by mutableIntStateOf(0)

    @After
    fun animatorScaleBack() = rvAnimatorScale(1f)

    @Test
    fun controlsTurn() = strip(to = 1, name = "controls")

    @Test
    fun aNoticeAndAnErrorGiveWayToOthers() {
        step = 1
        strip(to = 2, name = "controls-swap")
    }

    @Test
    fun aBarSaysItsNewValueAtOnceWhileItsFillMoves() {
        show()
        compose.mainClock.autoAdvance = false
        turn(1)
        compose.mainClock.advanceTimeBy(RvMotion.MOVE_MS / 2L)
        val bar = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo) and hasAnyAncestor(hasTestTag(PROGRESS))
        val info = compose.onNode(bar, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals("the screen reader hears the new value", FULL, info.current, EPSILON)
        val midway = filled(compose.onNodeWithTag(PROGRESS, useUnmergedTree = true).captureToImage())
        assertTrue("the fill is on its way ($midway)", midway in (EMPTY + EPSILON)..(FULL - EPSILON))
    }

    @Test
    fun animationsTurnedOffMidwayLandAtTheTarget() {
        show()
        compose.mainClock.autoAdvance = false
        turn(1)
        compose.mainClock.advanceTimeBy(RvMotion.FADE_MS / 2L)
        rvAnimatorScale(0f)
        scaleFactor = 0f
        compose.mainClock.advanceTimeBy(FRAMES_MS)
        val landed = compose.onNodeWithTag(BELOW).fetchSemanticsNode().boundsInRoot.top
        assertEquals("the bar is full", FULL, filled(compose.onNodeWithTag(PROGRESS, useUnmergedTree = true).captureToImage()), PIXEL_SHARE)
        compose.mainClock.advanceTimeBy(SETTLED_MS)
        assertEquals("the banner and the error stand at their full height", compose.onNodeWithTag(BELOW).fetchSemanticsNode().boundsInRoot.top, landed, 0.5f)
    }

    /** From [step] at rest to [to], frames at [AT] ms. */
    private fun strip(to: Int, name: String) {
        show()
        compose.mainClock.autoAdvance = false
        val clock = compose.mainClock
        val bottom = compose.onNodeWithTag(BELOW).fetchSemanticsNode().boundsInRoot.bottom.toInt()
        val frames = mutableListOf("rest" to capture())
        turn(to)
        val start = clock.currentTime
        AT.forEach { at ->
            clock.advanceTimeBy(start + at - clock.currentTime)
            frames += "+${clock.currentTime - start} ms" to capture()
        }
        // The banner and the error push what follows down: crop under where the end frame's controls end.
        val end = compose.onNodeWithTag(BELOW).fetchSemanticsNode().boundsInRoot.bottom.toInt()
        rvStrip(frames, maxOf(bottom, end), dark = false).captureRoboImage("$SHOTS/proto-rv-$name-frames-light.png")
    }

    /** Sets [step] and lets the composition see it now, not at the next idle wait: the clock starts at the change. */
    private fun turn(to: Int) {
        step = to
        Snapshot.sendApplyNotifications()
    }

    private fun show() = compose.rvContent(dark = false, gesture = false) { Controls(step) }

    private fun capture(): ImageBitmap {
        compose.drawFully()
        return compose.onRoot().captureToImage()
    }

    /** The share of [bar]'s middle row in the fill's colour. */
    private fun filled(bar: ImageBitmap): Float {
        val pixels = bar.toPixelMap()
        val y = bar.height / 2
        val ink = (0 until bar.width).count { close(pixels[it, y], positive) }
        return ink.toFloat() / bar.width
    }

    private fun close(a: Color, b: Color) = abs(a.red - b.red) + abs(a.green - b.green) + abs(a.blue - b.blue) < COLOUR_NEAR

    private var positive = Color.Unspecified

    @Composable
    private fun Controls(step: Int) {
        positive = Rv.colors.positive
        val on = step > 0
        Column(Modifier.fillMaxWidth().padding(top = RvSpace.gutter)) {
            RvBannerSlot(notice(step))
            Column(Modifier.padding(horizontal = RvSpace.gutter), verticalArrangement = Arrangement.spacedBy(RvSpace.cardGap)) {
                RvCard {
                    RvRow({ RvIconDisc(R.drawable.rv_sym_rule) }, TITLE, null, onClick = {}) { RvNavEnd(value = if (on) null else VALUE, busy = on) }
                    RvCheckRow({ RvIconDisc(R.drawable.rv_sym_apps) }, TITLE, null, on, {})
                }
                RvTextField("", {}, LABEL, error = ERRORS.getOrNull(step - 1))
                RvSegmented(SEGMENTS, if (on) 1 else 0, {})
                RvRangeRow(RANGES, if (on) 2 else 0, {})
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(RvSpace.cardGap)) {
                    RvFilterChip(if (on) CHIP_ON else CHIP_OFF, {})
                    RvRadio(on)
                    RvRadio(!on)
                    RvColorChoice(Rv.colors.positive, TITLE, on, enabled = true, onClick = {})
                    RvColorChoice(Rv.colors.error, TITLE, !on, enabled = true, onClick = {})
                }
                RvStatsDots(DOTS, if (on) DOTS - 1 else 0)
                Box(Modifier.testTag(PROGRESS)) { RvProgress(if (on) FULL else EMPTY) }
                RvMeterTrack(if (on) METER_ON else METER_OFF, Rv.colors.positive, Modifier.testTag(BELOW))
            }
        }
    }

    private fun notice(step: Int) = when (step) {
        0 -> null
        1 -> RvNotice(RvNoticeKind.Error, NOTICE_TITLE, NOTICE_REASON, rvText(R.string.rv_retry), {})
        else -> RvNotice(RvNoticeKind.Warning, NOTICE_OTHER, null, rvText(R.string.rv_retry), {})
    }

    private companion object {
        val SHOTS = System.getProperty("doona.shots") ?: "src/test/screenshots"
        const val PROGRESS = "progress"
        const val BELOW = "below"

        /** After the change: the old words gone, the new ones coming, halfway, the fades done, the rows and the bars done. */
        val AT = listOf(48L, 100L, 160L, 300L, 500L)
        const val FRAMES_MS = 32L
        const val SETTLED_MS = 1_000L
        const val EMPTY = 0.2f
        const val FULL = 0.8f
        const val METER_OFF = 0.3f
        const val METER_ON = 0.9f
        const val EPSILON = 0.01f

        /** A rounded end's antialiased pixels, as a share of the bar. */
        const val PIXEL_SHARE = 0.03f
        const val COLOUR_NEAR = 0.06f
        const val DOTS = 3
        const val TITLE = "規則"
        const val VALUE = "預設"
        const val LABEL = "連結"
        const val CHIP_OFF = "今天"
        const val CHIP_ON = "最近 7 天"
        const val NOTICE_TITLE = "無法讀取設定"
        const val NOTICE_REASON = "核心沒有回應，稍後再試。"
        const val NOTICE_OTHER = "沒有網路連線"
        val ERRORS = listOf("連結的格式不對", "這個節點已經在清單中")
        val SEGMENTS = listOf("全部", "TCP/UDP 與其他")
        val RANGES = listOf("1 小時", "24 小時", "7 天")
    }
}
