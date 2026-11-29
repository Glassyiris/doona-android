package dev.doona.android.prototype.rv

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RV_NAV_CONNECTIONS
import dev.doona.android.designsystem.rv.RvFloatingNav
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.designsystem.rv.rememberRvGlass
import kotlinx.coroutines.runBlocking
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
 * Tapping the selected tab again on a page whose scroll is a lazy list, as 連線's (motion m-09): the list glides back to
 * its first item in [RvMotion.TOP_MS], or is there at once with animations off.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class RvNavTopTest {
    @get:Rule
    val compose = createComposeRule()

    private val list = LazyListState()

    @After
    fun restoreScale() = rvAnimatorScale(1f)

    @Test
    fun theSelectedTabGlidesALazyListToItsTop() {
        show()
        compose.mainClock.autoAdvance = false
        reselect()
        compose.mainClock.advanceTimeBy(RvMotion.TOP_MS / 2L)
        assertTrue("halfway there, the list is on its way: ${list.firstVisibleItemIndex}", list.firstVisibleItemIndex in 1 until FAR)
        compose.mainClock.advanceTimeBy(RvMotion.TOP_MS.toLong())
        assertAtTop()
    }

    @Test
    fun withAnimationsOffTheSelectedTabSnapsALazyListToItsTop() {
        rvAnimatorScale(0f)
        show()
        compose.mainClock.autoAdvance = false
        reselect()
        compose.mainClock.advanceTimeByFrame()
        assertAtTop()
    }

    /** 連線's bar over a long lazy list scrolled [FAR] rows down. */
    private fun show() {
        compose.rvContent(dark = false) {
            Box(Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize(), list) { items(ROWS) { Box(Modifier.fillMaxWidth().height(64.dp)) } }
                RvFloatingNav(RV_NAV_CONNECTIONS, {}, rememberRvGlass(), list, WindowInsets(0), Modifier.align(Alignment.BottomCenter))
            }
        }
        compose.runOnIdle { runBlocking { list.scrollToItem(FAR) } }
        compose.waitForIdle()
    }

    private fun reselect() = compose.onNode(hasContentDescription(rvText(R.string.rv_nav_connections)) and hasClickAction()).performClick()

    private fun assertAtTop() {
        assertEquals("the first row is the top one", 0, list.firstVisibleItemIndex)
        assertEquals("at its very top", 0, list.firstVisibleItemScrollOffset)
    }

    private companion object {
        const val ROWS = 200
        const val FAR = 80
    }
}
