package dev.doona.android.prototype.rv

import android.content.ClipData
import android.graphics.Color
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.LocalActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.FrameRateCategory
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.preferredFrameRate
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.doona.android.data.settings.LanguageSettings
import dev.doona.android.data.settings.UpdateCheck
import dev.doona.android.designsystem.rv.LocalRvTesting
import dev.doona.android.designsystem.rv.LocalRvTestingNodes
import dev.doona.android.designsystem.rv.LocalRvUpdating
import dev.doona.android.designsystem.rv.RV_NAV_ACTIVITY
import dev.doona.android.designsystem.rv.RV_NAV_CONNECTIONS
import dev.doona.android.designsystem.rv.RV_NAV_POLICY
import dev.doona.android.designsystem.rv.RV_NAV_SETTINGS
import dev.doona.android.designsystem.rv.RvFrames
import dev.doona.android.designsystem.rv.RvLookFade
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.designsystem.rv.RvPullDown
import dev.doona.android.designsystem.rv.RvPullLook
import dev.doona.android.designsystem.rv.RvTheme
import dev.doona.android.designsystem.rv.accented
import dev.doona.android.designsystem.rv.rememberRvPullState
import dev.doona.android.designsystem.rv.rvEverySample
import dev.doona.android.designsystem.rv.rvSystemScheme
import dev.doona.android.designsystem.rv.rvSystemSchemes
import dev.doona.android.engine.FailureReason
import dev.doona.android.engine.Status
import dev.doona.android.feature.activity.ActivityAction
import dev.doona.android.feature.activity.ActivityRemedy
import dev.doona.android.feature.activity.RvActivityNotice
import dev.doona.android.feature.activity.RvActivityRoutes
import dev.doona.android.feature.activity.remedy
import dev.doona.android.feature.activity.routeMode
import dev.doona.android.feature.activity.rvActivityBanner
import dev.doona.android.feature.model.RvLanguage
import dev.doona.android.feature.model.RvNode
import dev.doona.android.feature.model.RvRouteMode
import dev.doona.android.feature.model.RvSettingsState
import dev.doona.android.feature.model.fastest
import dev.doona.android.feature.nodes.RvNodeDetail
import dev.doona.android.feature.nodes.RvNodesPage
import dev.doona.android.feature.nodes.RvNodesPageState
import dev.doona.android.feature.nodes.ui.LocalRvRowActions
import dev.doona.android.feature.nodes.ui.RvRowActions
import dev.doona.android.feature.onboarding.RvWelcome
import dev.doona.android.feature.perapp.RvPerAppScreen
import dev.doona.android.feature.perapp.RvSave
import dev.doona.android.feature.settings.RV_DEBUG_HOURS
import dev.doona.android.feature.settings.RvLanguageScreen
import dev.doona.android.feature.settings.RvLicenseText
import dev.doona.android.feature.settings.RvLicensesScreen
import dev.doona.android.feature.settings.RvLogLevel
import dev.doona.android.feature.settings.RvThemeScreen
import dev.doona.android.feature.settings.isDark
import dev.doona.android.feature.settings.rvLicenseEntries
import dev.doona.android.feature.settings.rvSystemLanguage
import dev.doona.android.feature.settings.shownAccent
import dev.doona.android.prototype.rv.connections.RvConnectionDetail
import dev.doona.android.prototype.rv.connections.RvConnectionsPage
import dev.doona.android.prototype.rv.connections.RvConnectionsRoutes
import dev.doona.android.prototype.rv.data.RvData
import dev.doona.android.prototype.rv.data.shareLink
import dev.doona.android.prototype.rv.gallery.RvGalleryScreen
import dev.doona.android.prototype.rv.nodes.RvNodePickerSample
import dev.doona.android.prototype.rv.policy.RvPolicyData
import dev.doona.android.prototype.rv.policy.RvPolicyPreview
import dev.doona.android.prototype.rv.policy.RvPolicyPreviewRoutes
import dev.doona.android.prototype.rv.policy.RvPolicyPreviewState
import dev.doona.android.prototype.rv.settings.RV_SAMPLE_THEME_PREVIEW
import dev.doona.android.prototype.rv.settings.RvReportSample
import dev.doona.android.prototype.rv.settings.RvSettingsPage
import dev.doona.android.prototype.rv.settings.RvSettingsPreview
import dev.doona.android.prototype.rv.settings.RvSettingsPreviewRoutes
import dev.doona.android.prototype.rv.settings.rvPerAppActions
import dev.doona.android.prototype.rv.settings.rvPerAppSample
import dev.doona.android.prototype.rv.settings.rvSampleSettings
import dev.doona.android.prototype.rv.settings.withApp
import dev.doona.android.prototype.rv.settings.withPolicy
import dev.doona.android.prototype.rv.states.RvPermission
import dev.doona.android.prototype.rv.states.RvPermissionAsks
import dev.doona.android.prototype.rv.states.RvPermissionSheet
import dev.doona.android.prototype.rv.states.rvNoticeActivity
import dev.doona.android.prototype.rv.stats.RvStatsSampleRoute
import dev.doona.android.prototype.rv.subs.RvImportSheet
import dev.doona.android.prototype.rv.subs.RvSubsRoute
import dev.doona.android.prototype.rv.subs.RvSubsRoutes
import dev.doona.android.prototype.rv.subs.refreshed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * A launcher shortcut the sample was opened by ([action], as in xml/rv_shortcuts): 連線 and 中斷連線 run on screen as
 * soon as it shows (in the app, connecting goes through VpnService's consent first), 節點 starts with the picker open.
 */
internal enum class RvLaunch(val action: String?) {
    None(null),
    Connect("dev.doona.android.prototype.rv.CONNECT"),
    Disconnect("dev.doona.android.prototype.rv.DISCONNECT"),
    Nodes("dev.doona.android.prototype.rv.NODES"),
}

/** The whole sample on [RvPreviewActivity]: [RvStackHost]'s pages, 活動 with its node picker, [RvSampleRun], the chosen theme. */
@Composable
internal fun RvPreviewApp(options: RvMotionOptions = RvMotionOptions(), start: RvSampleStart = RvSampleStart()) {
    // 設定's 語言 row names the app's language as the phone has it (none chosen: the system's), not the sample's.
    val context = LocalContext.current
    var settings by remember { mutableStateOf(rvSampleSettings().copy(language = RvLanguage.of(LanguageSettings.languageTags(context)))) }
    val dark = settings.appearance.isDark(isSystemInDarkTheme())
    // The system bars' icons follow the chosen theme, as the app's do (AppTheme).
    val activity = LocalActivity.current as? ComponentActivity
    LaunchedEffect(activity, dark) { SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }.let { activity?.enableEdgeToEdge(it, it) } }
    // Every layer that moves votes for the display's high rate while it moves: with no vote, an adaptive-rate panel
    // (API 35 and later) runs the app at its normal rate, 60 Hz. Ambient loops vote normal where they run (RvBusy, the
    // map's pulse); a frame where nothing moves votes nothing.
    Box(Modifier.fillMaxSize().preferredFrameRate(FrameRateCategory.High), propagateMinConstraints = true) {
        RvLookFade(dark to settings.appearance) { (lookDark, appearance) ->
            RvTheme(rvSystemScheme(lookDark).accented(appearance.shownAccent, lookDark), lookDark) {
                RvSample(options, start, settings) { settings = it }
            }
        }
    }
}

