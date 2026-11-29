package dev.doona.android.feature.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.feature.model.RvDnsServer
import dev.doona.android.prototype.rv.Utc
import dev.doona.android.prototype.rv.rvContent
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * DNS 伺服器's transitions on a clock the test drives (m-20, m-13): the first read lands on the page that waited for it,
 * the servers fading in over their skeleton; 新增伺服器's sheet keeps its form while it falls.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class DnsServersMotionTest {
    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val utc = Utc()

    @Test
    fun theFirstReadFadesInOnThePageThatWaited() {
        var servers by mutableStateOf<List<RvDnsServer>?>(null)
        compose.rvContent(dark = false) { RvDnsServersPage(servers, onBack = {}) }
        val page = titleId()
        assertEquals("before the read no server is drawn", 0, count(ADDRESS))
        compose.mainClock.autoAdvance = false
        change { servers = listOf(RvDnsServer(NAME, ADDRESS)) }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(RvMotion.HERO_FADE_MS / 2L)
        assertEquals("half way the server fades in", 1, count(ADDRESS))
        compose.mainClock.advanceTimeBy(RvMotion.HERO_FADE_MS.toLong())
        assertEquals("on the page that waited", page, titleId())
    }

    @Test
    fun theNewServersSheetKeepsItsFormWhileItFalls() {
        var adding by mutableStateOf<RvDnsServer?>(RvDnsServer(NAME, ADDRESS))
        compose.rvContent(dark = false) { RvDnsServersPage(emptyList(), onBack = {}, adding = adding, onAdding = { adding = it }) }
        assertEquals(1, count(ADDRESS))
        compose.mainClock.autoAdvance = false
        change { adding = null }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        assertEquals("the falling sheet still shows the address typed", 1, count(ADDRESS))
        assertEquals("and the name", 1, count(NAME))
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals("until it has gone", 0, count(ADDRESS))
    }

    private fun change(write: () -> Unit) = compose.runOnIdle {
        write()
        Snapshot.sendApplyNotifications()
    }

    private fun count(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size

    private fun titleId() = compose.onAllNodesWithText(TITLE)[0].fetchSemanticsNode().id

    private companion object {
        const val TITLE = "DNS 伺服器"
        const val NAME = "office-dns"
        const val ADDRESS = "udp://9.9.9.9"
    }
}
