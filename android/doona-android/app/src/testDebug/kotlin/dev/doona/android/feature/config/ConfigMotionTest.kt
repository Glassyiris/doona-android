package dev.doona.android.feature.config

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.prototype.rv.Utc
import dev.doona.android.prototype.rv.rvContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 設定檔's transitions on a clock the test drives (m-21, m-13): the first read lands on the page that
 * waited for it, its sections fading in over what stood there; a form sheet keeps its form while it falls.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class ConfigMotionTest {
    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val utc = Utc()

    @Test
    fun theFirstReadFadesInOnThePageThatWaited() {
        var state by mutableStateOf<RvConfigState?>(null)
        compose.rvContent(dark = false) { RvConfigOverviewPage(state, onBack = {}) }
        assertEquals("before the read only 範本 stands under the title", 1, count(TEMPLATE))
        val page = titleId()
        compose.mainClock.autoAdvance = false
        change { state = RvConfigData.overview }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(RvMotion.HERO_FADE_MS / 2L)
        val fading = count(TEMPLATE)
        assertTrue("half way the sections fade in", count(FILES) > 0)
        compose.mainClock.advanceTimeBy(RvMotion.HERO_FADE_MS.toLong())
        assertEquals("over the waiting 範本, which has gone", fading - 1, count(TEMPLATE))
        assertEquals("on the page that waited", page, titleId())
    }

    @Test
    fun theRenameSheetKeepsTheNameWhileItFalls() {
        var rename by mutableStateOf<RvRevisionRename?>(RvRevisionRename(REV, NAME))
        compose.rvContent(dark = false) { RvRevisionRenameSheet(rename, { rename = it }, { _, _ -> }) }
        assertEquals(1, count(NAME))
        compose.mainClock.autoAdvance = false
        change { rename = null }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        assertEquals("the falling sheet still shows the name typed", 1, count(NAME))
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals("until it has gone", 0, count(NAME))
    }

    private fun change(write: () -> Unit) = compose.runOnIdle {
        write()
        Snapshot.sendApplyNotifications()
    }

    private fun count(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size

    private fun titleId() = compose.onAllNodesWithText(TITLE)[0].fetchSemanticsNode().id

    private companion object {
        const val TITLE = "設定檔"
        const val TEMPLATE = "範本"
        const val FILES = "檔案"
        const val NAME = "office-dns"
        const val REV = 8L
    }
}