@Composable
private fun RvSample(options: RvMotionOptions, start: RvSampleStart, settings: RvSettingsState, onSettings: (RvSettingsState) -> Unit) {
    val scope = rememberCoroutineScope()
    val run = remember { RvSampleRun(scope, start.connected, start.fails, explained = !start.firstRun) }
    val context = LocalContext.current
    var stack by rememberSaveable { mutableStateOf(start.stack(context)) }
    val policy = remember { RvPolicyPreviewState(if (start.pending) RvPolicyData.pending else emptyList()) }
    var level by rememberSaveable { mutableStateOf(RvLogLevel.Info) }
    var deadline by rememberSaveable { mutableStateOf<Long?>(null) }
    val selectLevel = { next: RvLogLevel ->
        level = next
        deadline = if (next == RvLogLevel.Debug) SystemClock.elapsedRealtime() + RV_DEBUG_HOURS * 3_600_000L else null
    }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(deadline, owner) {
        val until = deadline ?: return@LaunchedEffect
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            delay(until - SystemClock.elapsedRealtime())
            if (deadline == until) selectLevel(RvLogLevel.Info)
        }
    }
    // While connected the minute moves on each second.
    val running = run.status is Status.Running
    LaunchedEffect(running) { if (running) rvEverySample { run.second++ } }
    LaunchedEffect(start.test) {
        if (!start.test) return@LaunchedEffect
        delay(TEST_DELAY_MS)
        run.test()
    }
    LaunchedEffect(start.launch) {
        if (start.launch == RvLaunch.Connect) run.asks.connect()
        if (start.launch == RvLaunch.Disconnect) run.disconnect()
    }
    val pages = remember { RvSamplePages(push = { stack = stack + it }, pop = { stack = stack.dropLast(1) }, tab = { i -> TABS[i]?.let { stack = listOf(it) } }) }
    val clipboard = LocalClipboard.current
    val actions = remember(run) {
        RvRowActions(
            useNode = { run.currentId = it },
            testNode = run::testNode,
            updateSubscription = run::update,
            deleteSubscription = { id ->
                stack = stack.filterNot { route ->
                    route == "${RvSubsRoutes.DETAIL}:$id" ||
                        (route.startsWith("$NODE:") && run.nodes.any { it.id == route.substringAfter(':') && it.subscriptionId == id })
                }
                run.delete(id)
            },
            copyLink = { id -> run.nodes.firstOrNull { it.id == id }?.let { node -> scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(node.name, node.shareLink()))) } } },
        )
    }
    CompositionLocalProvider(
        LocalRvTesting provides run.testing,
        LocalRvTestingNodes provides run.testingNodes,
        LocalRvUpdating provides run.updating,
        LocalRvRowActions provides actions,
    ) {
        RvStackHost(stack, onBack = pages.pop, onTab = { stack = listOf(it) }) { route -> RvSamplePage(route, run, options, settings, onSettings, policy, pages, start.launch == RvLaunch.Nodes, level, selectLevel) }
        RvPermissionSheet(run.asks)
    }
}

