package dev.doona.android.feature.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import dev.doona.android.designsystem.rv.RvListEdit
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.feature.policies.RvNativeRuleAt
import dev.doona.android.prototype.rv.Utc
import dev.doona.android.prototype.rv.policy.RvNativeSample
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
 * DNS 規則's and a DNS rule's transitions on a clock the test drives (m-20, m-31): the first read lands on the page that
 * waited for it, the statements and the form fading in under the same title; the servers an upstream picks from fold
 * in and out when 動作 changes.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class DnsRulesMotionTest {
    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val utc = Utc()

    @Test
    fun theListsFadeInOnThePageThatWaited() {
        var lists by mutableStateOf<RvDnsLists?>(null)
        compose.rvContent(dark = false) { RvDnsRulesPage(lists, onBack = {}, edit = RvListEdit({}, {})) }
        val page = titleId(RULES_TITLE)
        val first = RvNativeSample.dnsLists.query.first().source!!
        assertEquals("the sections' titles stand before the read", 1, count(QUERIES))
        assertEquals("before the read no statement is drawn", 0, count(first))
        compose.mainClock.autoAdvance = false
        change { lists = RvNativeSample.dnsLists }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(RvMotion.HERO_FADE_MS / 2L)
        assertTrue("half way the statements fade in", count(first) >= 1)
        compose.mainClock.advanceTimeBy(RvMotion.HERO_FADE_MS.toLong())
        assertEquals("on the page that waited", page, titleId(RULES_TITLE))
    }

    @Test
    fun theFormFadesInUnderTheTitleThatWaited() {
        var draft by mutableStateOf<RvDnsRuleDraft?>(null)
        compose.rvContent(dark = false) { RvDnsRuleEditPage(draft, { draft = it }, RvNativeSample.upstreams, RvNativeRuleAt(0, 0), {}, {}, {}, list = RvDnsList.Query) }
        val page = titleId(QUERY_TITLE)
        assertEquals("before the read there is no form", 0, count(ACTION))
        compose.mainClock.autoAdvance = false
        change { draft = RvNativeSample.dnsAsIs }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(RvMotion.HERO_FADE_MS / 2L)
        assertEquals("half way the form fades in", 1, count(ACTION))
        compose.mainClock.advanceTimeBy(RvMotion.HERO_FADE_MS.toLong())
        assertEquals("under the title that waited", page, titleId(QUERY_TITLE))
    }

    @Test
    fun theServersFoldWithTheAction() {
        var draft by mutableStateOf<RvDnsRuleDraft?>(RvNativeSample.dnsQuery)
        compose.rvContent(dark = false) { RvDnsRuleEditPage(draft, { draft = it }, RvNativeSample.upstreams, RvNativeRuleAt(0, 0), {}, {}, {}) }
        val listed = count(SERVERS)
        compose.mainClock.autoAdvance = false
        change { draft = RvNativeSample.dnsQuery.copy(action = RvDnsAction.AsIs) }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        assertEquals("the servers fold away rather than vanish", listed, count(SERVERS))
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        // 動作's slider keeps its own DNS 伺服器.
        assertEquals("until they have gone", listed - 1, count(SERVERS))
    }

    private fun change(write: () -> Unit) = compose.runOnIdle {
        write()
        Snapshot.sendApplyNotifications()
    }

    private fun count(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size

    private fun titleId(title: String) = compose.onAllNodesWithText(title)[0].fetchSemanticsNode().id

    private companion object {
        const val RULES_TITLE = "DNS 規則"
        const val QUERIES = "DNS 查詢規則"
        const val QUERY_TITLE = "編輯 DNS 查詢規則"
        const val ACTION = "動作"
        const val SERVERS = "DNS 伺服器"
    }
}
