package dev.doona.android.feature.diagnostics

import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.R
import dev.doona.android.app.ActivityKey
import dev.doona.android.app.DiagPageKey
import dev.doona.android.app.DnsRecordKey
import dev.doona.android.app.RvNavHost
import dev.doona.android.app.SettingsKey
import dev.doona.android.app.pop
import dev.doona.android.app.push
import dev.doona.android.designsystem.rv.RvTheme
import dev.doona.android.designsystem.rv.rvSystemScheme
import dev.doona.android.honk.FakeHonk
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/**
 * DNS 記錄's record as a step of the list (m-05): it reads only the pages the list holds, so back, or a back cancelled
 * half way, finds the list with every page it loaded and no read again; restored without them, it gives way to the
 * list. Then the page's read (m-22): a failure after an answer fades to the failure in the same page, which keeps its
 * back and 重試, and 重試 brings the list back.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DiagStepTest {
    @get:Rule
    val compose = createComposeRule()

    private val honk = FakeHonk().apply {
        on("GET", FIRST, 200, page("c1", "a.example"))
        on("GET", "$FIRST&cursor=c1", 200, page(null, "b.example"))
    }
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private lateinit var stack: MutableList<NavKey>
    private lateinit var back: OnBackPressedDispatcher

    private fun start(vararg keys: NavKey) {
        val nav = DiagNav(onPage = {}, onFlow = {}, onFlowMap = {}, onDnsRecord = { stack.push(DnsRecordKey(it)) }, onConnection = {}, onAddRule = {}, onDnsConfig = {})
        compose.setContent {
            RvTheme(rvSystemScheme(false), false) {
                val backStack = rememberNavBackStack(*keys)
                stack = backStack
                back = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
                RvNavHost(backStack, Modifier.fillMaxSize()) {
                    entry<ActivityKey> { BasicText("activity") }
                    entry<SettingsKey> { BasicText("settings") }
                    entry<DiagPageKey> { key -> DiagPageRoute(honk, RvDiagPageKind.valueOf(key.page), nav, onBack = { backStack.pop(key) }) }
                    entry<DnsRecordKey> { key -> DnsRecordRoute(honk, key.index, nav, onBack = { backStack.pop(key) }) }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun shown(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size

    /** Waits for honk's answer, which comes on another thread. */
    private fun await(text: String) = compose.waitUntil(TIMEOUT_MS) { shown(text) > 0 }

    private fun firstReads() = honk.calls.count { it.path == FIRST }

    private fun frames(n: Int) = repeat(n) {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    @Test
    fun backFromARecordEvenCancelledHalfWayKeepsTheListAndItsLoadedPages() {
        start(ActivityKey, LOG)
        await("a.example")
        compose.onNodeWithText(context.getString(R.string.rv_diag_load_older_records)).performScrollTo().performClick()
        await("b.example")
        compose.onNodeWithText("b.example").performClick()
        compose.waitForIdle()
        assertEquals(listOf(ActivityKey, LOG, DnsRecordKey(1)), stack.toList())
        assertEquals("the record of the page loaded later opens", 1, shown(context.getString(R.string.rv_report_device)))

        compose.mainClock.autoAdvance = false
        compose.runOnIdle {
            back.dispatchOnBackStarted(BackEventCompat(EDGE_X, EDGE_Y, 0f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackProgressed(BackEventCompat(EDGE_X * 2, EDGE_Y, HALF, BackEventCompat.EDGE_LEFT))
        }
        frames(PIPELINE_FRAMES + 2)
        assertEquals("the list under shows both pages while the finger is down", 1, shown("a.example"))
        compose.runOnIdle { back.dispatchOnBackCancelled() }
        frames(SETTLE_FRAMES)
        compose.mainClock.autoAdvance = true
        assertEquals("the cancelled back keeps the record", listOf(ActivityKey, LOG, DnsRecordKey(1)), stack.toList())
        assertEquals(1, shown(context.getString(R.string.rv_report_device)))

        compose.runOnIdle { back.onBackPressed() }
        compose.waitForIdle()
        assertEquals(listOf(ActivityKey, LOG), stack.toList())
        assertEquals("both pages are still there", 1, shown("a.example"))
        assertEquals(1, shown("b.example"))
        assertEquals("and the list did not read again", 1, firstReads())
    }

    @Test
    fun aRecordRestoredWithoutItsPagesGivesWayToTheList() {
        start(ActivityKey, LOG, DnsRecordKey(5))
        compose.waitUntil(TIMEOUT_MS) { stack.toList() == listOf(ActivityKey, LOG) }
        await("a.example")
        assertEquals(0, shown(context.getString(R.string.rv_report_device)))
    }

    @Test
    fun aFailureAfterAnAnswerFadesToItsNoticeInThePageAndRetryBringsTheListBack() {
        honk.on("GET", "$FIRST&cursor=c1", 410, """{"error":{"code":"snapshot_expired","message":"m"}}""")
        start(ActivityKey, LOG)
        await("a.example")
        compose.onNodeWithText(context.getString(R.string.rv_diag_load_older_records)).performScrollTo().performClick()
        // The cursor expired: 重試 reads the list again from the newest, which now fails for a reason that does not
        // pass (a passing one, such as 503, keeps the list under its notice: diagAnswer).
        await(context.getString(R.string.rv_retry))
        honk.on("GET", FIRST, 400, """{"error":{"code":"invalid_request","message":"m"}}""")
        compose.onNodeWithText(context.getString(R.string.rv_retry)).performClick()
        compose.waitUntil(TIMEOUT_MS) { shown("a.example") == 0 }
        assertEquals("the same page, with its notice and 重試", listOf(ActivityKey, LOG), stack.toList())
        assertEquals(1, shown(context.getString(R.string.rv_diag_read_failed)))

        honk.on("GET", FIRST, 200, page(null, "c.example"))
        compose.onNodeWithText(context.getString(R.string.rv_retry)).performClick()
        await("c.example")
        assertEquals(0, shown(context.getString(R.string.rv_diag_read_failed)))
    }

    /** c-01: a 重試 that reads the list again with fewer pages than it showed folds the later pages away. */
    @Test
    fun aRetryThatReadsFewerPagesFoldsTheLaterOnesAway() {
        honk.on("GET", "$FIRST&cursor=c1", 200, page("c2", "b.example"))
        honk.on("GET", "$FIRST&cursor=c2", 410, """{"error":{"code":"snapshot_expired","message":"m"}}""")
        start(ActivityKey, LOG)
        await("a.example")
        compose.onNodeWithText(context.getString(R.string.rv_diag_load_older_records)).performScrollTo().performClick()
        await("b.example")
        // The next cursor expired: 重試 reads the list again from the newest, one page where two stood.
        compose.onNodeWithText(context.getString(R.string.rv_diag_load_older_records)).performScrollTo().performClick()
        await(context.getString(R.string.rv_retry))
        honk.on("GET", FIRST, 200, page("c1", "c.example"))
        compose.onNodeWithText(context.getString(R.string.rv_retry)).performClick()
        await("c.example")
        compose.waitUntil(TIMEOUT_MS) { shown("b.example") == 0 }
        assertEquals(listOf(ActivityKey, LOG), stack.toList())
    }

    /** c-06: back from another page reads the list again, as a page coming back did; back from its own record does not. */
    @Test
    fun backFromAnotherPageReadsAgainButBackFromARecordDoesNot() {
        start(ActivityKey, LOG)
        await("a.example")
        compose.onNodeWithText("a.example").performClick()
        compose.waitForIdle()
        compose.runOnIdle { back.onBackPressed() }
        compose.waitForIdle()
        assertEquals("a record's back reads nothing", 1, firstReads())

        honk.on("GET", FIRST, 200, page(null, "d.example"))
        compose.runOnIdle { stack.push(SettingsKey) }
        compose.waitForIdle()
        compose.runOnIdle { back.onBackPressed() }
        await("d.example")
        assertEquals(listOf(ActivityKey, LOG), stack.toList())
        assertEquals("another page's back reads once", 2, firstReads())
    }

    private fun page(next: String?, name: String): String {
        val record = """{"id":"$name","observed_at":"2026-08-15T09:59:59Z","question":{"name":"$name","type":"A"},"status":"NOERROR",""" +
            """"cached":false,"route":{"source":"dns.routing","rule":null},"elapsed_ms":38,"answers":[]}"""
        return """{"observed_at":"2026-08-15T10:00:00Z","total":2,"next_cursor":${next?.let { "\"$it\"" } ?: "null"},"records":[$record]}"""
    }

    private companion object {
        const val FIRST = "/api/v1/dns/log?limit=200"
        val LOG = DiagPageKey(RvDiagPageKind.DnsLog.name)
        const val TIMEOUT_MS = 5_000L

        // Frames before a move starts, and enough for any move to end; a swipe from the left edge, half way.
        const val PIPELINE_FRAMES = 3
        const val SETTLE_FRAMES = 30
        const val EDGE_X = 4f
        const val EDGE_Y = 800f
        const val HALF = 0.5f
    }
}
