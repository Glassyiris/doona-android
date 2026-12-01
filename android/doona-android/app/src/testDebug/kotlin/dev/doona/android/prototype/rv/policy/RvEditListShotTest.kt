package dev.doona.android.prototype.rv.policy

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RvEditPart
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvNoticeKind
import dev.doona.android.feature.model.RvPolicyRule
import dev.doona.android.feature.policies.RvRulesPage
import dev.doona.android.feature.policies.title
import dev.doona.android.prototype.rv.Utc
import dev.doona.android.prototype.rv.assertWhole
import dev.doona.android.prototype.rv.rvShot
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Samples of the add and remove controls (owner 2026-11-26: 「要加要減的按鈕我都要看到」; on the right, 13:53), on the
 * native rule list, each whole page in one capture: a remove control at each row's end and an
 * add row ending the card, the confirm sheet (`-confirm`), a delete the phone could not store (`-failed`), and the list
 * after its last removal (`-empty`).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class RvEditListShotTest {
    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val utc = Utc()

    @Test
    @Config(qualifiers = WHOLE_RULES)
    fun rulesLight() = compose.rvShot("rules-remove", dark = false, before = { assertWhole() }) { Rules() }

    @Test
    @Config(qualifiers = WHOLE_RULES)
    fun rulesDark() = compose.rvShot("rules-remove", dark = true, before = { assertWhole() }) { Rules() }

    @Test
    fun rulesConfirmLight() = compose.rvShot("rules-remove-confirm", dark = false, windows = true, before = { pickFirstRemove() }) { Rules() }

    @Test
    fun rulesConfirmDark() = compose.rvShot("rules-remove-confirm", dark = true, windows = true, before = { pickFirstRemove() }) { Rules() }

    @Test
    @Config(qualifiers = WHOLE_RULES_FAILED)
    fun rulesFailedLight() = compose.rvShot("rules-remove-failed", dark = false, before = { assertWhole() }) { Rules(failed = true) }

    @Test
    @Config(qualifiers = WHOLE_RULES_FAILED)
    fun rulesFailedDark() = compose.rvShot("rules-remove-failed", dark = true, before = { assertWhole() }) { Rules(failed = true) }

    @Test
    fun rulesEmptyLight() = compose.rvShot("rules-remove-empty", dark = false) { Rules(RvNativeSample.restOnly) }

    @Test
    fun rulesEmptyDark() = compose.rvShot("rules-remove-empty", dark = true) { Rules(RvNativeSample.restOnly) }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.pickFirstRemove() {
        onAllNodesWithTag(RvEditPart.REMOVE)[0].performClick()
    }

    @Composable
    private fun Rules(rules: List<RvPolicyRule> = RvNativeSample.rules, failed: Boolean = false) {
        val banner = if (failed) {
            RvNotice(
                RvNoticeKind.Error,
                stringResource(R.string.rv_list_delete_failed_title, rules.first().match.title()),
                stringResource(R.string.rv_list_delete_failed_storage),
                stringResource(R.string.rv_retry),
                {},
                titleKeepWords = false,
            )
        } else {
            null
        }
        RvRulesPage(rules, emptyList(), editing = false, onBack = {}, banner = banner, removable = true)
    }

    private companion object {
        const val WHOLE_RULES = "+h1277dp"
        const val WHOLE_RULES_FAILED = "+h1402dp"
    }
}
