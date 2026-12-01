package dev.doona.android.feature.nodes

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.doona.android.R
import dev.doona.android.designsystem.rv.LocalRvTesting
import dev.doona.android.designsystem.rv.LocalRvTestingNodes
import dev.doona.android.designsystem.rv.LocalRvUpdating
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvNoticeKind
import dev.doona.android.designsystem.rv.RvPullDown
import dev.doona.android.designsystem.rv.RvPullLook
import dev.doona.android.designsystem.rv.RvPullState
import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.RvActionHaptic
import dev.doona.android.feature.RvRejectHaptic
import dev.doona.android.feature.messageRes
import dev.doona.android.feature.model.RvGroupKind
import dev.doona.android.feature.model.RvNodeSort
import dev.doona.android.feature.nodes.ui.LocalRvRowActions
import dev.doona.android.feature.nodes.ui.RvApplyTo
import dev.doona.android.feature.nodes.ui.RvRowActions
import dev.doona.android.feature.policies.MemberGroupsCard
import dev.doona.android.feature.policies.RvApplyChoice
import dev.doona.android.honk.SelectionNetwork
import kotlinx.coroutines.flow.filter

/*
 * The 節點 pages on the one [NodesViewModel] that 活動's entry holds (plan 2.2): the routing builds it there with
 * `NodesViewModel.factory(api)` and hands the same instance to the pull-down, 節點, a node's page, search and the main
 * node's picker, so each reads the catalog mapped once.
 */

/** 節點: the map, the fastest nodes and every node by part of the world. Before the catalog is read, the page's skeleton. */
@Composable
internal fun NodesRoute(viewModel: NodesViewModel, onBack: () -> Unit, onOpen: (String) -> Unit, onAllNodes: () -> Unit, onAdd: () -> Unit, onAddNode: () -> Unit) {
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val page = remember(ui.state) { RvNodesPageState(ui.state.nodes, ui.state.current, ui.state.subscriptions) }
    val haptic = LocalHapticFeedback.current
    NodesLocals(viewModel, ui) {
        RvNodesPage(
            page,
            onBack,
            onOpen = onOpen,
            onAllNodes = onAllNodes,
            onAdd = onAdd,
            onAddNode = onAddNode,
            score = ui.score,
            caption = mainCaption(ui),
            banner = ui.failure?.let { nodesBanner(it, viewModel) { haptic.performHapticFeedback(HapticFeedbackType.Confirm) } },
            loading = !ui.loaded,
        )
    }
}

/**
 * A node's page: its tests with their times, 使用 and 測試延遲. Until the catalog is read the same page waits with its
 * skeleton, or a failed read's banner; a node gone from the catalog leaves the page.
 */
@Composable
internal fun NodeRoute(viewModel: NodesViewModel, nodeId: String, onBack: () -> Unit) {
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val node = ui.state.node(nodeId)
    // Before the node is read only a failed read heads the page; once read, any failure.
    val failure = if (node == null) ui.failure?.takeIf { it.action == NodesAction.Read } else ui.failure
    if (node == null && failure == null) LaunchedEffect(nodeId) { viewModel.catalogState()?.let { if (it.node(nodeId) == null) onBack() } }
    val haptic = LocalHapticFeedback.current
    NodesLocals(viewModel, ui) {
        RvNodeDetail(
            node,
            current = nodeId in ui.state.current,
            testedAtEpochMs = ui.state.testedAt[nodeId].orEmpty(),
            onBack = onBack,
            onUse = { viewModel.pick(nodeId) { haptic.performHapticFeedback(HapticFeedbackType.Confirm) } },
            onTest = { viewModel.testNode(nodeId) },
            banner = failure?.let { nodesBanner(it, viewModel) { haptic.performHapticFeedback(HapticFeedbackType.Confirm) } },
            score = ui.score,
            canUse = nodeId in ui.state.carried,
            reason = if (ui.state.main == null) stringResource(R.string.rv_main_node_none) else null,
        )
    }
}

