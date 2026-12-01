package dev.doona.android.app

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberNavBackStack
import dev.doona.android.data.settings.UpdateCheck
import dev.doona.android.designsystem.components.DoonaHubShell
import dev.doona.android.designsystem.components.DoonaHubTab
import dev.doona.android.designsystem.rv.RvFloatingNav
import dev.doona.android.designsystem.rv.RvOverDoona
import dev.doona.android.designsystem.rv.rememberRvGlass
import dev.doona.android.designsystem.rv.rememberRvPullState
import dev.doona.android.designsystem.rv.rvGlassSource
import dev.doona.android.designsystem.rv.rvNavClearance
import dev.doona.android.designsystem.theme.DoonaTheme
import dev.doona.android.engine.Engine
import dev.doona.android.engine.InstalledApps
import dev.doona.android.engine.NetworkState
import dev.doona.android.engine.Status
import dev.doona.android.feature.activity.ActivityRoute
import dev.doona.android.feature.activity.ActivityRoutes
import dev.doona.android.feature.activity.ConnectRefusals
import dev.doona.android.feature.connections.ConnectionRoute
import dev.doona.android.feature.connections.ConnectionsRoute
import dev.doona.android.feature.connections.ConnectionsViewModel
import dev.doona.android.feature.model.RvMatchKind
import dev.doona.android.feature.nodes.MainNodeRoute
import dev.doona.android.feature.nodes.NodeRoute
import dev.doona.android.feature.nodes.NodeSearchRoute
import dev.doona.android.feature.nodes.NodesHaptics
import dev.doona.android.feature.nodes.NodesPull
import dev.doona.android.feature.nodes.NodesRoute
import dev.doona.android.feature.nodes.NodesViewModel
import dev.doona.android.feature.onboarding.FirstRunGate
import dev.doona.android.feature.perapp.PerAppRoute
import dev.doona.android.feature.policies.EffectiveConfigRoute
import dev.doona.android.feature.policies.GroupEditRoute
import dev.doona.android.feature.policies.GroupMembersRoute
import dev.doona.android.feature.policies.GroupNewRoute
import dev.doona.android.feature.policies.GroupOptionRoute
import dev.doona.android.feature.policies.GroupRoute
import dev.doona.android.feature.policies.PoliciesRoute
import dev.doona.android.feature.policies.RouteTraceRoute
import dev.doona.android.feature.policies.RuleEditRoute
import dev.doona.android.feature.policies.RulesRoute
import dev.doona.android.feature.policies.RvGroupContent
import dev.doona.android.feature.policies.RvGroupOption
import dev.doona.android.feature.policies.RvPolicyRoutes
import dev.doona.android.feature.policies.RvRuleDraft
import dev.doona.android.feature.policies.RvRulesRoutes
import dev.doona.android.feature.policies.ServiceRulesRoute
import dev.doona.android.feature.policies.TemplateImpactRoute
import dev.doona.android.feature.policies.TemplateRoute
import dev.doona.android.feature.stats.StatsRoute
import dev.doona.android.feature.subscriptions.SubAddRoute
import dev.doona.android.feature.subscriptions.SubDetailRoute
import dev.doona.android.feature.subscriptions.SubscriptionImports
import dev.doona.android.feature.subscriptions.SubscriptionsRoute
import dev.doona.android.feature.subscriptions.rememberSubscriptionImports
import dev.doona.android.feature.traffic.TrafficRoute
import dev.doona.android.report.CrashOffer
import dev.doona.android.vpn.tunCarries
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * The old hub bar's frame (see [DoonaHubShell]), which the old pages' screenshot cases still draw them in until the page
 * lanes delete those goldens (plan §2.5). The app itself frames its tab roots with RV's floating nav ([RvNavHost]).
 */
@Composable
fun DoonaAppShell(current: Tab, onSelect: (Tab) -> Unit, content: @Composable () -> Unit) {
    DoonaHubShell(
        tabs = Tab.entries.map { DoonaHubTab(stringResource(it.label), it.icon) },
        selected = current.ordinal,
        onSelect = { onSelect(Tab.entries[it]) },
        content = content,
    )
}

