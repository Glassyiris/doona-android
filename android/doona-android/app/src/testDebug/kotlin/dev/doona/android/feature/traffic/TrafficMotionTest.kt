package dev.doona.android.feature.traffic

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.captureRoboImage
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RV_CHART
import dev.doona.android.prototype.rv.Utc
import dev.doona.android.prototype.rv.rvContent
import dev.doona.android.prototype.rv.rvStrip
import dev.doona.android.prototype.rv.rvText
import dev.doona.android.testing.drawFully
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 流量詳情 switching 下載 to 上傳 (motion lane mo-chart, m-38): the chart stays where it is and cross-fades from one
 * direction's series to the other's while its axis moves, as a new range does, instead of being drawn afresh.
 * `app-rv-traffic-direction-frames-light` sets fixed clock times of it side by side, cropped under the range chips.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class TrafficMotionTest {
    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val utc = Utc()

    private val chart = RvTrafficChart(
        range = RV_TRAFFIC_LIVE,
        down = List(RV_TRAFFIC_POINTS) { 1_000f * (it % 12 + 1) },
        up = List(RV_TRAFFIC_POINTS) { 300f * (RV_TRAFFIC_POINTS - it) },
        sampledAt = List(RV_TRAFFIC_POINTS) { END - (RV_TRAFFIC_POINTS - 1 - it) * 1_000L },
    )
    private val state = RvTrafficState(downRate = 4_000u, upRate = 300u, sessionStart = END - 3_660_000, chart = chart, session = null)

    @Test
    fun anotherDirectionCrossFadesTheChart() {
        compose.rvContent(dark = false, gesture = false) { RvTrafficScreen(state, onRange = {}, onBack = {}) }
        compose.mainClock.autoAdvance = false
        val clock = compose.mainClock
        val bottom = compose.onNodeWithTag(RV_CHART, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.bottom.toInt() + CROP_BELOW
        val frames = mutableListOf("rest" to capture())
        compose.onNodeWithText(rvText(R.string.ui_upload)).performClick()
        val start = clock.currentTime
        val charts = mutableListOf<ImageBitmap>()
        AT.forEach { at ->
            clock.advanceTimeBy(start + at - clock.currentTime)
            frames += "+${clock.currentTime - start} ms" to capture()
            charts += chartShot()
        }
        rvStrip(frames, bottom, dark = false).captureRoboImage("$SHOTS/app-rv-traffic-direction-frames-light.png")
        assertFalse("midway the chart is between the two series", same(charts[MIDWAY], charts.last()))
    }

    private fun capture(): ImageBitmap {
        compose.drawFully()
        return compose.onRoot().captureToImage()
    }

    private fun chartShot(): ImageBitmap = compose.onNodeWithTag(RV_CHART, useUnmergedTree = true).captureToImage()

    private fun same(a: ImageBitmap, b: ImageBitmap): Boolean {
        val one = a.toPixelMap()
        val two = b.toPixelMap()
        return a.width == b.width && a.height == b.height && (0 until a.height).all { y -> (0 until a.width).all { x -> one[x, y] == two[x, y] } }
    }

    private companion object {
        val SHOTS = System.getProperty("doona.shots") ?: "src/test/screenshots"

        /** The last sample, as TrafficPageTest has it. */
        const val END = 1_795_343_040_000L

        /** Under the chart: its pills' strip and the range chips. */
        const val CROP_BELOW = 160

        /** After the tap: the fade begun, a third, halfway, the axis nearly there, done. */
        val AT = listOf(48L, 100L, 160L, 300L, 500L)
        const val MIDWAY = 1
    }
}