/**
 * The search page (brief rv-gestures G7): the picker with its field focused; a pick makes the node the main one and,
 * once the core has switched, closes. A failed pick leaves the page open under its banner.
 */
@Composable
internal fun NodeSearchRoute(viewModel: NodesViewModel, onClose: () -> Unit, onDetail: (String) -> Unit, onAdd: () -> Unit, onAddNode: () -> Unit) {
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    var applyTo by rememberSaveable { mutableStateOf(RvApplyTo.Both) }
    val apply = applyTo.takeIf { ui.state.split }
    NodesLocals(viewModel, ui) {
        RvNodePicker(
            ui.state.nodes,
            ui.state.subscriptions,
            ui.state.currentId,
            ui.nowEpochMs,
            onPick = { viewModel.pick(it, apply.network(), onClose) },
            onDetail = onDetail,
            onClose = onClose,
            searchPage = true,
            banner = ui.failure?.let { nodesBanner(it, viewModel, onClose) },
            caption = mainCaption(ui),
            alsoCurrent = ui.state.current,
            score = ui.score,
            apply = apply,
            onApply = { applyTo = it },
            onAdd = onAdd,
            onAddNode = onAddNode,
            loading = !ui.loaded,
            memberGroups = memberGroups(ui.state) { viewModel.pick(it, apply.network(), onClose) },
        )
    }
}

/**
 * The main node's picker, pushed from 規則's 主節點 card: a tap picks the node and the page stays. The order and 套用到
 * are kept for the page's life on the back stack; a failed pick or test shows its banner.
 */
@Composable
internal fun MainNodeRoute(viewModel: NodesViewModel, onBack: () -> Unit, onSearch: () -> Unit, onAdd: () -> Unit, onAddNode: () -> Unit) {
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    var sort by rememberSaveable { mutableStateOf(RvNodeSort.Latency) }
    var applyTo by rememberSaveable { mutableStateOf(RvApplyTo.Both) }
    val apply = applyTo.takeIf { ui.state.split }
    NodesLocals(viewModel, ui) {
        RvNodePickerPage(
            ui.state.nodes,
            ui.state.subscriptions,
            ui.state.currentId,
            sort,
            { sort = it },
            onPick = { viewModel.pick(it, apply.network()) },
            onBack = onBack,
            onTest = viewModel::test,
            onSearch = onSearch,
            nowEpochMs = ui.nowEpochMs,
            onAdd = onAdd,
            onAddNode = onAddNode,
            caption = mainCaption(ui),
            banner = ui.failure?.let { nodesBanner(it, viewModel) },
            alsoCurrent = ui.state.current,
            score = ui.score,
            apply = apply,
            onApply = { applyTo = it },
            loading = !ui.loaded,
            memberGroups = memberGroups(ui.state) { viewModel.pick(it, apply.network()) },
        )
    }
}

/**
 * 活動 with the node picker it pulls down (ARCH D30), hosted inside 活動's entry and not on the back stack, so 活動 keeps
 * its state while the picker covers it. A pick switches the main node and, once the core has switched, closes the picker;
 * a failed pick leaves it open under its banner. A long press or the row's info mark opens the node's page ([onDetail]);
 * with no node, the empty state's 新增訂閱 runs [onAdd]. [activity] is 活動's route, given the pull's look.
 */