private class RvSamplePages(val push: (String) -> Unit, val pop: () -> Unit, val tab: (Int) -> Unit)

@Composable
private fun RvSamplePage(
    route: String,
    run: RvSampleRun,
    options: RvMotionOptions,
    settings: RvSettingsState,
    onSettings: (RvSettingsState) -> Unit,
    policy: RvPolicyPreviewState,
    pages: RvSamplePages,
    picking: Boolean,
    level: RvLogLevel,
    selectLevel: (RvLogLevel) -> Unit,
) {
    when (route.substringBefore(':')) {
        TRAFFIC -> RvTrafficSample(run.activity(), RvData.session, onBack = pages.pop, upload = route.endsWith(":up"))

        STATS -> RvStatsSampleRoute(run, onBack = pages.pop, onExport = { pages.push(REPORT) })

        // The search page: the node picker, its field the search pill's; a picked node becomes the main one.
        SEARCH -> RvNodePickerSample(
            run.nodes,
            run.subscriptions,
            run.currentId,
            onPick = {
                run.currentId = it
                pages.pop()
            },
            onDetail = { pages.push("$NODE:$it") },
            onClose = pages.pop,
            searchPage = true,
            onAdd = { pages.push(RvSubsRoutes.ADD) },
        )

        NODES -> RvNodesPage(RvNodesPageState(run.nodes, setOf(run.currentId)), onBack = pages.pop, onOpen = { pages.push("$NODE:$it") }, onAllNodes = { pages.push(SEARCH) }, onAdd = { pages.push(RvSubsRoutes.ADD) }, onAddNode = { pages.push("${RvSubsRoutes.LIST}:${RvSubsRoutes.ADD_NODE}") })

        NODE -> {
            val node = run.nodes.first { it.id == route.substringAfter(':') }
            RvNodeDetail(node, current = node.id == run.currentId, RvData.testTimes, onBack = pages.pop, onUse = { run.currentId = node.id }, onTest = { run.testNode(node.id) })
        }

        SETTINGS -> RvSettingsPage(settings, onSettings, pages.push, pages.tab, route.substringAfter(':', ""), level)

        THEME -> RvThemeScreen(settings.appearance, { onSettings(settings.copy(appearance = it)) }, rvSystemSchemes(), RV_SAMPLE_THEME_PREVIEW, onBack = pages.pop)

        PERAPP, LICENSES, LICENSE -> AboutAppsPage(route, settings, onSettings, pages)

        RvSettingsPreviewRoutes.LANGUAGE -> RvLanguageScreen(settings.language, rvSystemLanguage(), { onSettings(settings.copy(language = it)) }, onBack = pages.pop)

        in RvSettingsPreviewRoutes.all -> RvSettingsPreview(route, settings, onSettings, pages.push, pages.pop, level, selectLevel)

        in RvPolicyPreviewRoutes.all -> RvPolicyPreview(route, policy, settings, pages.push, pages.pop, pages.tab, run.nodes, run.subscriptions, testAll = run::test, update = run::updateAll)

        else -> OtherPage(route, run, options, pages, picking, policy)
    }
}

