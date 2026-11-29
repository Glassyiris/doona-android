package dev.doona.android.feature.perapp

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import dev.doona.android.feature.model.RvAppPolicy
import dev.doona.android.prototype.rv.Utc
import dev.doona.android.prototype.rv.rvContent
import dev.doona.android.prototype.rv.settings.RvPerAppData
import dev.doona.android.prototype.rv.settings.rvPerAppActions
import dev.doona.android.prototype.rv.settings.rvPerAppStateSample
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 依 App's transitions on a clock the test drives (motion lane mo-misc-b, m-44 and m-31): a search that still matches
 * keeps the app rows it had; one that matches none fades through to the caption, the apps still drawn as they go; 全部
 * folds the search and the apps away instead of cutting them.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class PerAppMotionTest {
    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val utc = Utc()

    private var state by mutableStateOf(rvPerAppStateSample(RvPerAppData.saved))

    @Test
    fun typingThatStillMatchesKeepsTheRows() {
        show()
        val row = id(APP)
        change { state = state.copy(query = "B") }
        compose.waitForIdle()
        change { state = state.copy(query = "Br") }
        compose.waitForIdle()
        assertEquals("the row of an app still matched is the one it was", row, id(APP))
    }

    @Test
    fun aSearchThatMatchesNoneFadesThrough() {
        show()
        pause { state = state.copy(query = "zzz") }
        assertEquals("the apps are still drawn as they fade", 1, count(APP))
        resume()
        assertEquals("then gone", 0, count(APP))
        assertEquals("for the caption", 1, count(NO_MATCH))
    }

    @Test
    fun allFoldsTheAppsAway() {
        show()
        pause { state = state.copy(draft = state.saved.copy(policy = RvAppPolicy.All)) }
        assertEquals("the apps fold away rather than cut", 1, count(APP))
        resume()
        assertEquals("until they have gone", 0, count(APP))
    }

    private fun show() = compose.rvContent(dark = false) { RvPerAppScreen(state, rvPerAppActions(), {}) }

    private fun change(write: () -> Unit) = compose.runOnIdle {
        write()
        Snapshot.sendApplyNotifications()
    }

    /** Runs [write] on a paused clock and lets two frames go. */
    private fun pause(write: () -> Unit) {
        compose.mainClock.autoAdvance = false
        change(write)
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
    }

    private fun resume() {
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    private fun count(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().size

    private fun id(text: String) = compose.onAllNodesWithText(text)[0].fetchSemanticsNode().id

    private companion object {
        const val APP = "Browser"
        const val NO_MATCH = "找不到符合的 App"
    }
}