@Composable
internal fun NodesPull(
    viewModel: NodesViewModel,
    state: RvPullState,
    onDetail: (String) -> Unit,
    onAdd: () -> Unit,
    onAddNode: () -> Unit,
    activity: @Composable (RvPullLook) -> Unit,
) {
    // 活動 can test the nodes while the picker is away: it reads them again as it comes out.
    LaunchedEffect(viewModel, state) { snapshotFlow { state.drawn }.filter { it }.collect { viewModel.load() } }
    RvPullDown(state, activity) { motion ->
        val ui by viewModel.ui.collectAsStateWithLifecycle()
        var applyTo by rememberSaveable { mutableStateOf(RvApplyTo.Both) }
        val apply = applyTo.takeIf { ui.state.split }
        NodesLocals(viewModel, ui, shown = state.drawn) {
            RvNodePicker(
                ui.state.nodes,
                ui.state.subscriptions,
                ui.state.currentId,
                ui.nowEpochMs,
                onPick = { viewModel.pick(it, apply.network(), motion.close) },
                onDetail = onDetail,
                onClose = motion.close,
                stretch = motion.stretch,
                banner = ui.failure?.let { nodesBanner(it, viewModel, motion.close) },
                caption = mainCaption(ui),
                alsoCurrent = ui.state.current,
                score = ui.score,
                apply = apply,
                onApply = { applyTo = it },
                onAdd = onAdd,
                onAddNode = onAddNode,
                loading = !ui.loaded,
                memberGroups = memberGroups(ui.state) { viewModel.pick(it, apply.network(), motion.close) },
            )
        }
    }
}

/**
 * The main group's member groups for a picker, as the group's page lists them (null with none): a tap selects that group
 * by its own member id ([onPick]), so two groups that end on one node are two choices.
 */
private fun memberGroups(state: NodesState, onPick: (String) -> Unit): (@Composable () -> Unit)? {
    val main = state.main?.takeIf { it.groups.isNotEmpty() } ?: return null
    val choice = RvApplyChoice(main.selectedId, state.udpMemberId, state.split)
    return {
        // A member group picked is confirmed under the finger, as a node picked in the picker is.
        val haptic = LocalHapticFeedback.current
        MemberGroupsCard(main.groups, choice, main.kind == RvGroupKind.Score) {
            haptic.performHapticFeedback(HapticFeedbackType.Confirm)
            onPick(it)
        }
    }
}

/**
 * What every 節點 route gives its page: the test running ([LocalRvTesting]), the subscriptions updating
 * ([LocalRvUpdating]) and the rows' menus' actions ([LocalRvRowActions]) on [viewModel]: 設為主節點 (for a node a member
 * of the main group carries), 測試延遲, 複製分享連結, and a subscription's 更新 and 刪除. A pull-down picker not [shown]
 * follows no test or update, as [RvPullDown] keeps it (a busy bar would run in each row).
 */
@Composable
private fun NodesLocals(viewModel: NodesViewModel, ui: NodesUi, shown: Boolean = true, content: @Composable () -> Unit) {
    val carried = ui.state.carried
    val haptic = LocalHapticFeedback.current
    val copy = rememberCopy()
    val actions = remember(viewModel, carried, copy, haptic) {
        RvRowActions(
            useNode = { viewModel.pick(it) { haptic.performHapticFeedback(HapticFeedbackType.Confirm) } },
            testNode = viewModel::testNode,
            updateSubscription = viewModel::update,
            deleteSubscription = viewModel::remove,
            copyLink = { id -> viewModel.copyLink(id, copy) },
            carried = carried,
        )
    }
    CompositionLocalProvider(
        LocalRvTesting provides (shown && ui.testing?.isEmpty() == true),
        LocalRvTestingNodes provides if (shown) ui.testing.orEmpty() else emptySet(),
        LocalRvUpdating provides if (shown) ui.updating else emptySet(),
        LocalRvRowActions provides actions,
        content = content,
    )
}

/**
 * The line under the title: what a pick does, and why faded rows take none. With no main group (a hand-edited profile
 * may have none) no node can be the main one, which is why every row is faded (q-p3a-nomain); while the main group
 * carries only some nodes, the hint also says the faded ones are outside it.
 */
@Composable
private fun mainCaption(ui: NodesUi): String = stringResource(
    when {
        ui.loaded && ui.state.main == null -> R.string.rv_main_node_none
        ui.state.nodes.any { it.id !in ui.state.carried } -> R.string.rv_main_node_hint_some
        else -> R.string.rv_main_node_hint
    },
)

