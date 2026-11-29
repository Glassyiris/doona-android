package dev.doona.android.feature.connections

import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextReplacement
import com.github.takahirom.roborazzi.captureRoboImage
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.designsystem.rv.RvPart
import dev.doona.android.prototype.rv.Utc
import dev.doona.android.prototype.rv.data.RV_NOW
import dev.doona.android.prototype.rv.rvAnimatorScale
import dev.doona.android.prototype.rv.rvContent
import dev.doona.android.prototype.rv.rvStrip
import dev.doona.android.prototype.rv.rvText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 連線's motion on a clock the test drives (motion audit m-08, m-23, m-25, m-02): the search is the same list, and its
 * query, order and scroll outlast a connection's page; a back the finger takes back keeps the search; the list's states
 * and rows come, go and move as lazy items (frame strip `app-rv-connections-filter-frames`), and land at once when
 * animations turn off; the skeleton stands until the first read; a connection's page opened before the read keeps its bar.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class RvConnectionsMotionTest {
    /** The system's animation scale as Compose sees it: a change recomposes what reads it, as on the phone. */
    private val scale = object : MotionDurationScale {
        var factor by mutableFloatStateOf(1f)
        override val scaleFactor: Float get() = factor
    }

    @get:Rule
    val compose = createComposeRule(scale)

    @get:Rule
    val utc = Utc()

    private var query by mutableStateOf<String?>(null)
    private var open by mutableStateOf(true)
    private var loaded by mutableStateOf(true)
    private lateinit var back: OnBackPressedDispatcher

    @After
    fun animatorScaleBack() = rvAnimatorScale(1f)

    /** The search keeps the query, the order and the place in the list while a connection's page stands over 連線, and does not raise the keyboard again. */
    @Test
    fun aSearchOutlastsAConnectionsPageWithItsOrderAndScroll() {
        show(saved = true)
        compose.onNodeWithText(rvText(R.string.rv_conn_newest)).performClick()
        compose.onNodeWithText(rvText(R.string.rv_conn_oldest)).performClick()
        compose.onNodeWithText(rvText(R.string.rv_conn_search)).performClick()
        compose.onNode(hasSetTextAction()).assertIsFocused()
        compose.onNode(hasSetTextAction()).performTextReplacement("host-1")
        list().performScrollToKey("c-12")
        val before = top("host-12.example")
        change { open = false }
        compose.waitForIdle()
        change { open = true }
        compose.waitForIdle()
        assertEquals("host-1", query)
        compose.onNode(hasSetTextAction()).assertIsNotFocused()
        assertEquals("the list stands where it was", before, top("host-12.example"))
        assertTrue("the older match is still above", top("host-12.example") < top("host-11.example"))
        // An empty search, kept likewise, does not take the cursor (and the keyboard) again either.
        compose.onNode(hasSetTextAction()).performTextReplacement("")
        change { open = false }
        compose.waitForIdle()
        change { open = true }
        compose.waitForIdle()
        assertEquals("", query)
        compose.onNode(hasSetTextAction()).assertIsNotFocused()
    }

    /** A predictive back taken back keeps the search; one that ends closes it. */
    @Test
    fun aCancelledBackKeepsTheSearch() {
        query = "host-1"
        show()
        compose.runOnIdle {
            back.dispatchOnBackStarted(BackEventCompat(EDGE_X, EDGE_Y, 0f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackProgressed(BackEventCompat(EDGE_X * 2, EDGE_Y, HALF, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackCancelled()
        }
        compose.waitForIdle()
        assertEquals("host-1", query)
        compose.runOnIdle { back.onBackPressed() }
        compose.waitForIdle()
        assertNull(query)
    }

    /** Rows a search leaves out fade out and the rest move up; turned off mid-move, they land at once. */
    @Test
    fun rowsLandAtOnceWhenAnimationsTurnOffMidMove() {
        query = ""
        show()
        val from = top("host-3.example")
        compose.mainClock.autoAdvance = false
        change { query = "host-3" }
        compose.mainClock.advanceTimeBy(RvMotion.ITEM_OUT_MS + RvMotion.MOVE_MS / 2L)
        val mid = top("host-3.example")
        assertTrue("the row is on its way up", mid < from)
        animationsOff()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        val landed = top("host-3.example")
        assertTrue("the row has moved past where it was mid-move", landed < mid)
        compose.mainClock.advanceTimeBy(RvMotion.MOVE_MS.toLong())
        assertEquals("nothing moves after it landed", landed, top("host-3.example"))
    }

    /** Before the first read a skeleton of rows stands under the header, and the rows fade in in its place. */
    @Test
    fun theSkeletonStandsUntilTheFirstRead() {
        loaded = false
        show()
        assertTrue("the skeleton stands", skeleton() > 0)
        compose.mainClock.autoAdvance = false
        change { loaded = true }
        compose.mainClock.advanceTimeBy(RvMotion.ITEM_OUT_MS + RvMotion.FADE_MS / 2L)
        assertTrue("the rows are coming in", named("host-0.example") > 0)
        compose.mainClock.advanceTimeBy(RvMotion.FADE_MS.toLong() + RvMotion.ITEM_OUT_MS)
        assertEquals("the skeleton has gone", 0, skeleton())
    }

    /** A connection's page opened before the list is read shows 連線 under its bar, then the connection in its place. */
    @Test
    fun aPageOpenedBeforeTheReadKeepsItsBar() {
        var shown by mutableStateOf<RvConnection?>(null)
        compose.rvContent(dark = false) { RvConnectionDetail(shown, onBack = {}, onClose = null, onNewRule = {}, nowEpochMs = RV_NOW) }
        val title = rvText(R.string.rv_nav_connections)
        assertTrue(compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty())
        compose.mainClock.autoAdvance = false
        change { shown = connection(3) }
        compose.mainClock.advanceTimeBy(RvMotion.HERO_FADE_MS / 2L)
        assertTrue("the connection fades in", named("host-3") > 0)
        compose.mainClock.advanceTimeBy(RvMotion.HERO_FADE_MS.toLong())
        assertEquals("the waiting title has gone", 0, compose.onAllNodesWithText(title).fetchSemanticsNodes().size)
        assertNotNull(compose.onNodeWithText(rvText(R.string.rv_conn_close)).fetchSemanticsNode())
    }

    /** A search typed into the field: the rows it leaves out fade, the matches move up under the header's count. */
    @Test
    fun framesFilter() {
        query = ""
        show()
        compose.mainClock.autoAdvance = false
        val frames = mutableListOf("0 ms" to compose.onRoot().captureToImage())
        change { query = "host-3" }
        val start = compose.mainClock.currentTime
        FILTER_AT.forEach { at ->
            compose.mainClock.advanceTimeBy(start + at - compose.mainClock.currentTime)
            frames += "+${compose.mainClock.currentTime - start} ms" to compose.onRoot().captureToImage()
        }
        rvStrip(frames, (CROP_DP * compose.density.density).toInt(), dark = false).captureRoboImage("$SHOTS/app-rv-connections-filter-frames.png")
    }

    private fun show(saved: Boolean = false) = compose.rvContent(dark = false) {
        back = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
        val holder = rememberSaveableStateHolder()
        if (!open) return@rvContent Box(Modifier.fillMaxSize())
        holder.SaveableStateProvider(PAGE) {
            // As ConnectionsRoute keeps it: saved with the entry while a connection's page is open.
            var kept by rememberSaveable { mutableStateOf(query) }
            val searching = if (saved) kept else query
            RvConnectionsPage(
                CONNECTIONS,
                RvConnectionsRoutes(query = {
                    kept = it
                    query = it
                }),
                searching,
                nowEpochMs = RV_NOW,
                loaded = loaded,
            )
        }
    }

    /** A change made while the clock is paused, sent on to the composition as a frame would. */
    private fun change(write: () -> Unit) = compose.runOnIdle {
        write()
        Snapshot.sendApplyNotifications()
    }

    private fun animationsOff() = change {
        rvAnimatorScale(0f)
        scale.factor = 0f
    }

    private fun list() = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex))

    private fun top(host: String) = compose.onNodeWithText(host, substring = true).fetchSemanticsNode().boundsInRoot.top

    private fun skeleton() = compose.onAllNodesWithTag(RvPart.SKELETON_DISC, useUnmergedTree = true).fetchSemanticsNodes().size

    private fun named(host: String) = compose.onAllNodesWithText(host, substring = true, useUnmergedTree = true).fetchSemanticsNodes().size

    private companion object {
        const val PAGE = "connections"
        const val EDGE_X = 4f
        const val EDGE_Y = 400f
        const val HALF = 0.5f
        const val CROP_DP = 640

        /** The strip's frames after the query changes: the leaving rows half gone, the rest on their way up, and at rest. */
        val FILTER_AT = listOf(RvMotion.ITEM_OUT_MS / 2L, RvMotion.ITEM_OUT_MS + RvMotion.MOVE_MS / 2L, RvMotion.ITEM_OUT_MS + RvMotion.MOVE_MS.toLong())

        val SHOTS = System.getProperty("doona.shots") ?: "src/test/screenshots"

        /** Forty connections, newest first, a second apart. */
        val CONNECTIONS = List(40) { connection(it) }

        fun connection(i: Int) = RvConnection(
            id = "c-$i",
            host = "host-$i.example",
            port = 443,
            hasDomain = true,
            app = "",
            packageName = "",
            udp = false,
            downBytes = 1_000uL * (i + 1).toULong(),
            upBytes = 100uL,
            startedAtEpochMs = RV_NOW - i * 1_000L,
            rule = null,
            ruleIndex = null,
            group = null,
            node = null,
            end = null,
        )
    }
}
