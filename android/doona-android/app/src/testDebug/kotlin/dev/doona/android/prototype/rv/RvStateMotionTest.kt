package dev.doona.android.prototype.rv

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import dev.doona.android.designsystem.rv.Rv
import dev.doona.android.designsystem.rv.RvItems
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvNoticeKind
import dev.doona.android.designsystem.rv.RvPart
import dev.doona.android.designsystem.rv.RvRow
import dev.doona.android.designsystem.rv.RvText
import dev.doona.android.feature.nodes.RvNodesPage
import dev.doona.android.feature.nodes.RvNodesPageState
import dev.doona.android.feature.nodes.ui.RvApplyTo
import dev.doona.android.feature.policies.GroupRoute
import dev.doona.android.feature.policies.GroupViewModel
import dev.doona.android.feature.policies.RvApplyChoice
import dev.doona.android.feature.policies.RvGroupContent
import dev.doona.android.feature.policies.RvTemplateImpactPage
import dev.doona.android.honk.HonkFixtures
import dev.doona.android.prototype.rv.data.RvData
import dev.doona.android.prototype.rv.samples.RvGroupFullSample
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The content states' motion on a clock the test drives (m-18, m-19, the library's leftovers from mo-lists): a row still
 * arriving lands at once when animations turn off; a row's busy bar fades out where its ends come back; 節點's skeleton
 * fades into its empty state; the template review's skeleton fades out under a failed first read's banner, where it
 * shimmered on; and a group's page drawn from 策略's list keeps its query once honk has read the group.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class RvStateMotionTest {
    /** The system's animation scale as Compose sees it: a change recomposes what reads it, as on the phone. */
    private val scale = object : MotionDurationScale {
        var factor by mutableFloatStateOf(1f)
        override val scaleFactor: Float get() = factor
    }

    @get:Rule
    val compose = createComposeRule(scale)

    @get:Rule
    val utc = Utc()

    @After
    fun animatorScaleBack() = rvAnimatorScale(1f)

    @Test
    fun turningAnimationsOffLandsArrivingRowsAtOnce() {
        var items by mutableStateOf(listOf(FIRST))
        compose.rvContent(dark = false) {
            Box(Modifier.testTag(LIST)) { RvItems(items, { it }) { RvText(it, Rv.type.rowTitle) } }
        }
        compose.mainClock.autoAdvance = false
        // Rows arriving together wait their turn, the later ones past this point.
        change { items = listOf(FIRST) + ARRIVING }
        compose.mainClock.advanceTimeBy(RvMotion.ITEM_MS / 3L)
        val arriving = height()
        animationsOff()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        val landed = height()
        assertTrue("the rows were still growing in", arriving < landed)
        compose.mainClock.advanceTimeBy(RvMotion.ITEM_MS * 2L)
        assertEquals("they had landed at their height", landed, height())
    }

    @Test
    fun aRowsBusyBarFadesOutAsItsEndsComeBack() {
        var busy by mutableStateOf(true)
        compose.rvContent(dark = false) {
            RvRow(null, NODE, PLACE, titleEnd = { RvText(LATENCY, Rv.type.rowValue) }, endBusy = busy)
        }
        compose.mainClock.autoAdvance = false
        assertEquals("the bar stands in for the ends", 1, bars())
        assertEquals("which are not read out", 0, spoken(LATENCY))
        change { busy = false }
        compose.mainClock.advanceTimeBy(RvMotion.FADE_MS / 2L)
        assertEquals("half way the bar is still fading", 1, bars())
        assertEquals("and the latency is back under it", 1, spoken(LATENCY))
        compose.mainClock.advanceTimeBy(RvMotion.FADE_MS.toLong())
        assertEquals("the bar has gone", 0, bars())
        change { busy = true }
        compose.mainClock.advanceTimeByFrame()
        animationsOff()
        change { busy = false }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        assertEquals("with animations off the bar goes at once", 0, bars())
    }

    @Test
    fun theNodesSkeletonFadesIntoTheEmptyState() {
        var loading by mutableStateOf(true)
        compose.rvContent(dark = false) {
            RvNodesPage(RvNodesPageState(emptyList(), emptySet()), onBack = {}, onOpen = {}, onAllNodes = {}, loading = loading, onAddNode = null)
        }
        compose.mainClock.autoAdvance = false
        change { loading = false }
        compose.mainClock.advanceTimeBy(RvMotion.HERO_FADE_MS / 2L)
        assertTrue("half way the skeleton is still there", skeleton() > 0)
        assertEquals("and the empty state under it", 1, named(EMPTY))
        compose.mainClock.advanceTimeBy(RvMotion.HERO_FADE_MS.toLong())
        assertEquals("the skeleton has gone", 0, skeleton())
    }

    @Test
    fun aFailedFirstReadFadesTheReviewsSkeletonOutUnderItsBanner() {
        var banner by mutableStateOf<RvNotice?>(null)
        compose.rvContent(dark = false) { RvTemplateImpactPage(null, onBack = {}, onApply = null, banner = banner) }
        assertTrue("the review waits as its skeleton", skeleton() > 0)
        compose.mainClock.autoAdvance = false
        change { banner = RvNotice(RvNoticeKind.Error, FAILED, FAILED, RETRY, {}) }
        compose.mainClock.advanceTimeBy(RvMotion.HERO_FADE_MS * 2L)
        assertEquals("the skeleton has faded out", 0, skeleton())
        assertTrue("under the banner", named(FAILED) > 0)
    }

    @Test
    fun aGroupDrawnFromTheListKeepsItsQueryOnceRead() {
        val reads = TestCoroutineScheduler()
        val sample = RvGroupFullSample.two
        val seen = RvGroupContent(sample.group, sample.subscriptions, RvApplyChoice(sample.tcpId, sample.tcpId, false), RvApplyTo.Tcp, false, RvData.nowEpochMs)
        lateinit var vm: GroupViewModel
        compose.rvContent(dark = false) {
            vm = remember { GroupViewModel(HonkFixtures.rvSample(), STREAMING, clock = { RvData.nowEpochMs }, io = StandardTestDispatcher(reads), seen = seen) }
            GroupRoute(vm, STREAMING, onBack = {})
        }
        val field = compose.onNode(hasSetTextAction())
        field.performClick()
        field.performTextInput(QUERY)
        compose.runOnIdle { reads.advanceUntilIdle() }
        compose.waitForIdle()
        assertNotNull("honk has read the group", vm.uiState.value.group)
        field.assertTextEquals(QUERY, includeEditableText = true)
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

    private fun height() = compose.onNodeWithTag(LIST).fetchSemanticsNode().size.height

    private fun bars() = compose.onAllNodesWithTag(RvPart.BUSY, useUnmergedTree = true).fetchSemanticsNodes().size

    private fun skeleton() = compose.onAllNodesWithTag(RvPart.SKELETON_DISC, useUnmergedTree = true).fetchSemanticsNodes().size

    private fun spoken(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size

    private fun named(text: String) = compose.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().size

    private companion object {
        const val LIST = "list"
        const val FIRST = "第一列"
        val ARRIVING = List(RvMotion.STAGGER_ROWS + 1) { "第${it + 2}列" }
        const val NODE = "Hong Kong 02"
        const val PLACE = "香港"
        const val LATENCY = "42 ms"
        const val EMPTY = "尚未新增訂閱"
        const val FAILED = "讀取失敗"
        const val RETRY = "重試"
        const val QUERY = "香港"
        const val STREAMING = "g-Streaming"
    }
}
