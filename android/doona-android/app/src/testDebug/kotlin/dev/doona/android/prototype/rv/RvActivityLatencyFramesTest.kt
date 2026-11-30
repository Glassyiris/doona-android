package dev.doona.android.prototype.rv

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import com.github.takahirom.roborazzi.captureRoboImage
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.designsystem.rv.RvSpace
import dev.doona.android.feature.activity.OutboundCard
import dev.doona.android.feature.activity.RvActivityCards
import dev.doona.android.feature.activity.RvActivityState
import dev.doona.android.feature.activity.RvMainNode
import dev.doona.android.feature.model.RvRouteMode
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 活動's node row through a new test of the same node, on a clock the test drives: `proto-rv-activity-latency-frames-light`.
 * The row is keyed by the node's id, so only the latency fades; the flag and the name stand still in every frame (they
 * used to cross-fade with it).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class RvActivityLatencyFramesTest {
    @get:Rule
    val compose = createComposeRule()

    private var node by mutableStateOf(RvMainNode("n1", NAME, BEFORE_MS, failed = false))

    @Test
    fun aNewTestOfTheSameNodeMovesOnlyItsLatency() {
        val cards = RvActivityCards(null, 0f, null, 0L, 0, "n1", { null }, { null })
        compose.rvContent(dark = false, gesture = false) {
            Column(Modifier.fillMaxWidth().padding(RvSpace.gutter).testTag(PARTS)) {
                OutboundCard(RvActivityState(mode = RvRouteMode.Global, node = node), RvRouteMode.Global, rvSampleActivityRoutes(), emptyList(), null, cards)
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        val clock = compose.mainClock
        val rest = compose.rvCapture()
        val nameEnd = compose.onAllNodesWithText(NAME, useUnmergedTree = true).fetchSemanticsNodes().first().boundsInRoot.right
        val frames = mutableListOf("$BEFORE_MS ms" to rest)
        node = node.copy(latencyMs = AFTER_MS)
        Snapshot.sendApplyNotifications()
        val start = clock.currentTime
        AT.forEach { at ->
            clock.advanceTimeBy(start + at - clock.currentTime)
            val frame = compose.rvCapture()
            frames += "+${clock.currentTime - start} ms" to frame
            val box = changed(rest, frame)
            assertTrue("+$at ms: pixels changed in $box, not only after the name's end $nameEnd", box == null || box[0] > nameEnd)
        }
        assertTrue("the latency changed", changed(rest, frames.last().second) != null)
        val bottom = compose.onNodeWithTag(PARTS).fetchSemanticsNode().boundsInRoot.bottom.toInt()
        rvStrip(frames, bottom, dark = false).captureRoboImage("$SHOTS/proto-rv-activity-latency-frames-light.png")
    }

    /** Where [a] and [b] differ, as (left, top, right, bottom), or null when they match. */
    private fun changed(a: ImageBitmap, b: ImageBitmap): List<Int>? {
        val one = a.toPixelMap()
        val two = b.toPixelMap()
        var box: IntArray? = null
        for (y in 0 until a.height) {
            for (x in 0 until a.width) {
                if (one[x, y] == two[x, y]) continue
                val at = box ?: intArrayOf(x, y, x, y).also { box = it }
                at[0] = minOf(at[0], x)
                at[2] = maxOf(at[2], x)
                at[3] = y
            }
        }
        return box?.toList()
    }

    private companion object {
        val SHOTS = System.getProperty("doona.shots") ?: "src/test/screenshots"
        const val PARTS = "parts"
        const val NAME = "Taipei 04"
        const val BEFORE_MS = 80
        const val AFTER_MS = 140
        val AT = listOf(16L, RvMotion.FADE_MS / 3L, RvMotion.FADE_MS * 2L / 3L, RvMotion.FADE_MS.toLong() + 16L)
    }
}