/**
 * The app shell: one back stack shown by [RvNavHost], RV's NavDisplay. The back stack is saved with the activity,
 * so it survives configuration changes and process death; each entry gets its own ViewModels and saved state.
 * [start] must begin with [ActivityKey]. [imports] is the app-wide subscription import in flight; the default lives
 * as long as the composition. [version] is the app's version name for the settings, read by the activity. The sheets
 * over every page are the activity's ([AppSheets]). [crashOffer] puts the crash notice on 活動; [network] (the
 * engine's by default) and [refusals] (`AppContainer.connectRefusals`) put its offline and refusal notices there;
 * [onSystemSettings] opens one of the system's settings pages, which the activity starts; [lanAsking] is whether the
 * local network prompt is up (one of [AppSheets]), so 新增訂閱 waits for it. A host without them refuses nothing, opens
 * no settings and never asks.
 */
@Composable
internal fun DoonaApp(
    engine: Engine,
    installedApps: InstalledApps,
    onConnect: () -> Unit,
    start: List<NavKey> = listOf(ActivityKey),
    imports: SubscriptionImports = rememberSubscriptionImports(nativeApi()),
    version: String = "",
    crashOffer: CrashOffer? = null,
    network: Flow<NetworkState> = engine.network,
    refusals: ConnectRefusals = remember { ConnectRefusals() },
    onSystemSettings: (SystemSettings) -> Unit = {},
    lanAsking: Flow<Boolean> = flowOf(false),
) {
    val backStack = rememberNavBackStack(*start.toTypedArray())
    val destination = backStack.lastOrNull()
    var openNodeSheet by rememberSaveable { mutableStateOf(false) }
    val addNode: () -> Unit = {
        openNodeSheet = true
        backStack.push(SubscriptionsKey)
    }
    // The rules 全部規則's 新增 holds, in order, on their way from the rule's page back to the list (owner, q-rule-draft
    // 2026-11-29): a second can come back before the list's first read lands. Saved, since the draft has left its page.
    var heldRules by rememberSaveable(stateSaver = HeldRulesSaver) { mutableStateOf(emptyList<RvRuleDraft>()) }
    // A group as 策略 read it, on its way to the group's page, which draws it until its own read (owner, q-group-cold
    // 2026-11-29); only in memory, never in the GroupKey, which is restored with an id alone.
    var seenGroup by remember { mutableStateOf<RvGroupContent?>(null) }
    val onTab: (Int) -> Unit = { backStack.selectTab(it) }
    val onReselect: () -> Boolean = { backStack.reselectTab() }
    // Held beside the root 活動 rather than in an entry: the pull-down and every 節點 page read one catalog, mapped once.
    val nodes: NodesViewModel = viewModel(factory = NodesViewModel.factory(nativeApi(), localNetwork()))
    NodesHaptics(nodes)
    if (destination == ActivityKey || destination == NodesKey || destination is NodeKey || destination == MainNodeChoiceKey || destination == NodeSearchKey) {
        LaunchedEffect(nodes) { nodes.load() }
    }
    // The 連線 list and a connection's page read one list, held by the owner 節點's is held by; built when 連線 first shows.
    val owner = checkNotNull(LocalViewModelStoreOwner.current) { "DoonaApp runs inside a ViewModelStoreOwner" }
    val connections: @Composable () -> ConnectionsViewModel = { viewModel(owner, factory = ConnectionsViewModel.factory(nativeApi(), installedApps)) }
    val status by engine.status.collectAsStateWithLifecycle()
    RvOverDoona {
        RvNavHost(backStack, Modifier.fillMaxSize()) {
            entry<ActivityKey> {
                // 活動 draws its own floating nav; the gate's welcome page takes the welcome frame and its nav.
                val releases = rememberOpenReleases { backStack.selectTab(Tab.Settings) }
                val routes = remember(backStack, onSystemSettings, releases) { activityRoutes(backStack, onSystemSettings, releases) }
                FirstRunGate(engine, imports, onAdd = { backStack.push(SubAddKey) }, frame = { scroll, page -> WelcomeFrame(onTab, onReselect, scroll, page) }) {
                    NodesPull(nodes, rememberRvPullState(), onDetail = { backStack.push(NodeKey(it)) }, onAdd = { backStack.push(SubAddKey) }, onAddNode = addNode) { look ->
                        ActivityRoute(engine, crashOffer, network, refusals, onConnect, routes, look)
                    }
                }
            }
            entry<PoliciesKey> {
                PoliciesRoute(
                    onOpenGroup = { id, seen ->
                        seenGroup = seen
                        backStack.push(GroupKey(id))
                    },
                    onOpenSubscriptions = { backStack.push(SubscriptionsKey) },
                    onNewGroup = { backStack.push(GroupNewKey) },
                    routes = RvPolicyRoutes(
                        mainNode = { backStack.push(MainNodeChoiceKey) },
                        rules = { backStack.push(RulesKey) },
                        newRule = { backStack.push(RuleEditKey(null)) },
                        template = { backStack.push(TemplateKey) },
                        config = { backStack.push(ConfigKey) },
                        tab = onTab,
                        search = { backStack.push(NodeSearchKey) },
                    ),
                )
            }
            entry<GroupKey> { key ->
                val seen = seenGroup?.takeIf { it.group.id == key.groupId }
                // The page's ViewModel took it as it was built; another way in brings only the id.
                if (seen != null) LaunchedEffect(Unit) { seenGroup = null }
                GroupRoute(
                    key.groupId,
                    onBack = { backStack.pop(key) },
                    onNodeDetail = { backStack.push(NodeKey(it)) },
                    onEdit = { backStack.push(GroupEditKey(key.groupId)) },
                    onMissing = { if (backStack.lastOrNull() == key) backStack.selectTab(Tab.Policies) },
                    seen = seen,
                )
            }
            entry<GroupEditKey> { key ->
                GroupEditRoute(
                    key.groupId,
                    onBack = { backStack.pop(key) },
                    onDone = { id -> backStack.leaveGroupEditor(key, id) },
                    onOpenSource = { backStack.push(ConfigSourceKey(it)) },
                    onPick = { backStack.push(GroupOptionKey(key.groupId, it.name)) },
                    onAddMember = { backStack.push(GroupMembersKey(key.groupId)) },
                )
            }
            entry<GroupNewKey> { key ->
                GroupNewRoute(
                    onBack = { backStack.pop(key) },
                    onPick = { backStack.push(GroupOptionKey(null, it.name)) },
                    onAddMember = { backStack.push(GroupMembersKey(null)) },
                    onConfig = { backStack.push(ConfigKey) },
                )
            }
            entry<GroupMembersKey> { key -> GroupMembersRoute(key.groupId, onBack = { backStack.pop(key) }) }
            entry<GroupOptionKey> { key -> GroupOptionRoute(key.groupId, RvGroupOption.valueOf(key.option), onBack = { backStack.pop(key) }) }
            entry<RulesKey> { key ->
                RulesRoute(
                    onBack = { backStack.pop(key) },
                    onTemplate = { backStack.push(TemplateKey) },
                    onOpen = { backStack.push(RuleEditKey(it)) },
                    onNew = { backStack.push(RuleEditKey(null)) },
                    onService = { backStack.push(ServiceRulesKey) },
                    routes = RvRulesRoutes(effective = { backStack.push(EffectiveConfigKey) }),
                    held = heldRules,
                    onHeld = { heldRules = heldRules.drop(1) },
                )
            }
            entry<RuleEditKey> { key ->
                val onHold: (RvRuleDraft) -> Unit = {
                    heldRules = heldRules + it
                    backStack.pop(key)
                }
                // 新增 on 全部規則 holds the rule there; a new rule from anywhere else is written at once.
                val holds = key.ruleId == null && backStack.getOrNull(backStack.indexOf(key) - 1) == RulesKey
                RuleEditRoute(
                    key.ruleId,
                    onBack = { backStack.pop(key) },
                    onOpenSource = { path, line -> backStack.push(ConfigSourceKey(path, line)) },
                    destination = key.destination,
                    onHold = onHold.takeIf { holds },
                )
            }
            entry<TemplateKey> { key -> TemplateRoute(onBack = { backStack.pop(key) }, onReview = { backStack.push(TemplateImpactKey(it)) }) }
            entry<ServiceRulesKey> { key -> ServiceRulesRoute(onBack = { backStack.pop(key) }) }
            entry<TemplateImpactKey> { key ->
                TemplateImpactRoute(key.templateId, onBack = { backStack.pop(key) }, onApplied = { backStack.selectTab(Tab.Policies) })
            }
            entry<EffectiveConfigKey> { key ->
                EffectiveConfigRoute(engine, onBack = { backStack.pop(key) }, onRules = { backStack.push(RulesKey) }, onTrace = { backStack.push(RouteTraceKey) })
            }
            entry<RouteTraceKey> { key -> RouteTraceRoute(carries = ::tunCarries, onBack = { backStack.pop(key) }, onOpenSource = { path, line -> backStack.push(ConfigSourceKey(path, line)) }) }
            configEntries(backStack)
            entry<SubscriptionsKey> { key ->
                SubscriptionsRoute(
                    onBack = { backStack.pop(key) },
                    onOpen = { backStack.push(SubDetailKey(it)) },
                    onAdd = { backStack.push(SubAddKey) },
                    onOpenNode = { backStack.push(NodeKey(it)) },
                    onViewGroups = { backStack.selectTab(Tab.Policies) },
                    openNodeSheet = openNodeSheet,
                    onSheetOpened = { openNodeSheet = false },
                )
            }
            entry<SubAddKey> { key ->
                SubAddRoute(imports, lanAsking, onBack = { backStack.pop(key) })
            }
            entry<SubDetailKey> { key ->
                SubDetailRoute(key.subscriptionId, onBack = { backStack.pop(key) })
            }
            // 設定 and its pages draw their own floating nav.
            settingsEntries(backStack, engine, version, onTab)
            entry<StatsKey> { key -> StatsRoute(onBack = { backStack.pop(key) }, onOpenReport = { backStack.push(ReportKey) }) }
            entry<PerAppKey> { key ->
                PerAppRoute(
                    engine,
                    installedApps,
                    onConnect,
                    onAddSubscription = { backStack.push(SubscriptionsKey) },
                    onCheckUpdate = rememberOpenReleases(),
                    onBack = { backStack.pop(key) },
                )
            }
            entry<TrafficKey> { key -> TrafficRoute(engine.status, key.upload, onBack = { backStack.pop(key) }) }
            entry<NodesKey> { key ->
                NodesRoute(
                    nodes,
                    onBack = { backStack.pop(key) },
                    onOpen = { backStack.push(NodeKey(it)) },
                    onAllNodes = { backStack.push(MainNodeChoiceKey) },
                    onAdd = { backStack.push(SubAddKey) },
                    onAddNode = addNode,
                )
            }
            entry<NodeKey> { key -> NodeRoute(nodes, key.nodeId, onBack = { backStack.pop(key) }) }
            entry<NodeSearchKey> { key ->
                NodeSearchRoute(nodes, onClose = { backStack.pop(key) }, onDetail = { backStack.push(NodeKey(it)) }, onAdd = { backStack.push(SubAddKey) }, onAddNode = addNode)
            }
            entry<ConnectionsKey> {
                ConnectionsRoute(connections(), (status as? Status.Running)?.sinceEpochMs, onOpen = { backStack.push(ConnectionKey(it)) }, onTab = onTab)
            }
            entry<ConnectionKey> { key ->
                ConnectionRoute(connections(), key.connectionId, (status as? Status.Running)?.sinceEpochMs, onBack = { backStack.pop(key) }, onNewRule = { backStack.push(RuleEditKey(null, it)) })
            }
            entry<MainNodeChoiceKey> { key ->
                MainNodeRoute(nodes, onBack = { backStack.pop(key) }, onSearch = { backStack.push(NodeSearchKey) }, onAdd = { backStack.push(SubAddKey) }, onAddNode = addNode)
            }
        }
    }
}

