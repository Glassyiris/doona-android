package dev.doona.android.feature.connections

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Dp
import com.github.takahirom.roborazzi.captureRoboImage
import dev.doona.android.R
import dev.doona.android.designsystem.rv.LocalFrameInsets
import dev.doona.android.designsystem.rv.RV_NAV_CONNECTIONS
import dev.doona.android.designsystem.rv.Rv
import dev.doona.android.designsystem.rv.RvBarSpacer
import dev.doona.android.designsystem.rv.RvChrome
import dev.doona.android.designsystem.rv.RvFloatingNav
import dev.doona.android.designsystem.rv.RvLazyTabPage
import dev.doona.android.designsystem.rv.RvPart
import dev.doona.android.designsystem.rv.RvSearchPill
import dev.doona.android.designsystem.rv.RvSpace
import dev.doona.android.designsystem.rv.rvItem
import dev.doona.android.engine.fake.FakeInstalledApps
import dev.doona.android.feature.model.CoreNodePlaces
import dev.doona.android.honk.HonkFixtures
import dev.doona.android.prototype.rv.Utc
import dev.doona.android.prototype.rv.data.RV_NOW
import dev.doona.android.prototype.rv.rvContent
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The owner's review of 連線's head (2026-12-01: 「我覺得連線頁面很擠，搜索下面那塊」), a sample only: the page itself is
 * unchanged until the owner picks. Today (`app-rv-connections-light`) the summary, the chips and the card sit one
 * [RvSpace.tabBlockGap] apart, three blocks at one gap. Both variants group by meaning with the library's relations: the
 * chips stay [RvSpace.searchGap] under the search, as a control of the whole tab, and the summary becomes the list's own
 * header, [RvSpace.sectionBelow] over the card it counts, as a section title sits over its card. A puts it
 * [RvSpace.tabBlockGap] under the chips; B one step more, [RvSpace.sectionAbove], a section title's whole rhythm.
 * Goldens `review-conn-space-a-light` and `review-conn-space-b-light`, in the window of `app-rv-connections-light`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h958dp-notnight-xhdpi")
class RvConnectionsSpaceReviewTest {
    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val utc = Utc()

    private val honk = HonkFixtures.rvSample().apply { on("GET", LIST_PATH, 200, HonkFixtures.body("connections/connections-sample")) }
    private val model = ConnectionsViewModel(honk, FakeInstalledApps(), CoreNodePlaces, { RV_NOW }, io = Dispatchers.Unconfined)

    @Test
    fun variants() {
        var above by mutableStateOf(RvSpace.tabBlockGap)
        compose.rvContent(dark = false) { Sample(above) }
        shot("a")
        compose.runOnIdle { above = RvSpace.sectionAbove }
        shot("b")
    }

    private fun shot(variant: String) {
        compose.waitForIdle()
        compose.onRoot().captureToImage().asAndroidBitmap().captureRoboImage("$SHOTS/review-conn-space-$variant-light.png")
    }

    /** 連線 as [RvConnectionsPage] draws it with the sample's connections, its head laid out as the variant's. */
    @Composable
    private fun Sample(above: Dp) {
        DisposableEffect(Unit) {
            val reading = model.watch(1L)
            onDispose { reading.cancel() }
        }
        val ui by model.ui.collectAsState()
        val shown = ui.connections
        val insets = LocalFrameInsets.current ?: WindowInsets.systemBars
        val scroll = rememberLazyListState()
        RvLazyTabPage(
            insets,
            scroll = scroll,
            field = { glass, modifier -> RvSearchPill({}, modifier, glass, hint = stringResource(R.string.rv_conn_search)) },
            overlay = { glass -> RvFloatingNav(RV_NAV_CONNECTIONS, {}, glass, scroll, insets, Modifier.align(Alignment.BottomCenter)) },
        ) {
            item(key = "head") {
                Column(Modifier.fillMaxWidth()) {
                    RvBarSpacer(insets, RvChrome.tabBarTop)
                    Spacer(Modifier.height(RvSpace.searchGap))
                    Box(Modifier.padding(horizontal = RvSpace.gutter).testTag(RvPart.CONTROL)) { Filters(shown, null, {}, R.string.rv_conn_newest) {} }
                    Spacer(Modifier.height(above))
                    Column(Modifier.padding(horizontal = RvSpace.gutter).testTag(RvPart.CAPTION)) { Summary(shown, ui.truncatedTotal) }
                    Spacer(Modifier.height(RvSpace.sectionBelow))
                }
            }
            itemsIndexed(shown, key = { _, c -> c.id }) { i, c ->
                val top = Rv.cardRadius * (if (i == 0) 1 else 0)
                val bottom = Rv.cardRadius * (if (i == shown.lastIndex) 1 else 0)
                Box(rvItem().padding(horizontal = RvSpace.gutter).testTag(RvPart.CARD_ROW).clip(RoundedCornerShape(top, top, bottom, bottom)).background(Rv.colors.card)) {
                    RvConnectionRow(c, ui.nowEpochMs) {}
                }
            }
        }
    }

    private companion object {
        const val LIST_PATH = "/api/v1/connections?limit=1000&detail=full"
        val SHOTS = System.getProperty("doona.shots") ?: "src/test/screenshots"
    }
}
