package dev.doona.android.feature.nodes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.feature.model.RvNode
import dev.doona.android.feature.model.fastest
import dev.doona.android.prototype.rv.Utc
import dev.doona.android.prototype.rv.data.RvData
import dev.doona.android.prototype.rv.rvChange
import dev.doona.android.prototype.rv.rvContent
import dev.doona.android.prototype.rv.rvStrip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 節點's 最快節點 grid on a clock the test drives (mo-nodes): when a test re-ranks the nodes, the fastest tile moves from
 * the first row to its new cell in the second instead of the tiles swapping their contents in place (frame strip
 * `nodes-top-rerank-frames`).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class NodesPageMotionTest {
    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val utc = Utc()

    @Test
    fun aReRankedTileMovesToItsNewCell() {
        var nodes by mutableStateOf(RvData.nodes)
        compose.rvContent(dark = false) { RvNodesPage(RvNodesPageState(nodes, setOf(RvData.CURRENT_ID)), onBack = {}, onOpen = {}, onAllNodes = {}, onAddNode = {}) }
        val top = RvData.nodes.fastest(TOP)
        val moving = top.first()
        // A test that finds the fastest node slower than the sixth: it ranks sixth, the first cell of the second row but one.
        val slower = top[SIXTH].latencyMs!! + 1
        val ranked = RvData.nodes.map { if (it.id == moving.id) it.copy(history = it.history + slower) else it }
        val to = ranked.fastest(TOP).indexOfFirst { it.id == moving.id }
        assertTrue("the node lands in the second row", to >= COLUMNS)
        val cells = top.map { tile(it) }
        compose.mainClock.autoAdvance = false
        val frames = mutableListOf("at rest" to compose.onRoot().captureToImage())
        compose.rvChange { nodes = ranked }
        val start = compose.mainClock.currentTime
        STRIP_AT.forEach { at ->
            compose.mainClock.advanceTimeBy(start + at - compose.mainClock.currentTime)
            frames += "+${compose.mainClock.currentTime - start} ms" to compose.onRoot().captureToImage()
            if (at == HALF_WAY) {
                val now = tile(moving).top
                assertTrue("half way the tile is between its rows", now > cells[0].top && now < cells[to].top)
            }
        }
        rvStrip(frames, (CROP_DP * compose.density.density).toInt(), dark = false).captureRoboImage("$SHOTS/nodes-top-rerank-frames.png")
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals("then it stands in its new cell", cells[to].left, tile(moving).left, 1f)
        assertEquals("in its new row", cells[to].top, tile(moving).top, 1f)
    }

    /** [node]'s tile: of what shows its short name, the highest, as the grid stands over the rows of the parts of the world. */
    private fun tile(node: RvNode): Rect = compose.onAllNodesWithText(node.short).fetchSemanticsNodes().minBy { it.boundsInRoot.top }.boundsInRoot

    private companion object {
        const val TOP = 8
        const val COLUMNS = 4
        const val SIXTH = 5
        const val CROP_DP = 560
        val SHOTS = System.getProperty("doona.shots") ?: "src/test/screenshots"
        val HALF_WAY = RvMotion.MOVE_MS / 2L

        /** The first frame of the move, a quarter, half and three quarters through it, and at rest. */
        val STRIP_AT = listOf(16L, RvMotion.MOVE_MS / 4L, HALF_WAY, RvMotion.MOVE_MS * 3L / 4, RvMotion.MOVE_MS + 100L)
    }
}