private val HeldRulesSaver = listSaver<List<RvRuleDraft>, Any>(
    save = { drafts -> drafts.flatMap { listOf(it.kind.name, it.value, it.targetId, it.enabled, it.must) } },
    restore = { saved -> saved.chunked(5).map { RvRuleDraft(RvMatchKind.valueOf(it[0] as String), it[1] as String, it[2] as String, it[3] as Boolean, it[4] as Boolean) } },
)

/** The system settings pages the app opens; the activity starts each by its intent. */
enum class SystemSettings { Vpn, Network, Notifications }

/**
 * Where 活動 leads: the pages with an entry here, 設定 for 更多 and 檢查更新 (q-actmore), 回報問題
 * for the crash notice's 匯出報告, and the system's settings for the notices that need them.
 */
private fun activityRoutes(backStack: MutableList<NavKey>, onSystemSettings: (SystemSettings) -> Unit, openReleases: () -> Unit) = ActivityRoutes(
    traffic = { backStack.push(TrafficKey(it)) },
    stats = { backStack.push(StatsKey) },
    search = { backStack.push(NodeSearchKey) },
    nodes = { backStack.push(NodesKey) },
    node = { backStack.push(NodeKey(it)) },
    tab = { backStack.selectTab(it) },
    rule = { backStack.push(GroupKey(it)) },
    rules = { backStack.push(RulesKey) },
    subscriptions = { backStack.push(SubscriptionsKey) },
    more = { backStack.selectTab(Tab.Settings) },
    addSubscription = { backStack.push(SubAddKey) },
    perApp = { backStack.push(PerAppKey) },
    checkUpdate = openReleases,
    exportReport = { received ->
        backStack.push(ReportKey)
        received()
    },
    networkSettings = { onSystemSettings(SystemSettings.Network) },
    notifySettings = { onSystemSettings(SystemSettings.Notifications) },
    vpnSettings = { onSystemSettings(SystemSettings.Vpn) },
)

