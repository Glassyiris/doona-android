package dev.doona.android.prototype.rv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.captureRoboImage
import dev.doona.android.designsystem.rv.RvCard
import dev.doona.android.designsystem.rv.RvFigure
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.designsystem.rv.RvPrimaryButton
import dev.doona.android.designsystem.rv.RvSpace
import dev.doona.android.designsystem.rv.RvStatRow
import dev.doona.android.feature.stats.RvDayTile
import dev.doona.android.feature.stats.RvDayTileCard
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
 * The busy pill and the fading figures of motion lane mo-chart, on a clock the test drives:
 * - `proto-rv-busy-value-frames-light`: 查詢 starts its query (its label fades through to the busy bar RvAction shows, the
 *   pill keeping its place and fill) while a Key stats total grows (the old figure cross-fades to the new one).
 * - Behaviour: a busy pill is not disabled and takes no second tap; the same figure does not fade and a new one is read
 *   alone; animations turned off midway land at the target; a 統計 tile cross-fades only for another range.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class RvBusyValueMotionTest : MotionDurationScale {
    override var scaleFactor by mutableFloatStateOf(1f)

    @get:Rule
    val compose = createComposeRule(effectContext = this)

    private var busy by mutableStateOf(false)
    private var total by mutableStateOf(BEFORE)
    private var clicks = 0

    @After
    fun animatorScaleBack() = rvAnimatorScale(1f)

    @Test
    fun aQueryStartsAndATotalGrows() {
        show()
        compose.mainClock.autoAdvance = false
        val clock = compose.mainClock
        val frames = mutableListOf("rest" to capture())
        busy = true
        total = AFTER
        Snapshot.sendApplyNotifications()
        val start = clock.currentTime
        AT.forEach { at ->
            clock.advanceTimeBy(start + at - clock.currentTime)
            frames += "+${clock.currentTime - start} ms" to capture()
        }
        val bottom = compose.onNodeWithTag(PARTS).fetchSemanticsNode().boundsInRoot.bottom.toInt() + PAD
        rvStrip(frames, bottom, dark = false).captureRoboImage("$SHOTS/proto-rv-busy-value-frames-light.png")
    }

    @Test
    fun aBusyPillIsNotDisabledAndTakesNoSecondTap() {
        busy = true
        show()
        val pill = compose.onNode(hasText(QUERY) and hasClickAction())
        pill.assertIsEnabled().performClick()
        assertEquals("no second query", 0, clicks)
        val bar = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
        assertEquals("it reads as busy", 1, compose.onAllNodes(bar, useUnmergedTree = true).fetchSemanticsNodes().size)
        busy = false
        compose.waitForIdle()
        pill.performClick()
        assertEquals("done, it queries again", 1, clicks)
    }

    @Test
    fun theSameFigureStaysAndANewOneIsReadAlone() {
        show()
        compose.mainClock.autoAdvance = false
        val rest = capture()
        total = String(BEFORE.toCharArray())
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(RvMotion.FADE_MS / 2L)
        assertTrue("the same figure does not fade", same(rest, capture()))
        total = AFTER
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(RvMotion.FADE_MS / 2L)
        assertFalse("a new figure fades", same(rest, capture()))
        compose.onAllNodes(hasText(BEFORE, substring = true)).assertCountIs(0, "the old figure is drawn, not read")
        compose.onAllNodes(hasText(AFTER, substring = true)).assertCountIs(1, "the new one is read")
    }

    @Test
    fun animationsTurnedOffMidwayLandAtTheTarget() {
        show()
        compose.mainClock.autoAdvance = false
        busy = true
        total = AFTER
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(RvMotion.FADE_MS / 2L)
        rvAnimatorScale(0f)
        scaleFactor = 0f
        compose.mainClock.advanceTimeBy(FRAMES_MS)
        val landed = capture()
        compose.mainClock.advanceTimeBy(SETTLED_MS)
        assertTrue("the pill and the figure stand at their target", same(landed, capture()))
    }

    /** 下載's tile: new hours of the same range draw in place; another range's bars cross-fade over the old ones. */
    @Test
    fun aTileFadesOnlyForAnotherRange() {
        var tile by mutableStateOf(tile(HOURS_TODAY, TODAY))
        compose.rvContent(dark = false, gesture = false) {
            Column(Modifier.padding(RvSpace.gutter).testTag(PARTS)) { RvDayTileCard(tile) }
        }
        compose.mainClock.autoAdvance = false
        tile = tile(HOURS_TODAY, TODAY.map { it * 2 })
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeByFrame()
        val drawn = capture()
        compose.mainClock.advanceTimeBy(RvMotion.FADE_MS / 2L)
        assertTrue("the same range's new hours do not fade", same(drawn, capture()))
        tile = tile(DAYS_WEEK, WEEK)
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(RvMotion.FADE_MS / 2L)
        val midway = capture()
        compose.mainClock.advanceTimeBy(SETTLED_MS)
        assertFalse("another range cross-fades", same(midway, capture()))
    }

    /** The figure stays, so only the bars can change. */
    private fun tile(slots: Int, hours: List<Long>) = RvDayTile(DOWN, RvFigure(FIGURE, " KB"), hours, BARS, slots = slots, quiet = QUIET)

    private fun show() = compose.rvContent(dark = false, gesture = false) {
        Column(Modifier.fillMaxWidth().padding(RvSpace.gutter).testTag(PARTS), verticalArrangement = Arrangement.spacedBy(RvSpace.cardGap)) {
            RvCard { RvStatRow(DOWN, total, fades = true) }
            RvPrimaryButton(QUERY, { clicks++ }, busy = busy)
        }
    }

    private fun capture(): ImageBitmap {
        compose.drawFully()
        return compose.onRoot().captureToImage()
    }

    private fun same(a: ImageBitmap, b: ImageBitmap): Boolean {
        val one = a.toPixelMap()
        val two = b.toPixelMap()
        return a.width == b.width && a.height == b.height && (0 until a.height).all { y -> (0 until a.width).all { x -> one[x, y] == two[x, y] } }
    }

    private companion object {
        val SHOTS = System.getProperty("doona.shots") ?: "src/test/screenshots"
        const val PARTS = "parts"
        const val PAD = 32

        /** After the change: the old words going, the new coming, halfway, nearly done, done. */
        val AT = listOf(48L, 100L, 160L, 300L, 500L)
        const val FRAMES_MS = 32L
        const val SETTLED_MS = 1_000L
        const val QUERY = "查詢"
        const val DOWN = "已下載"
        const val BEFORE = "8.70 MB"
        const val AFTER = "9.10 MB"
        const val QUIET = "今天沒有流量"
        const val FIGURE = "96"
        val BARS = Color(0xFF3D7BFF)
        const val HOURS_TODAY = 24
        const val DAYS_WEEK = 7
        val TODAY = List(HOURS_TODAY) { (it % 5 + 1) * 1_000L }
        val WEEK = List(DAYS_WEEK) { (it + 1) * 9_000L }
    }
}
