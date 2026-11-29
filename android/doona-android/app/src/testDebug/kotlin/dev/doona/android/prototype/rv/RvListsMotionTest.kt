package dev.doona.android.prototype.rv

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.github.takahirom.roborazzi.captureRoboImage
import dev.doona.android.designsystem.rv.LocalRvTesting
import dev.doona.android.designsystem.rv.RvGlide
import dev.doona.android.designsystem.rv.RvLatencyChange
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.designsystem.rv.RvPart
import dev.doona.android.designsystem.rv.rememberRvGlide
import dev.doona.android.feature.activity.RvFastestCard
import dev.doona.android.feature.model.RvNodeSort
import dev.doona.android.feature.model.rvNodeGroups
import dev.doona.android.feature.nodes.RvNodePicker
import dev.doona.android.feature.nodes.ui.RvNodeGroups
import dev.doona.android.feature.nodes.ui.rememberRvNodeTitles
import dev.doona.android.prototype.rv.data.RvData
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The node lists' motion on a clock the test drives (m-19, m-26, m-27, m-45): a latency test's results land down the
 * list, and all at once when animations are turned off mid-wait; the live line's glide lands at rest likewise; the main
 * node page's rows land as the pickers' do (frame strip `proto-rv-node-groups-landing-frames`); the picker's skeleton
 * fades into the list under the same field, query and focus; a node entering 最快節點 comes in while the one it
 * replaces goes.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class RvListsMotionTest {
    /** The system's animation scale as Compose sees it: a change recomposes what reads it, as on the phone. */
    private val scale = object : MotionDurationScale {
        var factor by mutableFloatStateOf(1f)
        override val scaleFactor: Float get() = factor
    }

    @get:Rule
    val compose = createComposeRule(scale)

    @get:Rule
    val utc = Utc()

    private var testing by mutableStateOf(true)

    @After
    fun animatorScaleBack() = rvAnimatorScale(1f)

    @Test
    fun turningAnimationsOffLandsTheStaggeredResultsAtOnce() {
        compose.rvContent(dark = false) {
            CompositionLocalProvider(LocalRvTesting provides testing) {
                // Far down a list, each result waits several of its fades for its turn.
                Column { repeat(ROWS) { RvLatencyChange(LATENCY_MS + it, null, order = it * SPREAD) } }
            }
        }
        compose.mainClock.autoAdvance = false
        change { testing = false }
        compose.mainClock.advanceTimeBy(RvMotion.STAGGER_MS * 2L)
        assertTrue("the last rows still wait for their turn", busy() > 0)
        animationsOff()
        compose.mainClock.advanceTimeBy(RvMotion.FADE_MS.toLong())
        assertEquals("every result has landed, long before the last one's turn", 0, busy())
    }

    @Test
    fun turningAnimationsOffLandsTheLiveLineAtRest() {
        var values by mutableStateOf(listOf(1f, 2f, 3f))
        lateinit var glide: RvGlide
        compose.rvContent(dark = false) { glide = rememberRvGlide(values) }
        compose.mainClock.autoAdvance = false
        change { values = listOf(2f, 3f, 4f) }
        compose.mainClock.advanceTimeBy(RvMotion.SAMPLE_MS / 4L)
        assertTrue("the line is gliding", glide.shift.value > 0f)
        animationsOff()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        assertEquals("the line is at rest", 0f, glide.shift.value)
    }

    @Test
    fun thePickersSkeletonFadesIntoTheListUnderTheSameField() {
        var loading by mutableStateOf(true)
        compose.rvContent(dark = false) {
            RvNodePicker(
                if (loading) emptyList() else RvData.nodes,
                if (loading) emptyList() else RvData.subscriptions,
                RvData.CURRENT_ID,
                RvData.nowEpochMs,
                onPick = {},
                onDetail = {},
                onClose = {},
                loading = loading,
                onAddNode = null,
            )
        }
        val field = compose.onNode(hasSetTextAction())
        field.performClick()
        field.performTextInput(QUERY)
        compose.mainClock.autoAdvance = false
        change { loading = false }
        compose.mainClock.advanceTimeBy(RvMotion.HERO_FADE_MS / 2L)
        assertTrue("half way the skeleton is still there", skeleton() > 0)
        assertTrue("and the list under it", rows() > 0)
        compose.mainClock.advanceTimeBy(RvMotion.HERO_FADE_MS.toLong())
        assertEquals("the skeleton has gone", 0, skeleton())
        field.assertTextEquals(QUERY, includeEditableText = true)
        field.assertIsFocused()
    }

    @Test
    fun aNodeEnteringTheFastestComesInAsTheOneItReplacesGoes() {
        val ranked = RvData.nodes.sortedBy { it.latencyMs ?: Int.MAX_VALUE }
        var top by mutableStateOf(ranked.take(TOP))
        compose.rvContent(dark = false) { RvFastestCard(top, RvData.CURRENT_ID) {} }
        val leaving = ranked[TOP - 1]
        compose.mainClock.autoAdvance = false
        change { top = ranked.take(TOP - 1) + ranked[TOP] }
        compose.mainClock.advanceTimeBy(RvMotion.ITEM_MS / 2L)
        assertEquals("the node leaving is still going", 1, named(leaving.name))
        assertEquals("the node entering is coming", 1, named(ranked[TOP].name))
        compose.mainClock.advanceTimeBy(RvMotion.ITEM_MS * 2L)
        assertEquals("the node that left has gone", 0, named(leaving.name))
    }

    /**
     * The main node page's rows as a test of every node ends: the busy bars, then the first rows' results fading in while
     * the later rows still wait, then every result.
     */
    @Test
    fun framesNodeGroupsLanding() {
        compose.rvContent(dark = false) {
            CompositionLocalProvider(LocalRvTesting provides testing) {
                RvNodeGroups(rvNodeGroups(RvData.nodes, RvData.subscriptions, RvNodeSort.Latency, rememberRvNodeTitles()), RvData.CURRENT_ID, RvNodeSort.Latency, RvData.nowEpochMs, onPick = {})
            }
        }
        compose.mainClock.autoAdvance = false
        val frames = mutableListOf("testing" to compose.onRoot().captureToImage())
        change { testing = false }
        val end = compose.mainClock.currentTime
        LANDING_AT.forEach { at ->
            compose.mainClock.advanceTimeBy(end + at - compose.mainClock.currentTime)
            frames += "ended +${compose.mainClock.currentTime - end} ms" to compose.onRoot().captureToImage()
        }
        rvStrip(frames, (CROP_DP * compose.density.density).toInt(), dark = false).captureRoboImage("$SHOTS/proto-rv-node-groups-landing-frames.png")
    }

    /** A change made while the clock is paused, sent on to the composition as a frame would. */
    private fun change(write: () -> Unit) = compose.runOnIdle {
        write()
        Snapshot.sendApplyNotifications()
    }

    private fun animationsOff() = change {
        rvAnimatorScale(0f)
        scale.factor = 0f
    }

    private fun busy() = compose.onAllNodesWithTag(RvPart.BUSY, useUnmergedTree = true).fetchSemanticsNodes().size

    private fun skeleton() = compose.onAllNodesWithTag(RvPart.SKELETON_DISC, useUnmergedTree = true).fetchSemanticsNodes().size

    private fun rows() = RvData.nodes.sumOf { named(it.name) }

    private fun named(name: String) = compose.onAllNodesWithText(name, substring = true, useUnmergedTree = true).fetchSemanticsNodes().size

    private companion object {
        const val ROWS = 8
        const val SPREAD = 10
        const val LATENCY_MS = 40
        const val TOP = 4
        const val QUERY = "香港"
        const val CROP_DP = 640
        val SHOTS = System.getProperty("doona.shots") ?: "src/test/screenshots"

        /** At rest's first frame, the first rows landed and fading, every row landed and settled. */
        val LANDING_AT = listOf(16L, 90L, 600L)
    }
}