/**
 * The welcome page on 活動's root, above RV's floating nav, which 活動 itself draws. The page ends where the nav's
 * clearance begins, so nothing it shows lies under the nav; the nav's glass blurs the page's colour. The nav folds away
 * with the page's [scroll], and tapping 活動 again glides the page to its top: the frame draws the nav on the tab's root
 * only, so [onReselect] has no page above the root to pop and returns false.
 */
@Composable
internal fun WelcomeFrame(onTab: (Int) -> Unit, onReselect: () -> Boolean, scroll: ScrollState, content: @Composable () -> Unit) {
    val glass = rememberRvGlass()
    val insets = DoonaTheme.insets
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .rvGlassSource(glass)
                .background(DoonaTheme.colors.page)
                .padding(bottom = rvNavClearance(insets))
                .consumeWindowInsets(insets.only(WindowInsetsSides.Bottom)),
        ) { content() }
        RvFloatingNav(Tab.Activity.navId, onTab, glass, scroll, insets, Modifier.align(Alignment.BottomCenter), onReselect)
    }
}

/**
 * 檢查更新 for a page in `feature/`, which may not reach `data/`: the releases page, opened from the app's activity, or
 * [onFailed] when no app opens it.
 */
@Composable
private fun rememberOpenReleases(onFailed: () -> Unit = {}): () -> Unit {
    val activity = LocalActivity.current
    return remember<() -> Unit>(activity) { { if (activity?.let(UpdateCheck::openReleases) != true) onFailed() } }
}
