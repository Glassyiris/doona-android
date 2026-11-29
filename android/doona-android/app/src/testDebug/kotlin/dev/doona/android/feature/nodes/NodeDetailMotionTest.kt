package dev.doona.android.feature.nodes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.designsystem.rv.RvPart
import dev.doona.android.designsystem.rv.Tone
import dev.doona.android.designsystem.rv.latencyTone
import dev.doona.android.feature.model.RvNode
import dev.doona.android.prototype.rv.Utc
import dev.doona.android.prototype.rv.data.RvData
import dev.doona.android.prototype.rv.data.rvTestTimes
import dev.doona.android.prototype.rv.rvContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A node's page on a clock the test drives (m-44, from mo-state): opened before the catalog is read, the page keeps
 * its bar and back disc while the header, cards and actions fade in from the skeleton; 使用中 folds in under the head.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class NodeDetailMotionTest {
    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val utc = Utc()

    private val node = RvData.nodes.first { latencyTone(it.latencyMs) == Tone.Ok }

    @Test
    fun theNodeFadesInOnThePageThatWaited() {
        var shown by mutableStateOf<RvNode?>(null)
        compose.rvContent(dark = false) { RvNodeDetail(shown, current = false, rvTestTimes(), onBack = {}, onUse = {}, onTest = {}) }
        val back = backId()
        assertEquals("before the read the page has no action", 0, count(USE))
        compose.mainClock.autoAdvance = false
        change { shown = node }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(RvMotion.HERO_FADE_MS / 2L)
        assertTrue("half way the node fades in", count(node.name) >= 1)
        assertEquals("and its action", 1, count(USE))
        compose.mainClock.advanceTimeBy(RvMotion.HERO_FADE_MS.toLong())
        assertEquals("the back disc stayed", back, backId())
    }

    @Test
    fun inUseFoldsInUnderTheHead() {
        var current by mutableStateOf(false)
        compose.rvContent(dark = false) { RvNodeDetail(node, current = current, rvTestTimes(), onBack = {}, onUse = {}, onTest = {}) }
        assertEquals(0, chips())
        compose.mainClock.autoAdvance = false
        change { current = true }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(RvMotion.ITEM_MS / 2L)
        assertEquals("half way the chip is growing in", 1, chips())
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        change { current = false }
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        assertEquals("it folds away rather than vanish", 1, chips())
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals("until it has gone", 0, chips())
    }

    private fun change(write: () -> Unit) = compose.runOnIdle {
        write()
        Snapshot.sendApplyNotifications()
    }

    private fun count(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size

    // 使用中 is also the main action's word for the node in use, so the chips' row is found by its part.
    private fun chips() = compose.onAllNodesWithTag(RvPart.CONTROL, useUnmergedTree = true).fetchSemanticsNodes().size

    private fun backId() = compose.onAllNodesWithContentDescription(BACK)[0].fetchSemanticsNode().id

    private companion object {
        const val USE = "設為主節點"
        const val BACK = "返回"
    }
}
