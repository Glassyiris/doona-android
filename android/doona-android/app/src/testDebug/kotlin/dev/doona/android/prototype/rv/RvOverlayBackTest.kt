package dev.doona.android.prototype.rv

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeWithVelocity
import androidx.compose.ui.unit.Dp
import androidx.core.view.drawToBitmap
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.findViewTreeNavigationEventDispatcherOwner
import com.github.takahirom.roborazzi.captureRoboImage
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RV_MENU
import dev.doona.android.designsystem.rv.RvInfoSheet
import dev.doona.android.designsystem.rv.RvMenu
import dev.doona.android.designsystem.rv.RvMenuItem
import dev.doona.android.designsystem.rv.RvMotion
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

/**
 * A sheet and a menu each in its own window, on a clock the test drives (m-11, m-12): the system's predictive back,
 * sent to the overlay's own window, moves the sheet down and shrinks the menu with the gesture; cancelled, each goes back
 * to open and stays; completed, it is dismissed once and closes from where the gesture left it. Closed while it still
 * comes in, each goes back from where it got to instead of vanishing. With animations off the finger still moves the
 * sheet (owner item a11y-pull) and what follows is instant. A sheet flung down leaves at the finger's speed and falls on
 * (mo-shared); opened again on its way, it comes back into place.
 * `proto-rv-sheet-back-frames-light` and `proto-rv-menu-back-frames-light`: open, half the gesture, then the close
 * after it completes.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class RvOverlayBackTest {
    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val utc = Utc()

    private var open by mutableStateOf(false)
    private var dismissed = 0

    @After
    fun animatorScaleBack() = rvAnimatorScale(1f)

    @Test
    fun theSheetFollowsAPredictiveBackAndACancelPutsItBack() {
        sheet()
        val rest = cardTop()
        val back = overlayBack()
        compose.runOnIdle {
            back.backStarted(NavigationEvent(swipeEdge = NavigationEvent.EDGE_LEFT))
            back.backProgressed(NavigationEvent(touchX = EDGE_X, touchY = EDGE_Y, progress = HALF, swipeEdge = NavigationEvent.EDGE_LEFT))
        }
        compose.mainClock.advanceTimeByFrame()
        assertTrue("half the gesture moves the card down: ${cardTop()} from $rest", cardTop() > rest + MOVED)
        compose.runOnIdle { back.backCancelled() }
        compose.mainClock.advanceTimeBy(SETTLE_MS)
        assertEquals("a cancel puts it back in place", rest.value, cardTop().value, NEAR)
        assertEquals("and keeps it open", 0, dismissed)
        assertTrue(open)
        compose.onAllNodes(isDialog()).assertCountIs(1, "the sheet is still up")
    }

    @Test
    fun aCompletedBackDismissesTheSheetOnceAndItClosesFromWhereTheGestureLeftIt() {
        sheet()
        val rest = cardTop()
        val back = overlayBack()
        compose.runOnIdle {
            back.backStarted(NavigationEvent(swipeEdge = NavigationEvent.EDGE_LEFT))
            back.backProgressed(NavigationEvent(touchX = EDGE_X, touchY = EDGE_Y, progress = HALF, swipeEdge = NavigationEvent.EDGE_LEFT))
        }
        compose.mainClock.advanceTimeByFrame()
        val half = cardTop()
        compose.runOnIdle { back.backCompleted() }
        compose.mainClock.advanceTimeByFrame()
        assertEquals("dismissed once, by the gesture alone", 1, dismissed)
        assertTrue("the close carries on down from the gesture's place, no jump back up: ${cardTop()}, $half", cardTop() >= half - NEAR.toDp() && cardTop() > rest)
        compose.mainClock.advanceTimeBy(RvMotion.MENU_OUT_MS * 2L)
        compose.onAllNodes(isDialog()).assertCountIs(0, "closed, its window is gone")
        assertEquals(1, dismissed)
    }

    @Test
    fun withAnimationsOffTheFingerStillMovesTheSheetAndACancelIsInstant() {
        rvAnimatorScale(0f)
        sheet()
        val rest = cardTop()
        val back = overlayBack()
        compose.runOnIdle {
            back.backStarted(NavigationEvent(swipeEdge = NavigationEvent.EDGE_LEFT))
            back.backProgressed(NavigationEvent(touchX = EDGE_X, touchY = EDGE_Y, progress = HALF, swipeEdge = NavigationEvent.EDGE_LEFT))
        }
        compose.mainClock.advanceTimeByFrame()
        assertTrue("the finger places it", cardTop() > rest + MOVED)
        compose.runOnIdle { back.backCancelled() }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        assertEquals("back in place at once", rest.value, cardTop().value, NEAR)
    }

    @Test
    fun aSheetClosedWhileItRisesFallsBackFromWhereItGotTo() {
        sheet(settle = false)
        compose.mainClock.advanceTimeBy(RvMotion.MENU_MS / 2L)
        val mid = cardTop()
        open = false
        // The frame that hears of the close still draws the rise's next step; from the next one it falls.
        compose.mainClock.advanceTimeByFrame()
        val turn = cardTop()
        compose.mainClock.advanceTimeByFrame()
        compose.onAllNodes(isDialog()).assertCountIs(1, "the window stays while it falls")
        assertTrue("it turns round near where it got to: $turn from $mid", turn > mid - TURN)
        assertTrue("and falls from there: ${cardTop()} from $turn", cardTop() > turn)
        compose.mainClock.advanceTimeBy(RvMotion.MENU_OUT_MS * 2L)
        compose.onAllNodes(isDialog()).assertCountIs(0, "then it is gone")
    }

    /** A flick down: the card leaves at the finger's speed, not from rest, and falls on without stopping (mo-shared). */
    @Test
    fun aFlungSheetGoesOnDownAtTheFingersSpeed() {
        sheet()
        flick()
        val tops = (0..FALL_FRAMES).map {
            compose.mainClock.advanceTimeByFrame()
            // Past the screen's edge too: its window's bounds would cut it.
            compose.onNodeWithText(TITLE).getUnclippedBoundsInRoot().top
        }
        val steps = tops.zipWithNext { a, b -> (b - a).value }
        val finger = FLICK_DP_S * FRAME_MS / MS_PER_S
        assertTrue("it leaves at the finger's pace, about ${finger.toInt()} dp a frame: $steps", steps.take(FALL_FRAMES / 2).max() > finger * CARRIED)
        assertTrue("and never stops or turns back on its way: $steps", steps.all { it >= 0f })
        assertEquals("dismissed once", 1, dismissed)
        compose.mainClock.advanceTimeBy(RvMotion.MENU_OUT_MS * 2L)
        compose.onAllNodes(isDialog()).assertCountIs(0, "closed, its window is gone")
    }

    @Test
    fun aSheetOpenedAgainWhileItFallsAfterAFlingComesBackIntoPlace() {
        sheet()
        val rest = cardTop()
        flick()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        open = true
        compose.mainClock.advanceTimeBy(SETTLE_MS)
        assertEquals("all the way back, not where the fling left it", rest.value, cardTop().value, NEAR)
        compose.onAllNodes(isDialog()).assertCountIs(1, "and up")
    }

    /** A drag down the card that lets go at [FLICK_DP_S]. */
    private fun flick() {
        val px = compose.density.density
        compose.onNodeWithText(TITLE).performTouchInput { swipeWithVelocity(center, center + Offset(0f, FLICK_DP * px), FLICK_DP_S * px, FLICK_MS) }
    }

    @Test
    fun theMenuFollowsAPredictiveBackAndACompletedOneDismissesItOnce() {
        menu()
        val full = menuWidth()
        val back = overlayBack()
        compose.runOnIdle {
            back.backStarted(NavigationEvent(swipeEdge = NavigationEvent.EDGE_LEFT))
            back.backProgressed(NavigationEvent(touchX = EDGE_X, touchY = EDGE_Y, progress = HALF, swipeEdge = NavigationEvent.EDGE_LEFT))
        }
        compose.mainClock.advanceTimeByFrame()
        assertTrue("half the gesture shrinks the menu: ${menuWidth()} of $full", menuWidth() < full - MOVED)
        compose.runOnIdle { back.backCancelled() }
        compose.mainClock.advanceTimeBy(SETTLE_MS)
        assertEquals("a cancel opens it again", full.value, menuWidth().value, NEAR)
        assertEquals(0, dismissed)
        compose.runOnIdle {
            back.backStarted(NavigationEvent(swipeEdge = NavigationEvent.EDGE_LEFT))
            back.backProgressed(NavigationEvent(touchX = EDGE_X, touchY = EDGE_Y, progress = HALF, swipeEdge = NavigationEvent.EDGE_LEFT))
        }
        compose.mainClock.advanceTimeByFrame()
        val half = menuWidth()
        compose.runOnIdle { back.backCompleted() }
        compose.mainClock.advanceTimeByFrame()
        assertEquals("dismissed once", 1, dismissed)
        assertTrue("it closes from where the gesture left it", menuWidth() <= half + NEAR.toDp())
        compose.mainClock.advanceTimeBy(RvMotion.MENU_OUT_MS * 2L)
        compose.onAllNodesWithTag(RV_MENU).assertCountIs(0, "then it is gone")
    }

    @Test
    fun aMenuClosedWhileItOpensGoesBackFromWhereItGotTo() {
        menu(settle = false)
        compose.mainClock.advanceTimeBy(RvMotion.MENU_MS / 2L)
        val mid = menuWidth()
        open = false
        compose.mainClock.advanceTimeByFrame()
        val turn = menuWidth()
        compose.mainClock.advanceTimeByFrame()
        compose.onAllNodesWithTag(RV_MENU).assertCountIs(1, "the popup stays while it closes")
        assertTrue("it turns round near where it got to: $turn of $mid", turn < mid + TURN)
        assertTrue("and shrinks from there: ${menuWidth()} of $turn", menuWidth() < turn)
        compose.mainClock.advanceTimeBy(RvMotion.MENU_OUT_MS * 2L)
        compose.onAllNodesWithTag(RV_MENU).assertCountIs(0, "then it is gone")
    }

    @Test
    fun sheetBackFrames() = frames("sheet") { sheet() }

    @Test
    fun menuBackFrames() = frames("menu") { menu() }

    /** Open, half the gesture, then the close after it completes, as one strip of the overlay's window. */
    private fun frames(kind: String, show: () -> Unit) {
        show()
        val shots = mutableListOf<Pair<String, ImageBitmap>>()
        fun shot(time: String) {
            shots += time to compose.runOnIdle { topWindow().drawToBitmap().asImageBitmap() }
        }
        shot("open")
        val back = overlayBack()
        compose.runOnIdle {
            back.backStarted(NavigationEvent(swipeEdge = NavigationEvent.EDGE_LEFT))
            back.backProgressed(NavigationEvent(touchX = EDGE_X, touchY = EDGE_Y, progress = HALF, swipeEdge = NavigationEvent.EDGE_LEFT))
        }
        compose.mainClock.advanceTimeByFrame()
        shot("back 50 %")
        compose.runOnIdle { back.backCompleted() }
        val done = compose.mainClock.currentTime
        listOf(RvMotion.MENU_OUT_MS / 3L, RvMotion.MENU_OUT_MS * 2L / 3L).forEach { at ->
            compose.mainClock.advanceTimeBy(done + at - compose.mainClock.currentTime)
            shot("done +${compose.mainClock.currentTime - done} ms")
        }
        val height = shots.first().second.height
        rvStrip(shots, height, dark = false).captureRoboImage("$SHOTS/proto-rv-$kind-back-frames-light.png")
    }

    private fun sheet(settle: Boolean = true) {
        open = true
        compose.mainClock.autoAdvance = false
        compose.rvContent(dark = false) {
            Box(Modifier.fillMaxSize())
            RvInfoSheet(open, TITLE, BODY, rvText(R.string.ui_dismiss)) {
                dismissed++
                open = false
            }
        }
        show(settle)
    }

    private fun menu(settle: Boolean = true) {
        open = true
        compose.mainClock.autoAdvance = false
        compose.rvContent(dark = false) {
            Box(Modifier.fillMaxSize()) {
                RvMenu(open, {
                    dismissed++
                    open = false
                }, listOf(RvMenuItem(TITLE, R.drawable.rv_sym_rule) {}, RvMenuItem(BODY, R.drawable.rv_sym_rule) {}), at = Offset(MENU_AT, MENU_AT))
            }
        }
        show(settle)
    }

    /** After the first frame, which composes it open: it then comes in on the paused clock, settled if [settle]. */
    private fun show(settle: Boolean) {
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        if (settle) compose.mainClock.advanceTimeBy(SETTLE_MS)
    }

    private fun cardTop(): Dp = compose.onNodeWithText(TITLE).getBoundsInRoot().top

    /** The menu card's drawn width in its window, its scale included. */
    private fun menuWidth(): Dp = Dp(compose.onNodeWithTag(RV_MENU).fetchSemanticsNode().boundsInWindow.width / compose.density.density)

    /** A back input on the top window, the overlay's: its own dispatcher, not the activity's. */
    private fun overlayBack(): DirectNavigationEventInput {
        val owner = compose.runOnIdle { topWindow().findViewTreeNavigationEventDispatcherOwner() }
        assertFalse("the overlay's window has a dispatcher of its own", owner == null || owner is ComponentActivity)
        return DirectNavigationEventInput().also { input -> compose.runOnIdle { owner!!.navigationEventDispatcher.addInput(input) } }
    }

    /** The root view of the top window: the overlay's. */
    private fun topWindow(): View {
        val global = ReflectionHelpers.callStaticMethod<Any>(Class.forName("android.view.WindowManagerGlobal"), "getInstance")
        return ReflectionHelpers.getField<List<View>>(global, "mViews").last()
    }

    private fun Float.toDp(): Dp = Dp(this)

    private companion object {
        val SHOTS = System.getProperty("doona.shots") ?: "src/test/screenshots"
        const val TITLE = "標題"
        const val BODY = "內文"
        const val EDGE_X = 200f
        const val EDGE_Y = 900f
        const val HALF = 0.5f
        const val NEAR = 1f
        val MOVED = Dp(8f)

        /** How far the frame that hears of a close may still carry the opening on. */
        val TURN = Dp(16f)
        const val SETTLE_MS = 1_000L
        const val MENU_AT = 100f

        /** A flick 100 dp down in 100 ms, let go at 3 000 dp a second, three times [RvMotion.sheetFling]. */
        const val FLICK_DP = 100f
        const val FLICK_DP_S = 3_000f
        const val FLICK_MS = 100L
        const val FALL_FRAMES = 6
        const val FRAME_MS = 16f
        const val MS_PER_S = 1_000f

        /** The share of the finger's travel a frame the card must keep: a fall from rest makes about a sixth of it. */
        const val CARRIED = 0.4f
    }
}
