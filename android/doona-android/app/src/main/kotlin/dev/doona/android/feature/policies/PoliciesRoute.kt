package dev.doona.android.feature.policies

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.doona.android.R
import dev.doona.android.app.localNetwork
import dev.doona.android.app.nativeApi
import dev.doona.android.designsystem.rv.LocalRvTesting
import dev.doona.android.designsystem.rv.LocalRvUpdating
import dev.doona.android.designsystem.rv.RvListEdit
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvNoticeKind
import dev.doona.android.feature.messageRes
import dev.doona.android.feature.model.RvGroupKind
import dev.doona.android.feature.model.text
import dev.doona.android.feature.nodes.ui.RvApplyTo

/**
 * The 策略 entry: builds the ViewModel and draws the RV page from its state while the screen is started. [onOpenGroup]
 * pushes a group's page with what the profile shows of it ([groupContent]), and [onOpenSubscriptions] runs the empty state's 新增訂閱; [routes] carries the page's other
 * links (the main node's picker, all rules, the template, a new rule, the tabs, the search); 新增 under the groups starts
 * [NewGroupViewModel]'s draft afresh and opens 新增群組 ([onNewGroup]). The bar's two actions are the
 * ViewModel's, and a failed action shows as the page's banner with 重試 until an attempt succeeds (plan 8). While
 * 測試所有策略群組 runs every latency shows its busy bar ([LocalRvTesting]); while 更新訂閱 runs every subscription's row
 * does ([LocalRvUpdating]), as 節點's and 訂閱's do for an update.
 */
@Composable
internal fun PoliciesRoute(
    onOpenGroup: (String, RvGroupContent?) -> Unit,
    onOpenSubscriptions: () -> Unit,
    routes: RvPolicyRoutes = RvPolicyRoutes(),
    onNewGroup: () -> Unit = {},
) {
    val viewModel: PoliciesViewModel = viewModel(factory = PoliciesViewModel.factory(nativeApi(), localNetwork()))
    PoliciesRoute(viewModel, onOpenGroup, onOpenSubscriptions, routes, onNewGroup)
}

/** 策略 on a given [viewModel]: the page as [PoliciesRoute] draws it, for a caller (a test) that makes its own. */
@Composable
internal fun PoliciesRoute(
    viewModel: PoliciesViewModel,
    onOpenGroup: (String, RvGroupContent?) -> Unit,
    onOpenSubscriptions: () -> Unit,
    routes: RvPolicyRoutes = RvPolicyRoutes(),
    onNewGroup: () -> Unit = {},
) {
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.load() }
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    val profile = ui.profile
    val newGroup: NewGroupViewModel = viewModel()
    val updating = if (PolicyAction.Update in ui.running) profile?.subscriptions?.mapTo(HashSet()) { it.id }.orEmpty() else emptySet()
    CompositionLocalProvider(LocalRvTesting provides (PolicyAction.TestAll in ui.running), LocalRvUpdating provides updating) {
        RvPolicyScreen(
            ui.state,
            viewModel::onChange,
            RvPolicyRoutes(
                group = { id -> onOpenGroup(id, profile?.groupContent(id)) },
                mainNode = routes.mainNode,
                rules = routes.rules,
                template = routes.template,
                newRule = routes.newRule,
                tab = routes.tab,
                testAll = viewModel::testAll,
                update = viewModel::updateSubscriptions,
                search = routes.search,
                config = routes.config,
            ),
            noSubscription = onOpenSubscriptions.takeIf { ui.empty },
            loading = ui.loading,
            banner = ui.failure?.let { policyBanner(it, viewModel::retry, routes.config) },
            profile = ui.profile,
            configRev = ui.configRev,
            groupsEdit = RvListEdit(
                onAdd = {
                    newGroup.reset()
                    onNewGroup()
                },
                onRemove = viewModel::removeGroup,
                onMove = viewModel::moveGroup,
            ),
        )
    }
}

/**
 * Group [id]'s page as this profile already read it, for that page to draw until its own read lands (owner, q-group-cold
 * 2026-11-29): its nodes' subscriptions, and each network's member as honk gave it.
 */
internal fun RvPolicyProfile.groupContent(id: String): RvGroupContent? {
    val group = (listOfNotNull(main) + groups).firstOrNull { it.id == id } ?: return null
    val udp = group.udpId
    val held = group.members.mapNotNullTo(HashSet()) { it.subscriptionId }
    val choice = RvApplyChoice(group.selectedId, udp, apart = udp != group.selectedId)
    return RvGroupContent(group, subscriptions.filter { it.id in held }, choice, RvApplyTo.Tcp, group.kind == RvGroupKind.Score, nowEpochMs, tcpLeaf = group.tcpLeaf, udpLeaf = group.udpLeaf)
}

/**
 * The banner of a failed [failure]: what failed over the engine's reason, and 重試 ([onRetry]); a change the app refused
 * says why, and opens the configuration ([onConfig]), where the file can be changed by hand.
 */
@Composable
private fun policyBanner(failure: PolicyFailure, onRetry: () -> Unit, onConfig: () -> Unit) = RvNotice(
    RvNoticeKind.Error,
    stringResource(failure.action.title),
    stringResource(failure.reason ?: failure.code.messageRes()),
    stringResource(if (failure.reason == null) R.string.rv_retry else R.string.rv_config_open),
    if (failure.reason == null) onRetry else onConfig,
)

/** What a failed action's banner is titled, as 活動's and the picker's failures are (pv-d M8). */
@get:StringRes
private val PolicyAction.title: Int
    get() = when (this) {
        PolicyAction.Read -> R.string.rv_policy_read_failed
        PolicyAction.Mode -> R.string.rv_failed_switch_mode
        PolicyAction.MainNode -> R.string.rv_failed_switch_node
        PolicyAction.TestAll -> R.string.rv_failed_test_latency
        PolicyAction.Ads -> R.string.rv_policy_failed_ads
        PolicyAction.Quic -> R.string.rv_policy_failed_quic
        PolicyAction.Update -> R.string.rv_policy_failed_update
        PolicyAction.RemoveGroup, PolicyAction.MoveGroup -> R.string.rv_config_apply_failed
    }
