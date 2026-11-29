package dev.doona.android.feature.connections

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RvPart
import dev.doona.android.engine.fake.FakeInstalledApps
import dev.doona.android.feature.model.CoreNodePlaces
import dev.doona.android.honk.HonkFixtures
import dev.doona.android.prototype.rv.RV_EN
import dev.doona.android.prototype.rv.RV_FS200
import dev.doona.android.prototype.rv.RvMeasure
import dev.doona.android.prototype.rv.Top
import dev.doona.android.prototype.rv.Utc
import dev.doona.android.prototype.rv.assertWhole
import dev.doona.android.prototype.rv.data.RV_NOW
import dev.doona.android.prototype.rv.rvBarBottom
import dev.doona.android.prototype.rv.rvContent
import dev.doona.android.prototype.rv.rvParts
import dev.doona.android.prototype.rv.rvShot
import dev.doona.android.prototype.rv.rvText
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 連線 and a connection's page as the app draws them: the RV sample's connections as honk serves them
 * (`honk/connections/connections-sample.json`, with the sample's groups and nodes) through [ConnectionsViewModel], at the
 * sample's 10:24 UTC. Goldens `app-rv-connections-*` and `app-rv-connection-*` beside the prototype's `proto-rv-*` of
 * the same screens: the list light, dark, fs200 and English, searching for `google`, the tunnel off, YouTube's page and
 * Telegram's, which has no domain.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class AppRvConnectionsShotTest {
    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val utc = Utc()

    private val honk = HonkFixtures.rvSample().apply { on("GET", LIST_PATH, 200, HonkFixtures.body("connections/connections-sample")) }
    private val model = ConnectionsViewModel(
        honk,
        FakeInstalledApps(),
        CoreNodePlaces,
        { RV_NOW },
        io = Dispatchers.Unconfined,
    )

    @Test
    fun aConnectedEmptyListDoesNotSuggestClearingSearch() {
        compose.rvContent(dark = false) { RvConnectionsPage(emptyList(), nowEpochMs = RV_NOW) }
        compose.onNodeWithText(rvText(R.string.rv_conn_empty_title)).assertIsDisplayed()
        compose.onNodeWithText(rvText(R.string.rv_conn_none_line)).assertDoesNotExist()
    }

    @Test
    fun noSearchMatchesStillShowsWhichConnectionsWereSearched() {
        val sample = Json.parseToJsonElement(HonkFixtures.body("connections/connections-sample")).jsonObject
        val tcp = sample.getValue("tcp").jsonArray.first().jsonObject
        val rows = JsonArray(List(999) { JsonObject(tcp + mapOf("id" to JsonPrimitive("tcp-$it"), "domain" to JsonPrimitive("host-$it.example"))) })
        val page = JsonObject(sample + mapOf("tcp" to rows, "total_tcp" to JsonPrimitive(1000), "truncated" to JsonPrimitive(true)))
        honk.on("GET", LIST_PATH, 200, page.toString())
        var opened by mutableStateOf("")
        var backs = 0
        compose.rvContent(dark = false) {
            if (opened.isEmpty()) {
                ConnectionsRoute(model, session = 1L, onOpen = { opened = it }, onTab = {})
            } else {
                ConnectionRoute(model, opened, 1L, onBack = {
                    backs++
                    opened = ""
                }, onNewRule = {})
            }
        }
        compose.onNodeWithText("1001 條連線，下載 —，上傳 —").assertIsDisplayed()
        val last = compose.onNodeWithText("host-998.example", substring = true)
        last.assertDoesNotExist()
        val list = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex))
        list.performScrollToKey("tcp-998")
        last.performClick()
        assertEquals("tcp-998", opened)
        compose.runOnIdle {
            honk.on("GET", LIST_PATH, 200, page.toString().replace("\"tcp-998\"", "\"tcp-999\""))
            honk.on("DELETE", "/api/v1/connections/tcp-998", 204, "")
            model.close(1L, opened)
        }
        compose.waitForIdle()
        assertEquals(1, backs)
        list.performScrollToIndex(0)
        compose.onNodeWithText(rvText(R.string.rv_conn_search)).performClick()
        compose.onNode(hasSetTextAction()).performTextInput("absent")
        compose.onNodeWithText(rvText(R.string.rv_conn_loaded_scope).format(1000, 1001)).assertIsDisplayed()
        compose.onNodeWithText(rvText(R.string.rv_conn_none_title)).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = WHOLE_LIST)
    fun listLight() = compose.rvShot("connections", dark = false, prefix = APP, before = {
        onNodeWithText("gemini.google.com", substring = true).assertIsDisplayed()
        assertWhole()
    }) {
        ConnectionsRoute(model, session = 1L, onOpen = {}, onTab = {})
    }

    @Test
    @Config(qualifiers = WHOLE_LIST)
    fun sortsOldestFirstWithoutAppIdentity() {
        val body = HonkFixtures.body("connections/connections-sample").replace("\"1842310\"", "null").replace(Regex("\"owner_uid\": \\d+"), "\"owner_uid\": null")
        honk.on("GET", LIST_PATH, 200, body)
        compose.rvContent(dark = false) { ConnectionsRoute(model, session = 1L, onOpen = {}, onTab = {}) }
        compose.onNodeWithText("7 條連線，下載 —，上傳 8.68 MB").assertIsDisplayed()
        val ruler = RvMeasure(compose.rvParts(), rvBarBottom(Top.Tab))
        assertEquals(1, ruler.blocks().count { it.first == RvPart.CARD })
        assertEquals(emptyList<String>(), ruler.run(Top.Tab))
        compose.onNodeWithText(rvText(R.string.rv_conn_all_apps)).assertIsNotEnabled()
        compose.onNodeWithText(rvText(R.string.rv_conn_newest)).performClick()
        compose.onNodeWithText(rvText(R.string.rv_conn_oldest)).performClick()
        val oldest = compose.onNodeWithText("imap.gmail.com", substring = true).fetchSemanticsNode().boundsInRoot.top
        val newest = compose.onNodeWithText("gemini.google.com", substring = true).fetchSemanticsNode().boundsInRoot.top
        assertTrue("the oldest connection is above the newest", oldest < newest)
    }

    /** The app chip lists the apps known by their owner's uid, and keeps the connections of the one picked. */
    @Test
    @Config(qualifiers = WHOLE_LIST)
    fun theAppChipKeepsOneAppsConnections() {
        compose.rvContent(dark = false) { ConnectionsRoute(model, session = 1L, onOpen = {}, onTab = {}) }
        compose.onNodeWithText(rvText(R.string.rv_conn_all_apps)).performClick()
        compose.onNodeWithText("Telegram").performClick()
        compose.onNodeWithText("91.108.56.130", substring = true).assertIsDisplayed()
        compose.onNodeWithText("gemini.google.com", substring = true).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = WHOLE_LIST)
    fun listDark() = list("connections", dark = true, whole = true)

    @Test
    fun listFs200() = list("connections", fontScale = RV_FS200)

    @Test
    @Config(qualifiers = RV_EN)
    fun listEn() = list("connections-en")

    @Test
    fun searchLight() = list("connections-search", query = "google", whole = true)

    @Test
    fun offLight() = list("connections-off", connected = false, whole = true)

    @Test
    @Config(qualifiers = WHOLE_WRAPPED)
    fun detailLight() = detail("connection", YOUTUBE)

    @Test
    @Config(qualifiers = WHOLE_WRAPPED)
    fun detailDark() = detail("connection", YOUTUBE, dark = true)

    @Test
    @Config(qualifiers = WHOLE_WRAPPED_FS200)
    fun detailFs200() = detail("connection", YOUTUBE, fontScale = RV_FS200)

    @Test
    @Config(qualifiers = WHOLE_DETAIL)
    fun ipLight() = detail("connection-ip", TELEGRAM)

    private fun list(screen: String, dark: Boolean = false, fontScale: Float = 1f, query: String? = null, connected: Boolean = true, whole: Boolean = false) {
        compose.rvShot(screen, dark, before = { if (whole) assertWhole() }, fontScale = fontScale, prefix = APP) {
            androidx.compose.runtime.DisposableEffect(connected) {
                val reading = model.watch(if (connected) 1L else null)
                onDispose { reading.cancel() }
            }
            val ui by model.ui.collectAsState()
            RvConnectionsPage(ui.connections, query = query, connected = connected, nowEpochMs = ui.nowEpochMs, loaded = ui.loaded)
        }
    }

    private fun detail(screen: String, id: String, dark: Boolean = false, fontScale: Float = 1f) {
        compose.rvShot(screen, dark, before = { assertWhole() }, fontScale = fontScale, prefix = APP) {
            ConnectionRoute(model, id, session = 1L, onBack = {}, onNewRule = {})
        }
    }

    private companion object {
        const val APP = "app-rv"
        const val LIST_PATH = "/api/v1/connections?limit=1000&detail=full"
        const val YOUTUBE = "udp-sample-04"
        const val TELEGRAM = "tcp-sample-05"

        /** The prototype's windows, as tall as each whole page. */
        const val WHOLE_LIST = "+h958dp"
        const val WHOLE_DETAIL = "+h1167dp"
        const val WHOLE_WRAPPED = "+h1147dp"
        const val WHOLE_WRAPPED_FS200 = "+h1455dp"
    }
}
