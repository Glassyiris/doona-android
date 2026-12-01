package dev.doona.android.prototype.rv

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import dev.doona.android.R
import dev.doona.android.feature.diagnostics.RvDiagPageKind
import dev.doona.android.prototype.rv.policy.RvPolicyData
import dev.doona.android.prototype.rv.policy.RvPolicyPreviewRoutes
import dev.doona.android.prototype.rv.settings.RvSettingsPreviewRoutes
import dev.doona.android.prototype.rv.subs.RvSubsRoutes
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The sample opens what the app opens: each entry wired to a page the app pushes is tapped, its page's title is the one
 * heading, and back returns. At animator scale 0, so a push or a pop is over at once.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class RvSampleWiringTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun instant() = rvAnimatorScale(0f)

    @After
    fun restoreScale() = rvAnimatorScale(1f)

    /** A group's 編輯 opens the editor; its 新增成員 and 預設 open their pages over it. */
    @Test
    fun aGroupsEditOpensTheEditorAndItsPages() {
        app(RvPolicyPreviewRoutes.POLICY, "${RvPolicyPreviewRoutes.GROUP}:${RvPolicyData.groups.first().id}")
        compose.onNodeWithContentDescription(rvText(R.string.rv_menu_edit)).performClick()
        heading(R.string.rv_group_edit_title)
        opensAndGoesBack(rvText(R.string.rv_group_edit_add_member), R.string.rv_group_edit_add_member, R.string.rv_group_edit_title)
        opensAndGoesBack(rvText(R.string.rv_group_edit_default), R.string.rv_group_edit_default, R.string.rv_group_edit_title)
        opensAndGoesBack(rvText(R.string.rv_group_edit_exit), R.string.rv_group_edit_exit, R.string.rv_group_edit_title)
    }

    /** 策略's 新增規則 opens the rule page on a new rule, and 設定檔 the configuration's overview. */
    @Test
    fun policyOpensANewRuleAndTheConfiguration() {
        app(RvPolicyPreviewRoutes.POLICY)
        // The tab's title is no heading: back on the tab, its 新增規則 row shows again.
        opensAndGoesBack(rvText(R.string.rv_policy_new_rule), R.string.rv_rule_edit_title, null)
        compose.onAllNodes(hasText(rvText(R.string.rv_policy_new_rule))).assertCountEquals(1)
        opensAndGoesBack(rvText(R.string.rv_config_title), R.string.rv_config_title, null)
    }

    /** 設定's 設定檔 opens the overview, whose rows open 版本紀錄, 範本 and a file's source. */
    @Test
    fun settingsConfigurationOpensTheOverviewAndItsPages() {
        app(SETTINGS)
        opensAndGoesBack(rvText(R.string.rv_config_title), R.string.rv_config_title, R.string.hub_settings, keep = true)
        opensAndGoesBack(rvText(R.string.rv_config_history), R.string.rv_config_history, R.string.rv_config_title)
        opensAndGoesBack(rvText(R.string.rv_policy_template), R.string.rv_policy_template, R.string.rv_config_title)
        opensAndGoesBack("rules/cn.dae", R.string.rv_config_source, R.string.rv_config_title)
    }

    /** Each of 診斷's rows opens its page. */
    @Test
    fun diagnosticsRowsOpenTheirPages() {
        app(SETTINGS, RvSettingsPreviewRoutes.DIAGNOSTICS)
        RvDiagPageKind.entries.forEach { opensAndGoesBack(rvText(it.title), it.title, R.string.rv_diag_overview) }
    }

    /** DNS's DNS 伺服器 and DNS 規則 open their pages, and a statement of DNS 規則 its own. */
    @Test
    fun dnsOpensItsServersAndRules() {
        app(SETTINGS, DNS)
        opensAndGoesBack(rvText(R.string.rv_config_dns_servers), R.string.rv_config_dns_servers, R.string.rv_settings_dns)
        opensAndGoesBack(rvText(R.string.rv_dns_rules_title), R.string.rv_dns_rules_title, R.string.rv_settings_dns, keep = true)
        opensAndGoesBack("qname(suffix: corp.example)", R.string.rv_dns_query_title, R.string.rv_dns_rules_title)
    }

    /** 生效設定's 路由測試 opens its page. */
    @Test
    fun effectiveConfigOpensRouteTrace() {
        app(SETTINGS, RvPolicyPreviewRoutes.EFFECTIVE)
        opensAndGoesBack(rvText(R.string.rv_trace_title), R.string.rv_trace_title, R.string.rv_effective_title)
    }

    /** 節點's 新增節點 opens 訂閱 with the add-node sheet, as the app's; its clipboard row pastes a link and 取消 closes it. */
    @Test
    fun addNodeOpensSubscriptionsWithItsSheet() {
        app("${RvSubsRoutes.LIST}:${RvSubsRoutes.ADD_NODE}")
        compose.onAllNodes(hasText(rvText(R.string.rv_addnode))).assertCountEquals(1)
        compose.onAllNodes(hasText(rvText(R.string.rv_add_clipboard)) and hasClickAction()).onFirst().performClick()
        compose.waitForIdle()
        compose.onAllNodes(hasText("203.0.113.24", substring = true)).onFirst().assertExists()
        compose.onAllNodes(hasText(rvText(R.string.rv_cancel)) and hasClickAction()).onFirst().performClick()
        compose.waitForIdle()
        compose.onAllNodes(hasText(rvText(R.string.rv_addnode))).assertCountEquals(0)
    }

    private fun app(vararg routes: String) = compose.setContent { RvPreviewApp(RvMotionOptions(), RvSampleStart(routes = routes.toList())) }

    /**
     * Taps the entry showing [entry] (by its click action: a floating button may cover the row), checks [title] heads the
     * page it opened, then goes back to [under], when it is a heading (unless [keep]).
     */
    private fun opensAndGoesBack(entry: String, title: Int, under: Int?, keep: Boolean = false) {
        compose.onAllNodes(hasText(entry, substring = true) and hasClickAction()).onFirst().performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        heading(title)
        if (keep) return
        compose.onNodeWithContentDescription(rvText(R.string.ui_back)).performClick()
        compose.waitForIdle()
        under?.let(::heading)
    }

    private fun heading(id: Int) = compose.onAllNodes(hasText(rvText(id)) and isHeading()).assertCountEquals(1)
}