/** 訂閱's pages, the library's gallery, the first run, 連線 and a connection's page, 回報問題, or else 活動. */
@Composable
private fun OtherPage(route: String, run: RvSampleRun, options: RvMotionOptions, pages: RvSamplePages, picking: Boolean, policy: RvPolicyPreviewState) {
    when (route.substringBefore(':')) {
        in RvSubsRoutes.all -> RvSubsRoute(route, run, pages.push, pages.pop)

        GALLERY -> RvGalleryScreen(onBack = pages.pop)

        WELCOME -> RvWelcome(onAdd = { pages.push(RvSubsRoutes.ADD) })

        CONNECTIONS -> ConnectionsPage(route, pages, run.status is Status.Running)

        CONNECTION -> {
            val i = route.substringAfter(':').toInt()
            val now = remember { System.currentTimeMillis() }
            RvConnectionDetail(RvPolicyData.connections[i], onBack = pages.pop, onClose = pages.pop, onNewRule = { pages.push("${RvPolicyPreviewRoutes.RULE}:$i") }, nowEpochMs = now)
        }

        REPORT -> RvReportSample(failed = route.substringAfter(':', "") == REPORT_FAILED, pages.pop)

        else -> ActivityPage(route, run, options, pages, picking, policy)
    }
}

/** 設定's 依 App, and 授權條款 (其他元件 at `licenses:others`) with each licence's text (`license:<n>`). */
@Composable
private fun AboutAppsPage(route: String, settings: RvSettingsState, onSettings: (RvSettingsState) -> Unit, pages: RvSamplePages) {
    when (route.substringBefore(':')) {
        PERAPP -> PerAppPage(route, settings, onSettings, pages)
        LICENSES -> RvLicensesScreen(onOpen = { pages.push("$LICENSE:$it") }, onBack = pages.pop, onOthers = { pages.push("$LICENSES:$OTHERS") }, others = route == "$LICENSES:$OTHERS")
        else -> rvLicenseEntries().getOrNull(route.substringAfter(':').toInt())?.let { RvLicenseText(it, onBack = pages.pop) }
    }
}

/**
 * 依 App from 設定's saved setting; `perapp:<state>` opens it in one of its goldens' states (`all`, `except`, `search`,
 * `loading`, `saving`, …). A save rebuilds for [RV_SAVE_MS], then 設定 takes the setting.
 */
@Composable
private fun PerAppPage(route: String, settings: RvSettingsState, onSettings: (RvSettingsState) -> Unit, pages: RvSamplePages) {
    var state by remember { mutableStateOf(rvPerAppSample(route.substringAfter(':', ""), settings.perApp)) }
    val activity = LocalActivity.current
    LaunchedEffect(state.save) {
        if (state.save != RvSave.Saving) return@LaunchedEffect
        delay(RV_SAVE_MS)
        onSettings(settings.copy(perApp = state.edited))
        state = state.copy(saved = state.edited, draft = null, save = RvSave.Idle)
    }
    val actions = rvPerAppActions(
        policy = { state = state.withPolicy(it) },
        toggle = { pkg, on -> state = state.withApp(pkg, on) },
        query = { state = state.copy(query = it) },
        save = { state = state.copy(save = RvSave.Saving, rebuildFailed = false) },
        reconnect = { state = state.copy(rebuildFailed = false) },
        addSubscription = { pages.push(RvSubsRoutes.LIST) },
        checkUpdate = { activity?.let(UpdateCheck::openReleases) },
        vpnSettings = { activity?.startActivity(Intent(Settings.ACTION_VPN_SETTINGS)) },
    )
    RvPerAppScreen(state, actions, onBack = pages.pop)
}

