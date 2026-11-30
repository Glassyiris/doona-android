package dev.doona.android.prototype.rv

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import dev.doona.android.R
import dev.doona.android.designsystem.rv.Rv
import dev.doona.android.designsystem.rv.RvCard
import dev.doona.android.designsystem.rv.RvCheckRow
import dev.doona.android.designsystem.rv.RvEditPart
import dev.doona.android.designsystem.rv.RvFadeThrough
import dev.doona.android.designsystem.rv.RvIconDisc
import dev.doona.android.designsystem.rv.RvInputContent
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.designsystem.rv.RvNavEnd
import dev.doona.android.designsystem.rv.RvPrimaryButton
import dev.doona.android.designsystem.rv.RvRangeRow
import dev.doona.android.designsystem.rv.RvRowRemove
import dev.doona.android.designsystem.rv.RvSegmented
import dev.doona.android.designsystem.rv.RvSettingsRow
import dev.doona.android.designsystem.rv.RvSkeletonFade
import dev.doona.android.designsystem.rv.RvSpace
import dev.doona.android.designsystem.rv.RvText
import dev.doona.android.designsystem.rv.rvRowPress
import dev.doona.android.designsystem.rv.rvRowSelect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The shared components' motion and haptics (mo-shared), on a clock the test drives:
 * - `proto-rv-primary-enable-frames-light`: a disabled primary button turns enabled, its fill and its shadow turning.
 * - `proto-rv-edit-frames-light`: a settings card enters edit mode: each row's remove control grows in from the row's
 *   end as its value gives way beside it; the row the list keeps grows its empty place.
 * Then, as behaviour: leaving edit mode brings the values back; a fade to a taller or a shorter content, and a skeleton
 * giving way to shorter content, move what follows over [RvMotion.MOVE_MS], one that keeps the height moves nothing; a
 * new radio row, segment or range chip ticks, a check row toggles on and off, and both of the input sheet's saves
 * confirm.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class RvSharedMotionTest {
    @get:Rule
    val compose = createComposeRule()

    private val taps = RvTaps()
    private var on by mutableStateOf(false)
    private var pick by mutableIntStateOf(0)
    private var saved = 0

    @Test
    fun aPrimaryButtonTurnsEnabled() = strip("primary-enable", BUTTON_AT) { Button() }

    @Test
    fun aListEntersEditMode() = strip("edit", EDIT_AT) { EditCard() }

    @Test
    fun aListLeavingEditModeBringsItsValuesBack() {
        on = true
        show { EditCard() }
        assertEquals("in edit mode the values give way", 0, compose.rvCount(VALUE))
        compose.rvChange { on = false }
        compose.mainClock.advanceTimeBy(RvMotion.MOVE_MS / 2L)
        assertTrue("the controls are on their way out", compose.rvTagged(RvEditPart.REMOVE) > 0)
        compose.mainClock.advanceTimeBy(SETTLED_MS)
        assertEquals("then they are gone", 0, compose.rvTagged(RvEditPart.REMOVE))
        assertEquals("and each row's value is back", TITLES.size, compose.rvCount(VALUE))
    }

    @Test
    fun aFadeToATallerOrAShorterContentMovesWhatFollows() {
        show { Swap(tall = true) }
        val short = below()
        compose.rvChange { on = true }
        compose.mainClock.advanceTimeBy(RvMotion.MOVE_MS / 2L)
        val down = below()
        compose.mainClock.advanceTimeBy(SETTLED_MS)
        val tall = below()
        assertTrue("taller, what follows is on its way down: $down between $short and $tall", down > short + NEAR && down < tall - NEAR)
        compose.rvChange { on = false }
        compose.mainClock.advanceTimeBy(RvMotion.FADE_MS + RvMotion.MOVE_MS / 2L)
        val up = below()
        assertTrue("shorter, it is on its way back up: $up between $short and $tall", up > short + NEAR && up < tall - NEAR)
        compose.mainClock.advanceTimeBy(SETTLED_MS)
        assertEquals(short, below(), NEAR)
    }

    @Test
    fun aFadeThatKeepsTheHeightMovesNothing() {
        show { Swap(tall = false) }
        val rest = below()
        compose.rvChange { on = true }
        repeat(STEPS) {
            compose.mainClock.advanceTimeBy(RvMotion.FADE_MS / 2L)
            assertEquals("frame $it", rest, below(), 0f)
        }
    }

    @Test
    fun aSkeletonGivingWayToShorterContentMovesWhatFollowsUp() {
        show {
            Column {
                RvSkeletonFade(!on, { Box(Modifier.size(WIDE, TALL)) }) { Box(Modifier.size(WIDE, SHORT)) }
                Spacer(Modifier.size(SHORT).testTag(BELOW))
            }
        }
        val skeleton = below()
        compose.rvChange { on = true }
        compose.mainClock.advanceTimeBy(RvMotion.HERO_FADE_MS + RvMotion.MOVE_MS / 2L)
        val up = below()
        compose.mainClock.advanceTimeBy(SETTLED_MS)
        val content = below()
        assertTrue("on its way up: $up between $content and $skeleton", up > content + NEAR && up < skeleton - NEAR)
    }

    @Test
    fun aNewChoiceTicksAndTheChosenOneDoesNot() {
        show(paused = false) {
            Column {
                RvSegmented(SEGMENTS, pick, { pick = it })
                RvRangeRow(RANGES, pick, { pick = it })
                RADIOS.forEachIndexed { i, label -> Box(Modifier.rvRowSelect(i == pick, { pick = i })) { RvText(label, Rv.type.rowTitle) } }
            }
        }
        compose.onNodeWithText(SEGMENTS[1]).performClick()
        compose.onNodeWithText(RANGES[1]).performClick()
        compose.onNodeWithText(RANGES[2]).performClick()
        compose.onNodeWithText(RADIOS[2]).performClick()
        compose.onNodeWithText(RADIOS[0]).performClick()
        val tick = HapticFeedbackType.SegmentTick
        assertEquals("a segment, a range chip and a radio row each tick on a new choice only", listOf(tick, tick, tick), taps.kinds)
        assertEquals(0, pick)
    }

    @Test
    fun aCheckRowIsFeltOnAndOff() {
        show(paused = false) { RvCheckRow({ RvIconDisc(R.drawable.rv_sym_apps) }, TITLES[0], null, on, { on = it }) }
        compose.onNodeWithText(TITLES[0]).performClick()
        compose.onNodeWithText(TITLES[0]).performClick()
        assertEquals(listOf(HapticFeedbackType.ToggleOn, HapticFeedbackType.ToggleOff), taps.kinds)
    }

    @Test
    fun bothOfTheInputSheetsSavesConfirm() {
        show(paused = false) {
            Column { RvInputContent(TITLES[0], VALUE, {}, { saved++ }, {}, VALUE, VALUE, null, KeyboardType.Text) }
        }
        compose.onNode(hasSetTextAction()).performClick()
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.onNodeWithText(rvText(R.string.rv_save)).performClick()
        assertEquals(2, saved)
        assertEquals(listOf(HapticFeedbackType.Confirm, HapticFeedbackType.Confirm), taps.kinds)
    }

    /** From rest to [on], frames at [at] ms, cropped under [BELOW]. */
    private fun strip(name: String, at: List<Long>, content: @Composable () -> Unit) {
        show(content = content)
        val clock = compose.mainClock
        val frames = mutableListOf("rest" to compose.rvCapture())
        compose.rvChange { on = true }
        val start = clock.currentTime
        at.forEach {
            clock.advanceTimeBy(start + it - clock.currentTime)
            frames += "+${clock.currentTime - start} ms" to compose.rvCapture()
        }
        val bottom = compose.onNodeWithTag(BELOW).fetchSemanticsNode().boundsInRoot.bottom.toInt()
        rvStrip(frames, bottom, dark = false).captureRoboImage("$SHOTS/proto-rv-$name-frames-light.png")
    }

    private fun show(paused: Boolean = true, content: @Composable () -> Unit) {
        compose.rvContent(dark = false, gesture = false) { CompositionLocalProvider(LocalHapticFeedback provides taps, content = content) }
        compose.mainClock.autoAdvance = !paused
    }

    /** The top of what follows the part under test, in px. */
    private fun below(): Float = compose.onNodeWithTag(BELOW).fetchSemanticsNode().boundsInRoot.top

    @Composable
    private fun Button() {
        Column(Modifier.fillMaxWidth().padding(RvSpace.gutter)) {
            RvPrimaryButton(TITLES[0], {}, enabled = on)
            Spacer(Modifier.fillMaxWidth().height(RvSpace.gutter).testTag(BELOW))
        }
    }

    /** A settings card whose rows end in a value, the last one a row the list keeps. */
    @Composable
    private fun EditCard() {
        Column(Modifier.fillMaxWidth().padding(RvSpace.gutter)) {
            RvCard {
                TITLES.forEachIndexed { i, title ->
                    val remove = if (on) RvRowRemove(if (i == TITLES.lastIndex) null else ({})) else null
                    RvSettingsRow(title, Modifier.rvRowPress(Role.Button, {}), R.drawable.rv_sym_rule, remove = remove, trailing = { RvNavEnd(value = VALUE) })
                }
            }
            Spacer(Modifier.fillMaxWidth().height(RvSpace.gutter).testTag(BELOW))
        }
    }

    /** A fade from a short box to a [tall] one, or to another of the same height but wider, over what follows. */
    @Composable
    private fun Swap(tall: Boolean) {
        Column {
            RvFadeThrough(on, "swap") { if (!it) Box(Modifier.size(SHORT)) else Box(Modifier.size(WIDE, if (tall) TALL else SHORT)) }
            Spacer(Modifier.size(SHORT).testTag(BELOW))
        }
    }

    private companion object {
        val SHOTS = System.getProperty("doona.shots") ?: "src/test/screenshots"
        const val BELOW = "below"

        /** The button's spring settles in about 110 ms; the edit list's change takes [RvMotion.MOVE_MS]. */
        val BUTTON_AT = listOf(16L, 32L, 64L, 100L, 200L)
        val EDIT_AT = listOf(50L, 100L, 200L, 300L, 450L)
        const val SETTLED_MS = 1_000L
        const val STEPS = 6
        const val NEAR = 1f
        val SHORT = 40.dp
        val TALL = 160.dp
        val WIDE = 120.dp
        const val VALUE = "8.8.8.8"
        val TITLES = listOf("DNS 規則", "DNS 伺服器", "其餘查詢")
        val SEGMENTS = listOf("全部", "TCP/UDP")
        val RANGES = listOf("1 小時", "24 小時", "7 天")
        val RADIOS = listOf("跟隨系統", "淺色", "深色")
    }
}
