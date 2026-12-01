package dev.doona.android.prototype.rv

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import dev.doona.android.R
import dev.doona.android.feature.model.RvNode
import dev.doona.android.prototype.rv.data.RV_HARBOR
import dev.doona.android.prototype.rv.data.RvData
import dev.doona.android.prototype.rv.policy.RvPolicyData
import dev.doona.android.prototype.rv.policy.RvPolicyPreview
import dev.doona.android.prototype.rv.policy.RvPolicyPreviewRoutes
import dev.doona.android.prototype.rv.policy.RvPolicyPreviewState
import dev.doona.android.prototype.rv.settings.rvSampleSettings
import dev.doona.android.prototype.rv.subs.RvSubsRoutes
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The sample's actions on honk answer as the app's: a tap shows the busy state the app's page shows (none where the app's
 * page has none) for the sample's delay ([RV_TEST_MS]), then the result. At animator scale 0, so the pages stand still.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class RvSampleActionsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val utc = Utc()

    @Before
    fun instant() = rvAnimatorScale(0f)

    @After
    fun restoreScale() = rvAnimatorScale(1f)

    /** 策略's 測試延遲 tests every node: the main card's busy bar while it runs, as the app's 策略 shows, then the new latency. */
    @Test
    fun policysTestGivesTheMainNodeItsNewLatency() {
        app(RvPolicyPreviewRoutes.POLICY)
        val main = { nodes: List<RvNode> -> checkNotNull(RvPolicyData.group(RvPolicyData.main.id, nodes.associateBy { it.id }).selected?.latencyMs) }
        val before = main(RvData.nodes)
        val after = main(RvData.nodes.map { it.retested(1) })
        compose.onAllNodes(hasText(latency(before))).onFirst().assertExists()
        tap(rvText(R.string.rv_policy_test_all))
        assertTrue("the main card is busy", busy() > 0)
        afterTheDelay()
        assertEquals("the test is done", 0, busy())
        compose.onAllNodes(hasText(latency(after))).onFirst().assertExists()
    }

    /** 策略's bar runs the run's test and update, and the main node picker's 測試延遲 the same test. */
    @Test
    fun policysBarAndThePickerRunTheTestAndTheUpdate() {
        val ran = mutableListOf<String>()
        var route by mutableStateOf(RvPolicyPreviewRoutes.POLICY)
        compose.rvContent(dark = false) {
            RvPolicyPreview(route, RvPolicyPreviewState(), rvSampleSettings(), { route = it }, {}, {}, testAll = { ran += TEST }, update = { ran += UPDATE })
        }
        tapNow(rvText(R.string.rv_policy_test_all))
        tapNow(rvText(R.string.rv_policy_update_subscriptions))
        compose.rvChange { route = RvPolicyPreviewRoutes.PICKER }
        tapNow(rvText(R.string.rv_test_latency))
        assertEquals(listOf(TEST, UPDATE, TEST), ran)
    }

    /** The main node picker's 測試延遲 tests every node: each row's busy bar, then its result. */
    @Test
    fun theMainNodePickersTestShowsEveryRowBusyThenItsResult() {
        app(RvPolicyPreviewRoutes.POLICY, RvPolicyPreviewRoutes.PICKER)
        tap(rvText(R.string.rv_test_latency))
        assertTrue("the rows are busy", busy() > 1)
        afterTheDelay()
        assertEquals("every result has landed", 0, busy())
        compose.onAllNodes(hasText(latency(checkNotNull(RvData.current.retested(1).latencyMs)))).onFirst().assertExists()
    }

    /** 訂閱's 全部更新: each row is busy, then says it was updated now. */
    @Test
    fun subscriptionsUpdateAllShowsEachRowBusyThenTheNewTime() {
        app(RvSubsRoutes.LIST)
        assertEquals("updated at 06:00", 0, updatedNow())
        tap(rvText(R.string.rv_stats_update_all))
        assertEquals("each row is busy", RvData.subscriptions.size, busy())
        afterTheDelay()
        assertEquals("each row is done", 0, busy())
        assertEquals("each was updated now", RvData.subscriptions.size, updatedNow())
    }

    /** 新增節點's 匯入 adds as the app's does: the sheet stays with 匯入 taking no tap, then closes once the node is in. */
    @Test
    fun addNodeAddsThenClosesTheSheet() {
        app("${RvSubsRoutes.LIST}:${RvSubsRoutes.ADD_NODE}")
        tap(rvText(R.string.rv_add_clipboard))
        // The sheet's 匯入, in the sheet's own window, the last; 訂閱 has a button of that name too.
        val import = { compose.onAllNodes(hasText(rvText(R.string.rv_add_import)) and hasClickAction()).onLast() }
        tap(import())
        compose.onAllNodes(hasText(rvText(R.string.rv_addnode))).onFirst().assertExists()
        import().assertIsNotEnabled()
        afterTheDelay()
        assertEquals("the sheet has closed", 0, compose.onAllNodes(hasText(rvText(R.string.rv_addnode))).fetchSemanticsNodes().size)
    }

    /** 統計's tools: each row's busy bar while it runs, and 更新所有訂閱's line then says when. */
    @Test
    fun statsToolsShowTheirBusyBarThenTheResult() {
        app(STATS)
        tap(rvText(R.string.rv_stats_test_all), scroll = true)
        assertEquals("測試全部延遲 is busy", 1, busy())
        afterTheDelay()
        assertEquals("測試全部延遲 is done", 0, busy())
        val update = compose.onNode(hasText(rvText(R.string.rv_stats_update_all)) and hasClickAction())
        update.assert(hasText(rvText(R.string.rv_updated).format(UPDATED), substring = true))
        tap(rvText(R.string.rv_stats_update_all), scroll = true)
        assertEquals("更新所有訂閱 is busy", 1, busy())
        afterTheDelay()
        assertEquals("更新所有訂閱 is done", 0, busy())
        update.assert(hasText(rvText(R.string.rv_updated).format(NOW), substring = true))
    }

    /** 統計's chips: the page takes their menus' picks, 本週, then one subscription, whose name the chip then shows. */
    @Test
    fun statsChipsTakeTheirPicks() {
        app(STATS, still = false)
        val lanterns = { compose.onAllNodes(hasText(RvData.subscriptions.last().name)).fetchSemanticsNodes().size }
        val before = lanterns()
        pick(rvText(R.string.rv_stats_today), rvText(R.string.rv_stats_week))
        compose.onAllNodes(hasText(rvText(R.string.rv_stats_week)) and hasClickAction()).onFirst().assertExists()
        // A chip is the one control that offers its menu's entries; the traffic cards then say they count 全部訂閱.
        val chip = { name: String -> compose.onAllNodes(hasText(name) and SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions)).fetchSemanticsNodes().size }
        assertEquals("no chip names Harbor Cloud yet", 0, chip(RV_HARBOR))
        pick(rvText(R.string.rv_stats_all_subscriptions), RV_HARBOR)
        assertEquals("the chip names Harbor Cloud", 1, chip(RV_HARBOR))
        assertEquals("訂閱流量 shows Harbor Cloud alone (Lantern before: $before)", 0, lanterns())
    }

    /** 設定's GeoIP/GeoSite 更新: the busy bar and 正在更新…, then the newer data and 已更新. */
    @Test
    fun geoDataUpdateShowsItsBusyBarThenTheNewerData() {
        app(SETTINGS)
        // GeoIP/GeoSite's 更新 is the one at the row's end; 設定 has another on its left.
        val buttons = compose.onAllNodes(hasText(rvText(R.string.rv_menu_update)) and hasClickAction())
        val end = buttons.fetchSemanticsNodes().withIndex().maxBy { it.value.boundsInRoot.left }.index
        tap(buttons[end], scroll = true)
        compose.onAllNodes(hasText(rvText(R.string.rv_geodata_updating), substring = true)).onFirst().assertExists()
        assertEquals("the row's busy bar", 1, busy())
        afterTheDelay()
        assertEquals("the update is done", 0, busy())
        compose.onAllNodes(hasText(rvText(R.string.rv_geodata_updated), substring = true)).onFirst().assertExists()
    }

    /** 活動's 出站模式 switches the mode, which 活動 then names: 規則 to 全域 (策略, kept composed, names 全域 in its segments). */
    @Test
    fun activitysModeActionSwitchesTheMode() {
        app(ACTIVITY)
        // The outbound card's row, which names the mode under 出站模式; the hero's action of the same name switches it.
        val row = { mode: Int -> compose.onAllNodes(hasText(rvText(R.string.act_mode)) and hasText(rvText(mode)) and hasClickAction()).fetchSemanticsNodes().size }
        assertEquals("規則 at first", 1, row(R.string.rv_mode_rule))
        tap(compose.onAllNodes(hasText(rvText(R.string.act_mode)) and hasClickAction() and !hasText(rvText(R.string.rv_mode_rule))).onFirst())
        assertEquals("全域 now", 1, row(R.string.mode_global))
    }

    /** 活動's 更多 opens 設定, as the app's does, from a touch on its disc. */
    @Test
    fun activitysMoreOpensSettingsFromItsDisc() = moreOpensSettings(onLabel = false)

    /** 活動's 更多 opens 設定 from a touch on its label too. */
    @Test
    fun activitysMoreOpensSettingsFromItsLabel() = moreOpensSettings(onLabel = true)

    private fun moreOpensSettings(onLabel: Boolean) {
        app(ACTIVITY, still = false)
        val label = compose.onAllNodesWithText(rvText(R.string.rv_more), useUnmergedTree = true).onFirst()
        val target = if (onLabel) label else label.onParent().onParent().onChildren().filterToOne(hasClickAction())
        target.performTouchInput { click() }
        compose.waitForIdle()
        compose.onNode(hasText(rvText(R.string.hub_settings)) and isHeading()).assertIsDisplayed()
    }

    /** The sample on [routes]; [still] stops the clock, so each test moves it on itself. */
    private fun app(vararg routes: String, still: Boolean = true) {
        compose.setContent { RvPreviewApp(RvMotionOptions(), RvSampleStart(routes = routes.toList())) }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = !still
    }

    /** The control named [label], by its text or its description. */
    private fun named(label: String) = compose.onAllNodes((hasText(label) or hasContentDescription(label)) and hasClickAction()).onFirst()

    /**
     * Taps the control named [label] (scrolled into view first when it is in the page's scroll, with the clock running on,
     * as a scroll needs frames), then lets a frame draw its answer.
     */
    private fun tap(label: String, scroll: Boolean = false) = tap(named(label), scroll)

    private fun tap(node: SemanticsNodeInteraction, scroll: Boolean = false) {
        if (scroll) {
            compose.mainClock.autoAdvance = true
            node.performScrollTo()
            compose.mainClock.autoAdvance = false
        }
        node.performSemanticsAction(SemanticsActions.OnClick)
        // A click that writes state itself (not through a coroutine) asks for no frame while the clock stands.
        compose.runOnUiThread { Snapshot.sendApplyNotifications() }
        compose.mainClock.advanceTimeBy(FRAMES_MS)
    }

    /** Taps the control named [label] with the clock running on. */
    private fun tapNow(label: String) {
        named(label).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
    }

    /** Picks [item] of the chip showing [chip]: its menu's entry, as the chip offers each to TalkBack too. */
    private fun pick(chip: String, item: String) {
        val entry = named(chip).fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == item }
        compose.runOnUiThread { entry.action() }
        compose.waitForIdle()
    }

    private fun afterTheDelay() = compose.mainClock.advanceTimeBy(RV_TEST_MS + SETTLE_MS)

    /** The busy bars on screen: every [dev.doona.android.designsystem.rv.RvBusy] is an indeterminate progress bar. */
    private fun busy() = compose.onAllNodes(INDETERMINATE, useUnmergedTree = true).fetchSemanticsNodes().size

    /** Subscription rows that say they were updated now (10:24). */
    private fun updatedNow() = compose.onAllNodes(hasText(" / $NOW ", substring = true)).fetchSemanticsNodes().size

    private fun latency(ms: Int) = RuntimeEnvironment.getApplication().getString(R.string.latency_ms, ms)

    private companion object {
        val INDETERMINATE = SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate)
        const val FRAMES_MS = 100L

        /** Past the last result's fade and stagger down a list. */
        const val SETTLE_MS = 2_000L

        /** [RvData]'s now and its subscriptions' last update, as the pages write a time. */
        const val NOW = "10:24"
        const val UPDATED = "06:00"
        const val TEST = "test"
        const val UPDATE = "update"
    }
}