/** 連線; `connections:off` shows it with the tunnel off, and 連線 there opens it connected. */
@Composable
private fun ConnectionsPage(route: String, pages: RvSamplePages, running: Boolean) {
    var query by rememberSaveable { mutableStateOf<String?>(null) }
    val routes = RvConnectionsRoutes(open = { pages.push("$CONNECTION:$it") }, query = { query = it }, tab = pages.tab)
    RvConnectionsPage(RvPolicyData.connections, routes, query, connected = running && !route.endsWith(":off"))
}

/**
 * 活動 with its pull-down (open at first when [picking]): a picked node becomes the current one and the picker closes;
 * its page opens over 活動. [route] `state:<notice>` puts a notice on it instead ([NoticeActivity]), `sub-import` the link's sheet.
 */
@Composable
private fun ActivityPage(route: String, run: RvSampleRun, options: RvMotionOptions, pages: RvSamplePages, picking: Boolean, policy: RvPolicyPreviewState) {
    val pull = rememberRvPullState(picking)
    // The outbound card's mode row opens 策略 and 查看全部 all rules; a rule group opens its group's page.
    val toPolicy = { pages.tab(RV_NAV_POLICY) }
    val add = { pages.push(RvSubsRoutes.ADD) }
    val routes = RvActivityRoutes(
        traffic = { upload -> pages.push(if (upload) "$TRAFFIC:up" else TRAFFIC) },
        stats = { pages.push(STATS) },
        search = { pages.push(SEARCH) },
        nodes = { pages.push(NODES) },
        node = { pages.push("$NODE:$it") },
        tab = pages.tab,
        mode = toPolicy,
        rule = { id -> RvPolicyData.groups.firstOrNull { it.id == id }?.let { pages.push("${RvPolicyPreviewRoutes.GROUP}:${it.id}") } ?: toPolicy() },
        rules = { pages.push(RvPolicyPreviewRoutes.RULES) },
        test = run::test,
        subscriptions = { pages.push(RvSubsRoutes.LIST) },
        more = { pages.tab(RV_NAV_SETTINGS) },
    )
    val name = route.substringBefore(':')
    val notice = RvActivityNotice.entries.firstOrNull { name == STATE && it.route == route.substringAfter(':') }
    if (notice != null) {
        NoticeActivity(notice, routes, pages)
        return
    }
    RvPullDown(
        pull,
        activity = { look ->
            // The mode action switches 策略's mode, which 活動 shows, as honk's mode is both pages' in the app.
            val onAction: (ActivityAction) -> Unit = {
                if (it == ActivityAction.Disconnect) run.disconnect()
                if (it is ActivityAction.SetMode) policy.policy = policy.policy.copy(mode = it.mode.routeMode())
            }
            RvActivityScreenSample(
                run.activity(rememberShownSecond({ run.second }, look)), onAction, run.asks::connect, routes,
                mode = policy.policy.mode ?: RvRouteMode.Rule, nodes = run.nodes, subscriptions = run.subscriptions, pull = look, hero = options.hero,
                noSubscription = if (run.subscriptions.isEmpty()) add else null,
                choices = policy.choices.mapValues { it.value.tcpId },
            )
        },
        picker = { motion ->
            val pick: (String) -> Unit = {
                run.currentId = it
                motion.close()
            }
            RvNodePickerSample(run.nodes, run.subscriptions, run.currentId, pick, onDetail = { pages.push("$NODE:$it") }, onClose = motion.close, stretch = motion.stretch, onAdd = add)
        },
    )
    if (name == RvSubsRoutes.IMPORT) ImportSheet(pages)
}

