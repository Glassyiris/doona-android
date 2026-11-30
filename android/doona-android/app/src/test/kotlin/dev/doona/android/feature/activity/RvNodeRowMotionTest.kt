package dev.doona.android.feature.activity

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.designsystem.rv.RvTheme
import dev.doona.android.feature.model.RvRouteMode
import dev.doona.android.prototype.rv.rvSampleActivityRoutes
import dev.doona.android.testing.Seed
import dev.doona.android.testing.seedColorScheme
import dev.doona.android.testing.setDoonaContent
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The outbound card's node row is keyed by the node's id: a new test of the same node fades its latency and leaves the
 * flag and the name standing, frame by frame (they used to cross-fade with it).
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xxhdpi")
class RvNodeRowMotionTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun aNewTestOfTheSameNodeMovesOnlyItsLatency() {
        var node by mutableStateOf(RvMainNode("n1", NAME, 80, failed = false))
        val cards = RvActivityCards(null, 0f, null, 0L, 0, "n1", { null }, { null })
        compose.setDoonaContent {
            RvTheme(seedColorScheme(Seed.Cyan.argb, false), false) {
                OutboundCard(RvActivityState(mode = RvRouteMode.Global, node = node), RvRouteMode.Global, rvSampleActivityRoutes(), emptyList(), null, cards)
            }
        }
        compose.waitForIdle()
        val before = shot()
        val nameEnd = compose.onAllNodesWithText(NAME, useUnmergedTree = true).fetchSemanticsNodes().first().boundsInRoot.right
        compose.mainClock.autoAdvance = false
        node = node.copy(latencyMs = 140)
        compose.mainClock.advanceTimeByFrame()
        // Every frame of the latency's fade: whatever changed lies after the name, in the latency's place.
        repeat(STEPS) {
            compose.mainClock.advanceTimeBy(RvMotion.FADE_MS.toLong() / STEPS)
            val changed = firstChangedColumn(before, shot())
            assertTrue("frame ${it + 1}: pixels changed at x=$changed, left of the name's end $nameEnd", changed == null || changed > nameEnd)
        }
        assertTrue("the latency changed", firstChangedColumn(before, shot()) != null)
    }

    private fun shot(): Bitmap = compose.onRoot().captureToImage().asAndroidBitmap()

    /** The leftmost column where [a] and [b] differ, or null when they match. */
    private fun firstChangedColumn(a: Bitmap, b: Bitmap): Int? {
        for (x in 0 until a.width) {
            for (y in 0 until a.height) if (a.getPixel(x, y) != b.getPixel(x, y)) return x
        }
        return null
    }

    private companion object {
        const val NAME = "Taipei 04"
        const val STEPS = 4
    }
}
