package dev.doona.android.app

import android.provider.Settings
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.designsystem.rv.RvTheme
import dev.doona.android.designsystem.rv.rvSystemScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The predictive back ([rvSceneBack]) as [RvNavHost] plays it: from either edge the finger scrubs the pop, the page on top
 * going right by the gesture's share of the width and the page under it coming back from a quarter of the width to the
 * left in step; the commit goes on from there without a jump, and at animator scale 0 nothing moves.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp-xhdpi")
class RvBackPreviewTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var back: OnBackPressedDispatcher

    @Composable
    private fun Host() {
        RvTheme(rvSystemScheme(false), false) {
            val backStack = rememberNavBackStack(ActivityKey, PoliciesKey, GroupKey("g"))
            back = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            RvNavHost(backStack, Modifier.fillMaxSize()) {
                entry<ActivityKey> { Page("activity") }
                entry<PoliciesKey> { Page("policies") }
                entry<GroupKey> { key -> Page("group ${key.groupId}") }
            }
        }
    }

    /** A page filling the screen, [name] at its top left, so the page's shift shows in where the name is. */
    @Composable
    private fun Page(name: String) = Box(Modifier.fillMaxSize()) { BasicText(name) }

    private fun start() {
        compose.setContent { Host() }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
    }

    private fun swipe(edge: Int) {
        val x = if (edge == BackEventCompat.EDGE_LEFT) EDGE_X else width() - EDGE_X
        compose.runOnIdle {
            back.dispatchOnBackStarted(BackEventCompat(x, EDGE_Y, 0f, edge))
            back.dispatchOnBackProgressed(BackEventCompat(x, EDGE_Y, HALF, edge))
        }
        frames(PIPELINE_FRAMES + 2)
    }

    @Test
    fun aSwipeFromTheLeftScrubsThePop() = scrub(BackEventCompat.EDGE_LEFT)

    @Test
    fun aSwipeFromTheRightScrubsThePopToo() = scrub(BackEventCompat.EDGE_RIGHT)

    private fun scrub(edge: Int) {
        start()
        val rest = page()
        swipe(edge)
        val now = page()
        assertEquals("the page keeps its size", rest.width, now.width, SLACK_PX)
        assertEquals("the page goes right by the gesture's share of the width", width() * HALF, now.left, SLACK_PX)
        val under = compose.onAllNodesWithText("policies").fetchSemanticsNodes().single().boundsInRoot.left
        assertEquals("the page under comes back in step from a quarter to the left", -width() * (1f - HALF) / RvMotion.PUSH_UNDER_PARTS, under, SLACK_PX)
    }

    /**
     * NavDisplay (Navigation 3 1.2.2) finishes a committed predictive back on the preview's own transition, whatever
     * popTransitionSpec says (measured: a pop spec sliding both pages half a screen changed no frame): the page goes on
     * right from where the finger left it, never back toward the edge.
     */
    @Test
    fun aCommittedSwipeGoesOnFromThePreview() {
        start()
        swipe(BackEventCompat.EDGE_LEFT)
        val held = page()
        compose.runOnIdle { back.onBackPressed() }
        var last = held
        repeat(PIPELINE_FRAMES + 2) {
            frames(1)
            if (shown("group g") == 0) return@repeat
            val now = page()
            assertTrue("the page slid back toward the edge: ${last.left} to ${now.left}", now.left >= last.left - 1f)
            last = now
        }
        frames(SETTLE_FRAMES)
        assertEquals(0, shown("group g"))
        assertEquals(1, shown("policies"))
    }

    @Test
    fun atAnimatorScaleZeroThePreviewMovesNothing() {
        Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        start()
        val rest = page()
        swipe(BackEventCompat.EDGE_LEFT)
        if (shown("group g") == 1) assertEquals(rest, page())
        compose.runOnIdle { back.dispatchOnBackCancelled() }
        frames(2)
        assertEquals(rest, page())
    }

    /** Where the top page's name is drawn, in px. */
    private fun page(): Rect = compose.onAllNodesWithText("group g").fetchSemanticsNodes().single().boundsInRoot

    private fun shown(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().size

    private fun width(): Float = compose.onRoot().fetchSemanticsNode().size.width.toFloat()

    private fun frames(n: Int) = repeat(n) {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    private companion object {
        const val PIPELINE_FRAMES = 3
        const val SETTLE_FRAMES = 30
        const val EDGE_X = 4f
        const val EDGE_Y = 800f
        const val HALF = 0.5f

        /** Rounding, and a frame's step of the seek. */
        const val SLACK_PX = 4f
    }
}
