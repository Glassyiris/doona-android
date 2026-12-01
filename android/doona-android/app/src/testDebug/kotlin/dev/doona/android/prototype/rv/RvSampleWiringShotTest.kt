package dev.doona.android.prototype.rv

import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import dev.doona.android.R
import dev.doona.android.prototype.rv.config.RvConfigPreviewRoutes
import dev.doona.android.prototype.rv.policy.RvPolicyData
import dev.doona.android.prototype.rv.policy.RvPolicyEditRoutes
import dev.doona.android.prototype.rv.policy.RvPolicyPreviewRoutes
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The pages the sample opens now that had no golden of the sample's own: the app's group editor on the sample's first
 * group (`proto-rv-sample-group-editor-*`), its 新增成員 (`-group-members-`) and 預設 (`-group-option-`) over it, 策略's
 * 新增群組 (`-group-new-`), and 設定檔's 範本 (`-config-template-`). Each is opened in the sample app as the owner reaches it.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class RvSampleWiringShotTest {
    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val utc = Utc()

    @Before
    fun instant() = rvAnimatorScale(0f)

    @After
    fun restoreScale() = rvAnimatorScale(1f)

    @Test
    fun groupEditorLight() = compose.rvShot("sample-group-editor", dark = false) { App(RvPolicyPreviewRoutes.POLICY, EDITOR) }

    @Test
    fun groupMembersLight() = compose.rvShot("sample-group-members", dark = false, before = { tap(R.string.rv_group_edit_add_member) }) { App(RvPolicyPreviewRoutes.POLICY, EDITOR) }

    @Test
    fun groupOptionLight() = compose.rvShot("sample-group-option", dark = false, before = { tap(R.string.rv_group_edit_default) }) { App(RvPolicyPreviewRoutes.POLICY, EDITOR) }

    @Test
    fun groupNewLight() = compose.rvShot("sample-group-new", dark = false) { App(RvPolicyPreviewRoutes.POLICY, RvPolicyEditRoutes.GROUP_NEW) }

    @Test
    fun configTemplateLight() = compose.rvShot("sample-config-template", dark = false) { App(SETTINGS, RvConfigPreviewRoutes.OVERVIEW, RvConfigPreviewRoutes.TEMPLATE) }

    @Composable
    private fun App(vararg routes: String) = RvPreviewApp(RvMotionOptions(), RvSampleStart(routes = routes.toList()))

    private fun tap(id: Int) {
        compose.onAllNodes(hasText(rvText(id)) and hasClickAction()).onFirst().performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
    }

    private companion object {
        val EDITOR = "${RvPolicyEditRoutes.GROUP_EDIT}:${RvPolicyData.groups.first().id}"
    }
}
