package dev.doona.android.app

import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.designsystem.rv.RvTheme
import dev.doona.android.designsystem.rv.rvSystemScheme
import dev.doona.android.feature.activity.RvHeroPager
import dev.doona.android.feature.activity.RvHeroPages
import dev.doona.android.feature.activity.rememberRvHeroPager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/**
 * The finger between the tab roots ([RvKept]): a horizontal drag moves the strip 1:1, a fling or a drag past a third
 * of the width switches, a shorter one springs back, nothing goes past the first tab, a drag 活動's hero pager or a
 * vertical scroll takes leaves the strip alone, and back on a tab root draws 活動 in with the gesture.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RvTabSwipeTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var stack: MutableList<NavKey>
    private lateinit var back: OnBackPressedDispatcher
    private lateinit var hero: RvHeroPager
    private lateinit var scroll: ScrollState

    private fun start(vararg keys: NavKey) {
        compose.setContent {
            RvTheme(rvSystemScheme(false), false) {
                val backStack = rememberNavBackStack(*keys)
                stack = backStack
                back = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
                RvNavHost(backStack, Modifier.fillMaxSize()) {
                    entry<ActivityKey> { Activity() }
                    entry<PoliciesKey> { Page("policies") }
                    entry<SettingsKey> { Page("settings") }
                }
            }
        }
        compose.waitForIdle()
    }

    /** 活動 as the app has it: a page that scrolls, the hero pager near its top. */
    @Composable
    private fun Activity() {
        hero = rememberRvHeroPager(2)
        scroll = rememberScrollState()
        Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
            BasicText("activity")
            RvHeroPages(hero, listOf("a", "b"), Modifier.height(HERO).testTag(HERO_TAG)) { BasicText("view $it") }
            Spacer(Modifier.height(TALL))
        }
    }

    @Composable
    private fun Page(name: String) {
        Box(Modifier.fillMaxSize()) { BasicText(name) }
    }

    private val width: Float get() = compose.onRoot().fetchSemanticsNode().size.width.toFloat()

    /** The left edge of [name]'s page (its text stands at its top left). */
    private fun leftOf(name: String): Float = compose.onNodeWithText(name, useUnmergedTree = true).fetchSemanticsNode().positionInRoot.x

    private fun touch(block: TouchInjectionScope.() -> Unit) {
        compose.onRoot().performTouchInput(block)
        compose.waitForIdle()
    }

    /** Puts a finger down low on the page and drags it past the touch slop leftward ([way] -1) or rightward (1). */
    private fun grab(way: Float = -1f) = touch {
        down(Offset(width * HALF, height * LOW))
        moveBy(Offset(way * (viewConfiguration.touchSlop + 1f), 0f))
    }

    /** Drags [dx] slowly, in steps, then holds still before letting go, so the release has no speed. */
    private fun slowDrag(dx: Float) = touch {
        down(Offset(width * HALF, height * LOW))
        repeat(STEPS) { moveBy(Offset(dx / STEPS, 0f), delayMillis = SLOW_MS) }
        advanceEventTime(STILL_MS)
        up()
    }

    private fun frames(n: Int) = repeat(n) {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    @Test
    fun theStripFollowsTheFingerOneToOne() {
        start(ActivityKey)
        grab()
        val before = leftOf("activity")
        touch { moveBy(Offset(-STEP, 0f)) }
        assertEquals("a step left moves 活動 as far", before - STEP, leftOf("activity"), PIXEL)
        touch { moveBy(Offset(STEP / 2, 0f)) }
        assertEquals("and back with the finger", before - STEP / 2, leftOf("activity"), PIXEL)
        touch { up() }
    }

    @Test
    fun aFlingSwitchesToTheNextTab() {
        start(ActivityKey)
        touch { swipe(Offset(width * HALF, height * LOW), Offset(width * (HALF - FLING_SHARE), height * LOW), FLING_MS) }
        assertEquals(listOf(ActivityKey, PoliciesKey), stack.toList())
        assertEquals("策略 settles in place", 0f, leftOf("policies"), PIXEL)
    }

    @Test
    fun aSlowDragPastAThirdSwitchesAndAShorterOneSpringsBack() {
        start(ActivityKey, PoliciesKey)
        slowDrag(-width * SHORT_SHARE)
        assertEquals("short of a third, nothing switches", listOf(ActivityKey, PoliciesKey), stack.toList())
        assertEquals("策略 is back in place", 0f, leftOf("policies"), PIXEL)

        slowDrag(width * LONG_SHARE)
        assertEquals("past a third, to the tab on the left", listOf<NavKey>(ActivityKey), stack.toList())
        assertEquals(0f, leftOf("activity"), PIXEL)
    }

    @Test
    fun nothingGoesPastTheFirstTab() {
        start(ActivityKey)
        grab(way = 1f)
        touch { moveBy(Offset(STEP, 0f)) }
        assertEquals("活動 holds still", 0f, leftOf("activity"), PIXEL)
        touch { up() }
        assertEquals(listOf<NavKey>(ActivityKey), stack.toList())
    }

    @Test
    fun aDragOnTheHeroPagerMovesThePagerNotTheTabs() {
        start(ActivityKey)
        compose.onNodeWithTag(HERO_TAG).performTouchInput {
            down(center)
            repeat(STEPS) { moveBy(Offset(-width / STEPS * LONG_SHARE, 0f)) }
        }
        compose.waitForIdle()
        assertTrue("the pager moves: ${hero.at.value}", hero.at.value > 0f)
        assertEquals("活動 holds still", 0f, leftOf("activity"), PIXEL)
        compose.onNodeWithTag(HERO_TAG).performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf<NavKey>(ActivityKey), stack.toList())
    }

    @Test
    fun aVerticalScrollLeavesTheStripAlone() {
        start(ActivityKey)
        touch {
            down(Offset(width * HALF, height * LOW))
            repeat(STEPS) { moveBy(Offset(-SIDLE, -STEP)) }
        }
        assertTrue("the page scrolls: ${scroll.value}", scroll.value > 0)
        assertEquals("活動 holds still", 0f, leftOf("activity"), PIXEL)
        touch { up() }
        assertEquals(listOf<NavKey>(ActivityKey), stack.toList())
    }

    @Test
    fun backOnATabRootDrawsActivityInWithTheGestureAndACancelSpringsBack() {
        start(ActivityKey, PoliciesKey)
        compose.mainClock.autoAdvance = false
        compose.runOnIdle {
            back.dispatchOnBackStarted(BackEventCompat(EDGE_X, EDGE_Y, 0f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackProgressed(BackEventCompat(EDGE_X * 2, EDGE_Y, HALF, BackEventCompat.EDGE_LEFT))
        }
        frames(2)
        assertEquals("策略 is half way out to the right", width * HALF, leftOf("policies"), PIXEL)
        compose.runOnIdle { back.dispatchOnBackCancelled() }
        frames(SETTLE_FRAMES)
        assertEquals(listOf(ActivityKey, PoliciesKey), stack.toList())
        assertEquals("策略 is back in place", 0f, leftOf("policies"), PIXEL)

        compose.runOnIdle {
            back.dispatchOnBackStarted(BackEventCompat(EDGE_X, EDGE_Y, 0f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackProgressed(BackEventCompat(EDGE_X * 2, EDGE_Y, HALF, BackEventCompat.EDGE_LEFT))
        }
        frames(2)
        compose.runOnIdle { back.onBackPressed() }
        frames(SETTLE_FRAMES)
        assertEquals(listOf<NavKey>(ActivityKey), stack.toList())
        assertEquals("活動 settles in place", 0f, leftOf("activity"), PIXEL)
    }
}

private const val HERO_TAG = "hero"
private val HERO = 120.dp
private val TALL = 3000.dp
private const val HALF = 0.5f
private const val LOW = 0.8f
private const val STEP = 40f
private const val SIDLE = 4f
private const val PIXEL = 1f
private const val STEPS = 10
private const val SLOW_MS = 50L
private const val STILL_MS = 200L
private const val FLING_MS = 50L
private const val FLING_SHARE = 0.25f
private const val SHORT_SHARE = 0.2f
private const val LONG_SHARE = 0.45f

/** Long enough for the tab switch's spring ([dev.doona.android.designsystem.rv.RvMotion.TAB_MS]) to come to rest. */
private const val SETTLE_FRAMES = 40
private const val EDGE_X = 4f
private const val EDGE_Y = 800f