/**
 * 活動 under a notice ([RvActivityNotice.route]): its action clears it (back to 活動), but where the app's opens a page
 * the sample's opens it: 新增訂閱 the add page, 依 App its page, and the crash notice's 匯出報告 回報問題, which writes
 * the report as it opens.
 */
@Composable
private fun NoticeActivity(notice: RvActivityNotice, routes: RvActivityRoutes, pages: RvSamplePages) {
    val add = { pages.push(RvSubsRoutes.ADD) }
    val onNotice = when (notice.remedy) {
        ActivityRemedy.ExportReport -> ({ pages.push(REPORT) })
        ActivityRemedy.AddSubscription -> add
        ActivityRemedy.PerApp -> ({ pages.push(PERAPP) })
        else -> pages.pop
    }
    val empty = notice == RvActivityNotice.NoSubscription
    RvActivityScreenSample(rvNoticeActivity(notice), onAction = {}, onConnect = {}, routes, banner = rvActivityBanner(notice, onNotice), noSubscription = if (empty) add else null)
}

/** A deep link's question over 活動 (`sub-import`): 加入 opens the add page, which imports it. */
@Composable
private fun ImportSheet(pages: RvSamplePages) {
    var importing by remember { mutableStateOf(true) }
    val sub = RvData.subscriptions.first()
    RvImportSheet(importing, sub.name, sub.host, onAdd = {
        importing = false
        pages.push("${RvSubsRoutes.ADD}:importing")
    }, onDismiss = { importing = false })
}

/**
 * The second 活動 shows: the run's, except while the pull or the picker covers 活動 (dimmed or hidden), when it
 * holds the one it had. A tick then changes nothing under the picker, so 活動 is not composed again, nor its glass
 * drawn again, each second; it catches up as it comes back.
 */
@Composable
internal fun rememberShownSecond(second: () -> Int, look: RvPullLook): Int {
    val covered by remember(look) { derivedStateOf { look.progress() > 0f } }
    val held = remember { intArrayOf(0) }
    // Read only while uncovered, so that a tick under the cover does not compose 活動 again.
    if (!covered) held[0] = second()
    return held[0]
}

/**
 * What the sample runs by itself, at the sample's own pace: connecting takes [RV_CONNECT_MS] and ends connected, or
 * failed when it [fails]; disconnecting takes [RV_STOP_MS]; while connected the live minute moves on a [second] at a
 * time; a latency test runs [RV_TEST_MS] and gives every node a new result ([testNode] one node); the current node is
 * the one picked last. A row menu [update]s a subscription (as long as a test, then [refreshed]) or [delete]s it with
 * its nodes; [updateAll] updates every one. 連線 goes through [asks], where the VPN consent connects; unless the
 * permissions were [explained], it explains them first.
 */
@Stable
internal class RvSampleRun(private val scope: CoroutineScope, connected: Boolean, private val fails: Boolean, explained: Boolean = true) {
    var status by mutableStateOf(if (connected) Status.Running(RvData.session.startEpochMs) else Status.Stopped)
        private set
    var second by mutableIntStateOf(0)
    var nodes by mutableStateOf(RvData.nodes)
    var currentId by mutableStateOf(RvData.CURRENT_ID)
    var testing by mutableStateOf(false)
        private set
    var testingNodes by mutableStateOf(emptySet<String>())
        private set
    var subscriptions by mutableStateOf(RvData.subscriptions)
    var updating by mutableStateOf(emptySet<String>())
        private set
    private var rounds = 0
    private var link: Job? = null
    val asks = RvPermissionAsks(explained) { if (it == RvPermission.Vpn) connect() }

    fun connect() {
        if (status is Status.Running || status == Status.Starting) return
        link?.cancel()
        link = scope.launch {
            timed("connect") {
                status = Status.Starting
                delay(RV_CONNECT_MS)
                status = if (fails) Status.Failed(FailureReason.StartFailed) else Status.Running(RvData.nowEpochMs)
                asks.onStatus(status)
            }
        }
    }

    fun disconnect() {
        link?.cancel()
        link = scope.launch {
            timed("disconnect") {
                status = Status.Stopping
                delay(RV_STOP_MS)
                status = Status.Stopped
            }
        }
    }

