package dev.doona.android.prototype.rv.policy

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RvMenuPanel
import dev.doona.android.designsystem.rv.RvMenuSize
import dev.doona.android.feature.model.RvLabel
import dev.doona.android.prototype.rv.RV_FS115
import dev.doona.android.prototype.rv.RV_FS200
import dev.doona.android.prototype.rv.RvActivityScreenSample
import dev.doona.android.prototype.rv.Utc
import dev.doona.android.prototype.rv.assertWhole
import dev.doona.android.prototype.rv.data.RvData
import dev.doona.android.prototype.rv.rvAnimatorScale
import dev.doona.android.prototype.rv.rvContent
import dev.doona.android.prototype.rv.rvSampleActivity
import dev.doona.android.prototype.rv.rvShot
import dev.doona.android.prototype.rv.rvText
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
 * 活動 with 串流 choosing TCP and UDP apart (design B, the owner's pick of 2026-11-25), Taipei 04 on TCP and Hong Kong 01
 * on UDP, light, dark, fs115 and fs200, whole: a network a line and the group's glyph in place of a flag
 * (`proto-rv-netsel-activity-*`). The group page's switch and 套用到 are the app's RvGroupPage, pinned by RvGroupPageTest
 * and RvGroupFullShotTest.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class RvNetworkShotTest {
    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val utc = Utc()

    @Test
    @Config(qualifiers = ACTIVITY)
    fun activityLight() = page(ACTIVITY_NAME, dark = false) { Activity() }

    @Test
    @Config(qualifiers = ACTIVITY)
    fun activityDark() = page(ACTIVITY_NAME, dark = true) { Activity() }

    @Test
    @Config(qualifiers = ACTIVITY_FS115)
    fun activityFs115() = page(ACTIVITY_NAME, fontScale = RV_FS115) { Activity() }

    @Test
    @Config(qualifiers = ACTIVITY_FS200)
    fun activityFs200() = page(ACTIVITY_NAME, fontScale = RV_FS200) { Activity() }

    /** 活動 gives each of 串流's networks a line of its own, with no separator at a line's end. */
    @Test
    @Config(qualifiers = ACTIVITY)
    fun activityNamesANetworkALine() {
        compose.rvContent(dark = false) { Activity() }
        assertTrue(lines().toString(), "TCP Taipei 04\nUDP Hong Kong 01" in lines())
    }

    /** Two nodes in one region keep the region's flag; two regions lead with the group's glyph (checked on the goldens). */
    @Test
    @Config(qualifiers = ACTIVITY)
    fun activityOneRegionNamesBoth() {
        val udp = RvNetworkSample.rulesOneRegion.first { RvLabel.Res(it.group) == RvNetworkSample.group.name }.udpNodeId
        compose.rvContent(dark = false) { RvActivityScreenSample(rvSampleActivity(), onAction = {}, onConnect = {}, rules = RvNetworkSample.rulesOneRegion) }
        val name = RvNetworkSample.group.members.first { it.id == udp }.name
        assertTrue(lines().toString(), "TCP Taipei 04\nUDP $name" in lines())
    }

    // RvText binds a line's words (U+2060, no-break spaces); compare the words.
    private fun lines() = compose.onAllNodesWithText("UDP", substring = true, useUnmergedTree = true).fetchSemanticsNodes()
        .flatMap { it.config.getOrElse(SemanticsProperties.Text) { emptyList() } }
        .map { it.text.replace("⁠", "").replace(' ', ' ') }

    private fun page(name: String, dark: Boolean = false, fontScale: Float = 1f, before: () -> Unit = {}, content: @Composable () -> Unit) =
        compose.rvShot(name, dark, before = {
            assertWhole()
            before()
        }, fontScale = fontScale, content = content)

    @Composable
    private fun Activity() = RvActivityScreenSample(rvSampleActivity(), onAction = {}, onConnect = {}, rules = RvNetworkSample.rules)

    private companion object {
        const val ACTIVITY_NAME = "netsel-activity"

        /** 活動 whole (measured: 1970.5, 2015, 3212). */
        const val ACTIVITY = "+h1971dp"
        const val ACTIVITY_FS115 = "+h2015dp"
        const val ACTIVITY_FS200 = "+h3212dp"
    }
}
