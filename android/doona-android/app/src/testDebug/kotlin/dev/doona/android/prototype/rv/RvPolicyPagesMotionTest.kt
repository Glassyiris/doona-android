package dev.doona.android.prototype.rv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RV_MENU
import dev.doona.android.designsystem.rv.RvFadeThrough
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.designsystem.rv.RvPart
import dev.doona.android.designsystem.rv.RvValueFade
import dev.doona.android.feature.model.RvPolicyState
import dev.doona.android.feature.model.RvRouteMode
import dev.doona.android.feature.nodes.ui.RvApplyTo
import dev.doona.android.feature.policies.GroupEditRoute
import dev.doona.android.feature.policies.GroupEditViewModel
import dev.doona.android.feature.policies.GroupRoute
import dev.doona.android.feature.policies.GroupViewModel
import dev.doona.android.feature.policies.RvApplyChoice
import dev.doona.android.feature.policies.RvGroupActions
import dev.doona.android.feature.policies.RvGroupContent
import dev.doona.android.feature.policies.RvGroupPage
import dev.doona.android.honk.HonkFixtures
import dev.doona.android.honk.PolicyHonkFixtures
import dev.doona.android.prototype.rv.data.RvData
import dev.doona.android.prototype.rv.policy.RvPolicyScreenSample
import dev.doona.android.prototype.rv.samples.RvGroupFullSample
import dev.doona.android.testing.drawFully
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The policy pages' motion of lane mo-policy-pages, on a clock the test drives:
 * - `app-rv-policy-mode-frames-light`: 策略's mode switched from 規則 to 直連, the rule cards fading through to nothing
 *   under the mode card, which stays.
 * - Behaviour: a fade-through switched to scale 0 midway draws its target on the next frame; a group known by its id
 *   alone keeps its header and 測試群組 on one page through the read; picking a subscription chip folds the other
 *   sections away instead of dropping them, and opens the picked one; the group editor keeps its title through its
 *   first read (m-20).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class RvPolicyPagesMotionTest {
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
    fun aModeSwitchFadesThroughUnderTheModeCard() {
        var state by mutableStateOf(RvPolicyState(mode = RvRouteMode.Rule))
        compose.rvContent(dark = false, gesture = false) { RvPolicyScreenSample(state, onChange = { state = it }) }
        compose.mainClock.autoAdvance = false
        val clock = compose.mainClock
        val rest = capture()
        val frames = mutableListOf("規則" to rest)
        change { state = state.copy(mode = RvRouteMode.Direct) }
        val start = clock.currentTime
        AT.forEach { at ->
            clock.advanceTimeBy(start + at - clock.currentTime)
            frames += "+${clock.currentTime - start} ms" to capture()
        }
        val end = frames.last().second
        assertFalse("the rule cards fade", same(rest, frames[2].second))
        assertFalse("midway is neither end", same(end, frames[2].second))
        rvStrip(frames, rest.height, dark = false).captureRoboImage("$SHOTS/app-rv-policy-mode-frames-light.png")
    }

    @Test
    fun aFadeThroughTurnedOffMidwayLandsAtTheTarget() {
        var on by mutableStateOf(false)
        compose.rvContent(dark = false, gesture = false) {
            RvFadeThrough(on, "test") { Box(Modifier.size(SWATCH.dp).background(if (it) Color.Blue else Color.Red)) }
        }
        compose.mainClock.autoAdvance = false
        change { on = true }
        compose.mainClock.advanceTimeBy(RvMotion.FADE_MS / 2L)
        change {
            rvAnimatorScale(0f)
            scale.factor = 0f
        }
        compose.mainClock.advanceTimeBy(FRAMES_MS)
        val landed = capture()
        compose.mainClock.advanceTimeBy(SETTLED_MS)
        assertTrue("the target stands at once", same(landed, capture()))
    }

    /**
     * c-08: turning animations off keeps what a fade through and a value fade hold (活動 under FirstRunGate's fade, an
     * open picker, a scroll); only a fade under way lands.
     */
    @Test
    fun turningAnimationsOffKeepsWhatTheFadesHold() {
        var made = 0
        compose.rvContent(dark = false, gesture = false) {
            Column {
                RvFadeThrough(true, "test") {
                    remember { ++made }
                    Box(Modifier.size(SWATCH.dp).background(Color.Blue))
                }
                RvValueFade(1, Alignment.Center) {
                    remember { ++made }
                    Box(Modifier.size(SWATCH.dp).background(Color.Red))
                }
            }
        }
        compose.waitForIdle()
        assertEquals(2, made)
        change {
            rvAnimatorScale(0f)
            scale.factor = 0f
        }
        compose.waitForIdle()
        assertEquals("nothing was made again", 2, made)
    }

    @Test
    fun aGroupKnownByItsIdKeepsItsHeaderThroughTheRead() {
        val reads = TestCoroutineScheduler()
        lateinit var vm: GroupViewModel
        compose.rvContent(dark = false) {
            vm = remember { GroupViewModel(HonkFixtures.rvSample(), STREAMING, clock = { RvData.nowEpochMs }, io = StandardTestDispatcher(reads)) }
            GroupRoute(vm, STREAMING, onBack = {})
        }
        val title = compose.onNodeWithTag(RvPart.TITLE, useUnmergedTree = true).fetchSemanticsNode().id
        val test = compose.onNode(hasText(TEST_GROUP))
        assertFalse("測試群組 is off", taps(test.fetchSemanticsNode()))
        val button = test.fetchSemanticsNode().id
        compose.runOnIdle { reads.advanceUntilIdle() }
        compose.waitForIdle()
        assertNotNull("honk has read the group", vm.uiState.value.group)
        assertEquals("the same header", title, compose.onNodeWithTag(RvPart.TITLE, useUnmergedTree = true).fetchSemanticsNode().id)
        assertEquals("the same 測試群組", button, test.fetchSemanticsNode().id)
        assertTrue("測試群組 is on once read", taps(test.fetchSemanticsNode()))
    }

    /** m-20: the group editor is one page from its first wait on: the same title, the form fading in under it once read. */
    @Test
    fun aGroupEditorKeepsItsTitleThroughTheFirstRead() {
        val reads = TestCoroutineScheduler()
        lateinit var vm: GroupEditViewModel
        compose.rvContent(dark = false) {
            vm = remember {
                val honk = PolicyHonkFixtures.rvSample().apply { on("GET", "/api/v1/groups/$STREAMING", 200, HonkFixtures.body("groups/rv-sample-$STREAMING")) }
                GroupEditViewModel(honk, STREAMING, io = StandardTestDispatcher(reads))
            }
            GroupEditRoute(vm, onBack = {})
        }
        val title = compose.onNodeWithTag(RvPart.TITLE, useUnmergedTree = true).fetchSemanticsNode().id
        assertEquals("no form before the read", 0, shown(NAME))
        compose.runOnIdle { reads.advanceUntilIdle() }
        compose.waitForIdle()
        assertNotNull("honk has read the group", vm.uiState.value.draft)
        assertEquals("the same title", title, compose.onNodeWithTag(RvPart.TITLE, useUnmergedTree = true).fetchSemanticsNode().id)
        assertTrue("the form is in", shown(NAME) > 0)
    }

    @Test
    fun pickingASubscriptionFoldsTheOthersAndOpensIt() {
        val sample = RvGroupFullSample.five
        val choice = RvApplyChoice(sample.tcpId, sample.udpId, true)
        compose.rvContent(dark = false) {
            RvGroupPage(RvGroupContent(sample.group, sample.subscriptions, choice, RvApplyTo.Tcp, false, RvData.nowEpochMs), RvGroupActions())
        }
        val picked = sample.subscriptions[MERIDIAN].name
        val other = sample.subscriptions[ORCHARD].name
        assertEquals("a folded section shows no node", 0, shown(sample.group.members[MERIDIAN_NODE].name))
        compose.onNode(hasText(ALL) and hasClickAction(), useUnmergedTree = false).performClick()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onNode(hasText(picked) and hasAnyAncestor(hasTestTag(RV_MENU))).performClick()
        compose.mainClock.advanceTimeBy(RvMotion.MOVE_MS / 2L)
        assertEquals("the other section folds away rather than vanish", 1, shown(other))
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals("folded", 0, shown(other))
        assertEquals("the picked section opens", 1, shown(sample.group.members[MERIDIAN_NODE].name))
    }

    /** A change made while the clock is paused, sent on to the composition as a frame would. */
    private fun change(write: () -> Unit) = compose.runOnIdle {
        write()
        Snapshot.sendApplyNotifications()
    }

    /** Whether a tap on [node] does anything: a click action, not disabled. */
    private fun taps(node: SemanticsNode) = SemanticsActions.OnClick in node.config && SemanticsProperties.Disabled !in node.config

    /** Rows on the page (not in the chip's menu) whose words are exactly [text]. */
    private fun shown(text: String) = compose.onAllNodes(hasText(text) and !hasAnyAncestor(hasTestTag(RV_MENU)), useUnmergedTree = true).fetchSemanticsNodes()
        .count { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }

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

        /** After the switch: the cards going, gone, the room held, the end. */
        val AT = listOf(32L, 64L, 100L, 160L, 500L)
        const val FRAMES_MS = 32L
        const val SETTLED_MS = 1_000L
        const val SWATCH = 48
        const val STREAMING = "g-Streaming"
        val TEST_GROUP = rvText(R.string.rv_policy_test_group)
        const val ALL = "全部訂閱"
        val NAME = rvText(R.string.rv_group_edit_name)

        // As RvGroupPageTest: the five-subscription sample's Meridian (folded, holds no chosen node) and Orchard Link.
        const val MERIDIAN = 3
        const val ORCHARD = 2
        const val MERIDIAN_NODE = 24
    }
}