    fun test() {
        if (testing) return
        testing = true
        scope.launch {
            timed("latency-test") {
                delay(RV_TEST_MS)
                rounds++
                nodes = nodes.map { it.retested(rounds) }
                testing = false
            }
        }
    }

    fun testNode(id: String) {
        if (testing || id in testingNodes) return
        testingNodes += id
        scope.launch {
            timed("latency-test-node") {
                delay(RV_TEST_MS)
                rounds++
                nodes = nodes.map { if (it.id == id) it.retested(rounds) else it }
                testingNodes -= id
            }
        }
    }

    /**
     * Runs [work] as [gesture] for [RvFrames], and on for the longest transition its last change of state starts (a
     * card's size, the hero's fade), so the frames those draw are counted too.
     */
    private suspend fun timed(gesture: String, work: suspend () -> Unit) {
        RvFrames.begin(gesture)
        try {
            work()
            delay(maxOf(RvMotion.MOVE_MS, RvMotion.HERO_FADE_MS).toLong())
        } finally {
            RvFrames.end(gesture)
        }
    }

    fun update(id: String) {
        if (id in updating) return
        updating += id
        scope.launch {
            delay(RV_TEST_MS)
            subscriptions = subscriptions.map { if (it.id == id) it.refreshed() else it }
            updating -= id
        }
    }

    fun updateAll() = subscriptions.forEach { update(it.id) }

    /** Removes the subscription and its nodes; when the main node goes with them, the fastest left takes its place. */
    fun delete(id: String) {
        subscriptions = subscriptions.filterNot { it.id == id }
        nodes = nodes.filterNot { it.subscriptionId == id }
        if (nodes.none { it.id == currentId }) nodes.fastest(1).firstOrNull()?.let { currentId = it.id }
    }

    /** 活動 as the run has it at [second]: live while connected; otherwise its state with no rates and no history. */
    fun activity(second: Int = this.second): RvActivitySampleState {
        val live = rvSampleActivity(currentId, nodes, second)
        return if (status is Status.Running) live else live.copy(status = status, downRate = 0, upRate = 0, downHistory = emptyList(), upHistory = emptyList())
    }
}

/** The node after one more test: the oldest result drops off and a new one, within [SWING] ms of the last, comes in. */
internal fun RvNode.retested(round: Int): RvNode {
    val last = latencyMs ?: medianMs
    val next = last?.let { (it + (id.hashCode() + round * SWING_STEP).mod(SWING * 2 + 1) - SWING).coerceAtLeast(1) }
    return copy(history = history.drop(1) + next)
}

/** The sample's own pace (not motion): a connect, a disconnect, a latency test, and the wait before a launched test. */
internal const val RV_CONNECT_MS = 1_200L
internal const val RV_STOP_MS = 400L
internal const val RV_TEST_MS = 1_200L
private const val RV_SAVE_MS = 1_200L
private const val TEST_DELAY_MS = 1_000L
private const val SWING = 12
private const val SWING_STEP = 7

internal const val ACTIVITY = "activity"
internal const val TRAFFIC = "traffic"
internal const val STATS = "stats"
internal const val SEARCH = "search"
internal const val NODES = "nodes"
internal const val NODE = "node"
internal const val SETTINGS = "settings"
internal const val THEME = "theme"
internal const val DNS = "dns"
internal const val REPORT = "report"

/** `report:failed` opens 回報問題 after a failed build; `report` writes the report as the page opens. */
private const val REPORT_FAILED = "failed"
internal const val PERAPP = "perapp"
internal const val LICENSES = "licenses"
internal const val LICENSE = "license"
private const val OTHERS = "others"
internal const val CONNECTIONS = "connections"
internal const val CONNECTION = "connection"
internal const val GALLERY = "gallery"
internal const val WELCOME = "welcome"
internal const val STATE = "state"

/** The tabs' home routes in the floating nav's order (the app's [dev.doona.android.app.Tab]), which a tab switch slides by. */
internal val TABS = mapOf(RV_NAV_ACTIVITY to ACTIVITY, RV_NAV_POLICY to RvPolicyPreviewRoutes.POLICY, RV_NAV_CONNECTIONS to CONNECTIONS, RV_NAV_SETTINGS to SETTINGS)
