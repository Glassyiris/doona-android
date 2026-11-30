package dev.doona.android.feature.nodes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
import dev.doona.android.prototype.rv.rvChange
import dev.doona.android.prototype.rv.rvContent
import dev.doona.android.prototype.rv.rvCount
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
 * its bar and back disc while the header, cards and actions fade in from the skeleton; 使用中 folds in under the head,
 * and moves a chip already there aside rather than fading the row through.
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
        assertEquals("before the read the page has no action", 0, compose.rvCount(USE))
        compose.mainClock.autoAdvance = false
        compose.rvChange { shown = node }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(RvMotion.HERO_FADE_MS / 2L)
        assertTrue("half way the node fades in", compose.rvCount(node.name) >= 1)
        assertEquals("and its action", 1, compose.rvCount(USE))
        compose.mainClock.advanceTimeBy(RvMotion.HERO_FADE_MS.toLong())
        assertEquals("the back disc stayed", back, backId())
    }

    @Test
    fun inUseFoldsInUnderTheHead() {
        var current by mutableStateOf(false)
        compose.rvContent(dark = false) { RvNodeDetail(node, current = current, rvTestTimes(), onBack = {}, onUse = {}, onTest = {}) }
        assertEquals(0, chips())
        compose.mainClock.autoAdvance = false
        compose.rvChange { current = true }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(RvMotion.ITEM_MS / 2L)
        assertEquals("half way the chip is growing in", 1, chips())
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.rvChange { current = false }
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        assertEquals("it folds away rather than vanish", 1, chips())
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals("until it has gone", 0, chips())
    }

    @Test
    fun aChipThatComesMovesTheOthersAside() {
        var current by mutableStateOf(false)
        val slow = node.copy(history = node.history + SLOW_MS)
        compose.rvContent(dark = false) { RvNodeDetail(slow, current = current, rvTestTimes(), onBack = {}, onUse = {}, onTest = {}) }
        val before = high()
        compose.mainClock.autoAdvance = false
        compose.rvChange { current = true }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(RvMotion.MOVE_MS / 2L)
        val halfWay = high()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val after = high()
        assertTrue("使用中 comes before 延遲偏高, which moves aside", after > before)
        assertTrue("half way it is on its way", halfWay > before && halfWay < after)
    }

    // 使用中 is also the main action's word for the node in use, so the chips' row is found by its part.
    private fun chips() = compose.onAllNodesWithTag(RvPart.CONTROL, useUnmergedTree = true).fetchSemanticsNodes().size

    private fun high() = compose.onAllNodesWithText(HIGH, useUnmergedTree = true)[0].fetchSemanticsNode().boundsInRoot.left

    private fun backId() = compose.onAllNodesWithContentDescription(BACK)[0].fetchSemanticsNode().id

    private companion object {
        const val USE = "設為主節點"
        const val BACK = "返回"
        const val HIGH = "延遲偏高"
        const val SLOW_MS = 250
    }
}
