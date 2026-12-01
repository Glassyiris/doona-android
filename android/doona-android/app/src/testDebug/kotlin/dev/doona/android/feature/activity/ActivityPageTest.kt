package dev.doona.android.feature.activity

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.doona.android.R
import dev.doona.android.designsystem.rv.rememberRvFormat
import dev.doona.android.engine.Engine
import dev.doona.android.engine.ErrorCode
import dev.doona.android.engine.FailureReason
import dev.doona.android.engine.Status
import dev.doona.android.engine.fake.FakeEngine
import dev.doona.android.engine.fake.rvSampleEngine
import dev.doona.android.honk.ActivityHonkFixtures
import dev.doona.android.honk.ActivityHonkFixtures.refusingProbes
import dev.doona.android.honk.FakeHonk
import dev.doona.android.honk.HonkFixtures
import dev.doona.android.prototype.rv.data.RvData
import dev.doona.android.prototype.rv.rvContent
import dev.doona.android.prototype.rv.rvText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger

/** [ActivityPage]'s banners: a notice's action leads where its cause is mended, a failed action's 重試 runs it again. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class ActivityPageTest {
    @get:Rule
    val compose = createComposeRule()

    private val opened = mutableListOf<String>()
    private var connects = 0

    @Test
    fun remainingQuotaAcrossProvidersIsWideAndRequiresBothDirections() {
        val max = ULong.MAX_VALUE.toString().toBigInteger()
        val subs = mutableStateOf(RvData.subscriptions.map { it.copy(totalBytes = max, usedBytes = 0.toBigInteger()) })
        var sum = ""
        compose.rvContent(dark = false) {
            sum = rememberRvFormat().bytes(max + max).toString()
            RvSubscriptionsCard(subs.value, RvData.nowEpochMs) {}
        }
        compose.onNodeWithText(sum).assertExists()
        compose.runOnIdle { subs.value = subs.value.mapIndexed { i, sub -> if (i == 0) sub.copy(usedBytes = null) else sub } }
        compose.onNodeWithText(sum).assertDoesNotExist()
        compose.onAllNodes(hasText("—"), useUnmergedTree = true).assertCountEquals(2)
    }

    /** 活動 over [honk] with [engine]'s tunnel and mode, its profile read. */
    private fun model(engine: Engine, honk: FakeHonk = ActivityHonkFixtures.sample(), crash: Boolean = false) =
        ActivityViewModel(engine, honk, MutableStateFlow(crash), Dispatchers.Unconfined, { RvData.nowEpochMs }, { ZoneOffset.UTC }, io = Dispatchers.Unconfined).also { it.load() }

    private fun FakeHonk.probes() = calls.count { it.method == "POST" && it.path == ActivityHonkFixtures.PROBES_PATH }

    /** Every probe accepted, and its operation done at the first poll. */
    private fun FakeHonk.acceptingProbes() {
        on("POST", ActivityHonkFixtures.PROBES_PATH, 202, HonkFixtures.body("probes/queued"))
        on("GET", "/api/v1/operations/op-01HZX4K8W9", 200, HonkFixtures.body("operations/probe-complete"))
    }

    private fun show(engine: FakeEngine) {
        val model = model(engine)
        compose.rvContent(dark = false) { ActivityPage(model, crash = null, onConnect = { connects++ }, routes = activityTestRoutes(opened)) }
    }

    @Test
    fun incompatibleCoreStillOffersUpdateWhenTheFirstProfileReadFails() {
        val engine = rvSampleEngine().apply { status.value = Status.Failed(FailureReason.IncompatibleCore) }
        val model = model(engine, ActivityHonkFixtures.sample().apply { on("GET", "/api/v1/rules", 503, HonkFixtures.body("errors/temporarily-unavailable-example")) })
        compose.rvContent(dark = false) { ActivityPage(model, crash = null, onConnect = {}, routes = activityTestRoutes(opened)) }
        compose.onNodeWithText(rvText(R.string.rv_settings_check_update)).performClick()
        assertEquals(listOf("checkUpdate"), opened)
        engine.status.value = Status.Running(1L)
        compose.onNodeWithText(rvText(R.string.rv_failed_read_profile)).assertExists()
        compose.onNodeWithText(rvText(R.string.ui_download)).performClick()
        assertEquals(listOf("checkUpdate", "traffic"), opened)
    }

    /** 下載 opens 流量詳情 on 下載 and 上傳 on 上傳. */
    @Test
    fun eachTrafficTileOpensTheTrafficPageOnItsDirection() {
        show(rvSampleEngine())
        compose.onNodeWithText(rvText(R.string.ui_download)).performClick()
        compose.onNodeWithText(rvText(R.string.ui_upload)).performClick()
        assertEquals(listOf("traffic", "traffic:up"), opened)
    }

    @Test
    fun eachFailedStartLeadsWhereItsCauseIsMendedAndOnlyARetryConnects() {
        val engine = rvSampleEngine()
        show(engine)
        val cases = listOf(
            Status.Failed(FailureReason.NoAllowedApps) to (R.string.rv_edit_app_list to "perApp"),
            Status.Failed(FailureReason.StartFailed, ErrorCode.NoNodes) to (R.string.rv_add_subscription to "addSubscription"),
            Status.Failed(FailureReason.IncompatibleCore) to (R.string.rv_settings_check_update to "checkUpdate"),
            Status.Failed(FailureReason.LockdownEnabled) to (R.string.rv_open_vpn_settings to "vpnSettings"),
        )
        cases.forEach { (status, want) ->
            opened.clear()
            engine.status.value = status
            compose.waitForIdle()
            compose.onNodeWithText(rvText(want.first)).performClick()
            assertEquals(status.toString(), listOf(want.second), opened)
        }
        assertEquals(0, connects)
        engine.status.value = Status.Failed(FailureReason.StartFailed)
        compose.waitForIdle()
        compose.onNodeWithText(rvText(R.string.rv_retry)).performClick()
        assertEquals(1, connects)
    }

    @Test
    fun aFailedLatencyTestShowsItsBannerAndItsRetryTestsAgain() {
        val honk = ActivityHonkFixtures.sample().refusingProbes()
        val model = model(rvSampleEngine(), honk)
        compose.rvContent(dark = false) { ActivityPage(model, crash = null, onConnect = {}, routes = activityTestRoutes(opened)) }
        model.onAction(ActivityAction.TestLatency)
        compose.waitForIdle()
        compose.onNodeWithText(rvText(R.string.rv_failed_test_latency)).assertExists()
        compose.onNodeWithText(rvText(R.string.rv_retry)).performClick()
        // A refused batch ends the test: four groups go out together, so each attempt sends four.
        assertEquals(8, honk.probes())
    }

    @Test
    fun theCrashOfferIsMarkedShownOnlyOnceItsNoticeIsOnScreenAndTheReportTakesItDown() {
        val honk = ActivityHonkFixtures.sample().refusingProbes()
        val model = model(rvSampleEngine(), honk, crash = true)
        val shown = AtomicInteger()
        val dismissed = AtomicInteger()
        // The failure stands before the page's first frame, so its banner holds the notice's place from the start.
        model.onAction(ActivityAction.TestLatency)
        compose.rvContent(dark = false) {
            // On Unconfined the disk hop runs inside the page's effect, so once the page is idle any shown() it would make is made.
            ActivityPage(model, ActivityCrashOffer({ shown.incrementAndGet() }, { dismissed.incrementAndGet() }, Dispatchers.Unconfined), onConnect = {}, routes = activityTestRoutes(opened))
        }
        compose.waitForIdle()
        compose.onNodeWithText(rvText(R.string.rv_failed_test_latency)).assertExists()
        compose.onNodeWithText(rvText(R.string.rv_crash_export)).assertDoesNotExist()
        assertEquals("shown while a failure banner stands", 0, shown.get())

        honk.acceptingProbes()
        compose.onNodeWithText(rvText(R.string.rv_retry)).performClick()
        // honk's operations are polled a second apart, one group after another: eight groups take eight seconds.
        compose.waitUntil(PROBES_TIMEOUT_MS) { compose.onAllNodes(hasText(rvText(R.string.rv_crash_export))).fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(TIMEOUT_MS) { shown.get() > 0 }
        // Further frames (the sample's traffic) do not mark it again.
        compose.mainClock.advanceTimeBy(TIMEOUT_MS)
        compose.waitForIdle()
        assertEquals(1, shown.get())
        assertEquals(0, dismissed.get())

        compose.onNodeWithText(rvText(R.string.rv_crash_export)).performClick()
        assertEquals(1, dismissed.get())
        assertEquals(listOf("exportReport"), opened)
        assertEquals(1, shown.get())
    }

    /** 匯出報告 opens the report before anything takes the offer down; a route that opens nothing leaves it up. */
    @Test
    fun exportOpensTheReportFirstAndTheOfferStaysUpUntilTheReportHoldsIt() {
        val model = model(rvSampleEngine(), crash = true)
        val order = mutableListOf<String>()
        var handOff: (() -> Unit)? = null
        val export: (() -> Unit) -> Unit = { received ->
            order += "open"
            handOff = received
        }
        val routes = activityTestRoutes(opened, exportReport = export)
        compose.rvContent(dark = false) { ActivityPage(model, ActivityCrashOffer({}, { order += "dismiss" }, Dispatchers.Unconfined), onConnect = {}, routes = routes) }
        compose.onNodeWithText(rvText(R.string.rv_crash_export)).performClick()
        assertEquals("opened, not yet held: the offer stands", listOf("open"), order)
        checkNotNull(handOff)()
        assertEquals(listOf("open", "dismiss"), order)
    }

    @Test
    fun theModeActionSwitchesHonksModeWhileItIsWritable() {
        val honk = ActivityHonkFixtures.sample().apply { on("PUT", HonkFixtures.MODE_PATH, 200, HonkFixtures.body("runtime-mode/rv-sample-global")) }
        val model = model(rvSampleEngine(), honk)
        compose.rvContent(dark = false) { ActivityPage(model, crash = null, onConnect = {}, routes = activityTestRoutes()) }
        compose.onAllNodes(MODE_ACTION).onFirst().performClick()
        compose.waitForIdle()
        assertEquals("""{"mode":"global","target":null}""", honk.calls.last { it.method == "PUT" }.body)
    }

    @Test
    fun theModeIsReadOnlyWhileHonkTakesNoSwitch() {
        val honk = ActivityHonkFixtures.sample().apply { on("GET", HonkFixtures.MODE_PATH, 200, HonkFixtures.body("runtime-mode/rule").replace("\"writable\": true", "\"writable\": false")) }
        val model = model(rvSampleEngine(), honk)
        compose.rvContent(dark = false) { ActivityPage(model, crash = null, onConnect = {}, routes = activityTestRoutes()) }
        compose.onAllNodes(MODE_ACTION).onFirst().assertIsNotEnabled()
        val mode = hasText(rvText(R.string.act_mode))
        compose.onAllNodes(mode).assertCountEquals(2)
        compose.onAllNodes(mode and hasClickAction() and isEnabled()).assertCountEquals(0)
    }

    private companion object {
        val MODE_ACTION = hasText(rvText(R.string.rv_action_mode)) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        const val TIMEOUT_MS = 3_000L
        const val PROBES_TIMEOUT_MS = 12_000L
    }
}

/** Routes that lead nowhere, each counted in [opened] by its name. */
internal fun activityTestRoutes(
    opened: MutableList<String> = mutableListOf(),
    exportReport: (() -> Unit) -> Unit = { received ->
        opened += "exportReport"
        received()
    },
): ActivityRoutes {
    fun to(name: String): () -> Unit = { opened += name }
    return ActivityRoutes(
        traffic = { opened += if (it) "traffic:up" else "traffic" },
        stats = to("stats"),
        search = to("search"),
        nodes = to("nodes"),
        node = { opened += "node:$it" },
        tab = { opened += "tab" },
        rule = { opened += "rule:$it" },
        rules = to("rules"),
        subscriptions = to("subscriptions"),
        more = to("more"),
        addSubscription = to("addSubscription"),
        perApp = to("perApp"),
        checkUpdate = to("checkUpdate"),
        exportReport = exportReport,
        networkSettings = to("networkSettings"),
        notifySettings = to("notifySettings"),
        vpnSettings = to("vpnSettings"),
    )
}
