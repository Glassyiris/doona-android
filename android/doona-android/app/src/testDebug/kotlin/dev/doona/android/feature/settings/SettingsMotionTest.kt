package dev.doona.android.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvNoticeKind
import dev.doona.android.feature.model.RvGeoData
import dev.doona.android.prototype.rv.Utc
import dev.doona.android.prototype.rv.rvContent
import dev.doona.android.prototype.rv.settings.RV_SAMPLE_GEO_SHIPPED
import dev.doona.android.prototype.rv.settings.rvSampleSettings
import dev.doona.android.prototype.rv.settings.rvSampleVersions
import dev.doona.android.prototype.rv.settings.rvSettingsRoutes
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 設定's transitions on a clock the test drives (m-02, m-44): a failed save's banner leaves from its own slot as a
 * row does, and 新增至快速設定 folds away once the tile is added.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class SettingsMotionTest {
    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val utc = Utc()

    @Test
    fun theSaveBannerLeavesAsARow() {
        var failure by mutableStateOf<RvNotice?>(RvNotice(RvNoticeKind.Error, FAILED, null, RETRY, {}))
        compose.rvContent(dark = false) { Settings(failure = failure) }
        assertEquals(1, count(FAILED))
        compose.mainClock.autoAdvance = false
        change { failure = null }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        assertEquals("the banner shrinks away rather than vanish", 1, count(FAILED))
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals("until it has gone", 0, count(FAILED))
    }

    @Test
    fun theTileEntryFoldsAwayOnceAdded() {
        var added by mutableStateOf(false)
        compose.rvContent(dark = false) { Settings(tileAdded = added) }
        assertEquals(1, count(TILE))
        compose.mainClock.autoAdvance = false
        change { added = true }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        assertEquals("the entry folds away rather than vanish", 1, count(TILE))
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals("until it has gone", 0, count(TILE))
    }

    @Composable
    private fun Settings(failure: RvNotice? = null, tileAdded: Boolean = true) = RvSettingsScreen(
        rvSampleSettings().copy(tileAdded = tileAdded),
        rvSampleVersions.app,
        onChange = {},
        onOpenTheme = {},
        routes = rvSettingsRoutes(),
        geoData = RvGeoData(RV_SAMPLE_GEO_SHIPPED),
        saveFailure = failure,
    )

    private fun change(write: () -> Unit) = compose.runOnIdle {
        write()
        Snapshot.sendApplyNotifications()
    }

    private fun count(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size

    private companion object {
        const val FAILED = "Could not save"
        const val RETRY = "Retry"
        const val TILE = "新增至快速設定"
    }
}