/**
 * The banner of a failed action: what failed over the engine's reason, and 重試 on [viewModel], as the group page's (pv-d
 * M8); a pick retried runs [onPicked] once honk has switched, as the page's own pick does.
 */
@Composable
private fun nodesBanner(failure: NodesFailure, viewModel: NodesViewModel, onPicked: () -> Unit = {}): RvNotice {
    val copy = rememberCopy()
    return RvNotice(
        RvNoticeKind.Error,
        if (failure.action == NodesAction.Update) {
            stringResource(R.string.rv_sub_failed_title, failure.subject.orEmpty())
        } else {
            stringResource(failure.action.title)
        },
        stringResource(if (failure.action == NodesAction.Share) shareReason(failure.code) else failure.code.messageRes()),
        stringResource(R.string.rv_retry),
        { viewModel.retry(onPicked, copy) },
    )
}

/** Why a share link could not be copied: one fixed reason where honk cannot write the node as a link (422, 403). */
@StringRes
internal fun shareReason(code: ErrorCode): Int =
    if (code == ErrorCode.InvalidArgument || code == ErrorCode.SecretInContent) R.string.rv_reason_no_share_link else code.messageRes()

/** Where this page puts a share link: [copySensitive] through its own context and haptics, given with each copy and not kept. */
@Composable
private fun rememberCopy(): (String) -> Unit {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    return remember(context, haptic) { { link -> context.copySensitive(link, haptic) } }
}

/**
 * [link] on the clipboard, marked sensitive: Android masks it in its copy preview and keeps it out of suggestions. The
 * copy is confirmed through [haptic] once the link is there.
 */
@SuppressLint("InlinedApi") // Before Android 13 the extra is ignored.
internal fun Context.copySensitive(link: String, haptic: HapticFeedback) {
    val clip = ClipData.newPlainText(null, link)
    clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    haptic.performHapticFeedback(HapticFeedbackType.Confirm)
}

/**
 * The 節點 actions' haptics, played once for the [viewModel] every 節點 page shares, so the app calls this beside it:
 * a latency test and a subscription's update confirm when they end well, and any action's failure but a read rejects.
 * A pick confirms where it is made (under the finger in the picker; when honk switched, from a node's page or a row's
 * menu), a copied link once it is on the clipboard ([copySensitive]); a deletion confirmed on its sheet's yes.
 */
@Composable
internal fun NodesHaptics(viewModel: NodesViewModel) {
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    RvRejectHaptic(ui.failure?.takeIf { it.action != NodesAction.Read })
    // The failure of a test or an update is in place before its row stops showing it running.
    RvActionHaptic(ui.testing) { before, now -> HapticFeedbackType.Confirm.takeIf { before != null && now == null && ui.failure?.action != NodesAction.Test } }
    RvActionHaptic(ui.updating) { before, now ->
        HapticFeedbackType.Confirm.takeIf { (before - now).any { id -> ui.failure.let { it?.action != NodesAction.Update || it.providerId != id } } }
    }
}

@get:StringRes
private val NodesAction.title: Int
    get() = when (this) {
        NodesAction.Select -> R.string.rv_failed_switch_node
        NodesAction.Test -> R.string.rv_failed_test_latency
        NodesAction.Read -> R.string.rv_failed_read_nodes
        NodesAction.Update -> R.string.rv_sub_failed_title
        NodesAction.Remove -> R.string.rv_failed_remove_subscription
        NodesAction.Share -> R.string.rv_failed_copy_link
    }

/** honk's network for a 套用到 row's choice; both while the row is not shown. */
private fun RvApplyTo?.network(): SelectionNetwork = when (this) {
    RvApplyTo.Both, null -> SelectionNetwork.Both
    RvApplyTo.Tcp -> SelectionNetwork.Tcp
    RvApplyTo.Udp -> SelectionNetwork.Udp
}
