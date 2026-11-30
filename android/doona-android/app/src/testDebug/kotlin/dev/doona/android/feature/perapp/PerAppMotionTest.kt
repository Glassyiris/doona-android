package dev.doona.android.feature.perapp

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import dev.doona.android.feature.model.RvAppPolicy
import dev.doona.android.feature.model.RvPerApp
import dev.doona.android.prototype.rv.Utc
import dev.doona.android.prototype.rv.rvChange
import dev.doona.android.prototype.rv.rvContent
import dev.doona.android.prototype.rv.settings.RvPerAppData
import dev.doona.android.prototype.rv.settings.rvPerAppActions
import dev.doona.android.prototype.rv.settings.rvPerAppStateSample
import dev.doona.android.prototype.rv.settings.withApp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 依 App's transitions on a clock the test drives (motion lane mo-misc-b, m-44 and m-31; mo-nodes): a search that still
 * matches keeps the app rows it had, and those it leaves out fold away; one that matches none fades through to the
 * caption, the apps still drawn as they go; 全部 folds the search and the apps away instead of cutting them; 請至少勾選一個
 * App folds away when an app is checked.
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
        compose.rvChange { state = state.copy(query = "B") }
        compose.waitForIdle()
        compose.rvChange { state = state.copy(query = "Br") }
        compose.waitForIdle()
        assertEquals("the row of an app still matched is the one it was", row, id(APP))
    }

    @Test
    fun aNarrowerSearchFoldsTheOthersAway() {
        show()
        pause { state = state.copy(query = "Br") }
        assertEquals("an app the search leaves out folds away rather than vanish", 1, count(OTHER))
        resume()
        assertEquals("until it has gone", 0, count(OTHER))
        assertEquals("the app it matches stays", 1, count(APP))
    }

    @Test
    fun theNeedForAnAppFoldsAwayWhenOneIsChecked() {
        state = state.copy(draft = RvPerApp(RvAppPolicy.Only, emptySet()))
        show()
        assertEquals(1, count(NEEDS_APP))
        pause { state = state.withApp(state.shown.first().packageName, true) }
        assertEquals("the message folds away rather than vanish", 1, count(NEEDS_APP))
        resume()
        assertEquals("until it has gone", 0, count(NEEDS_APP))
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

    /** Runs [write] on a paused clock and lets two frames go. */
    private fun pause(write: () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.rvChange(write)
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
        const val OTHER = "Calendar"
        const val NEEDS_APP = "請至少勾選一個 App"
        const val NO_MATCH = "找不到符合的 App"
    }
}
