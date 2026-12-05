package dev.doona.android.feature.subscriptions

import android.content.ClipboardManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.doona.android.R
import dev.doona.android.app.localNetwork
import dev.doona.android.app.nativeApi
import dev.doona.android.designsystem.rv.LocalRvUpdating
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvNoticeKind
import dev.doona.android.feature.RvActionHaptic
import dev.doona.android.feature.RvRejectHaptic
import dev.doona.android.feature.nodes.copySensitive
import dev.doona.android.feature.nodes.shareReason
import dev.doona.android.feature.nodes.ui.LocalRvRowActions
import dev.doona.android.feature.nodes.ui.RvRowActions
import dev.doona.android.feature.rvAnswerHaptic
import dev.doona.android.feature.rvAnswered
import dev.doona.android.feature.settings.changeBanner
import kotlinx.coroutines.flow.Flow

/**
 * 訂閱: the subscriptions, which open their page ([onOpen], also the menu's 編輯) and lead to 新增訂閱 ([onAdd]); under
 * them the 組態內 card, whose nodes open their page ([onOpenNode]) and whose 新增節點 opens its sheet. After an add the
 * banner's 查看策略群組 runs [onViewGroups]. End dates count from [clock]. The subscriptions are honk's, read through the
 * app's [nativeApi] unless a caller (a test) gives its own [viewModel]; so are the 組態內 card's nodes, unless it gives
 * its own [nodes].
 */
@Composable
internal fun SubscriptionsRoute(
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    onAdd: () -> Unit,
    onOpenNode: (String) -> Unit = {},
    onViewGroups: () -> Unit = {},
    clock: () -> Long = System::currentTimeMillis,
    viewModel: SubscriptionsViewModel = localNetwork().let { net -> nativeApi().let { api -> viewModel(factory = viewModelFactory { initializer { SubscriptionsViewModel(api, clock, localNetwork = net) } }) } },
    nodes: AddNodeViewModel = nativeApi().let { api ->
        val clipboard = LocalContext.current.applicationContext.getSystemService(ClipboardManager::class.java)
        viewModel(factory = viewModelFactory { initializer { AddNodeViewModel(api, AndroidClipboardLinks(clipboard)) } })
    },
    openNodeSheet: Boolean = false,
    onSheetOpened: () -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val inline by nodes.uiState.collectAsStateWithLifecycle()
    if (openNodeSheet) {
        LaunchedEffect(nodes) {
            nodes.open()
            onSheetOpened()
        }
    }
    LifecycleResumeEffect(viewModel, nodes) {
        viewModel.load()
        nodes.load()
        onPauseOrDispose {}
    }
    val answered = rvAnswerHaptic()
    val actions = remember(viewModel, nodes, onBack, onOpen, onAdd, answered) {
        // Anything else asked of the page puts the last add's banner away.
        RvSubsActions(
            back = onBack,
            open = onOpen,
            add = onAdd,
            update = {
                nodes.dismissAdded()
                viewModel.update(it, answered)
            },
            updateAll = {
                nodes.dismissAdded()
                viewModel.updateAll(answered)
            },
            delete = {
                nodes.dismissAdded()
                viewModel.delete(it)
            },
            confirmDelete = viewModel::confirmDelete,
        )
    }
    val inlineActions = remember(nodes, onOpenNode, onViewGroups) {
        RvInlineActions(nodes::open, nodes::close, nodes::edit, nodes::paste, nodes::add, onOpenNode, nodes::delete, nodes::confirmDelete, onViewGroups, nodes::pick, nodes::loadGroups, nodes::tab, nodes::nameChain, nodes::hop)
    }
    // A delete, a node's deletion and an add confirmed on their sheets' yes; each is felt again only when it fails.
    RvRejectHaptic(state.page.deleteFailed)
    RvRejectHaptic(inline.deleteFailed)
    RvRejectHaptic(inline.copyFailed)
    RvRejectHaptic(inline.added?.failed)
    RvActionHaptic(inline.sheet) { before, now -> HapticFeedbackType.Reject.takeIf { before?.adding == true && now?.adding == false } }
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val put: (String) -> Unit = { context.copySensitive(it, haptic) }
    val readError = state.readError ?: inline.readError
    val banner = readError?.let { changeBanner(stringResource(if (state.readError != null) R.string.rv_sub_failed_read else R.string.rv_failed_read_nodes), it, if (state.readError != null) viewModel::load else nodes::load) }
        ?: inline.deleteFailed?.let { rvNodeDeleteFailedBanner(it, { nodes.confirmDelete(it.id) }, onViewGroups) }
        ?: inline.copyFailed?.let { RvNotice(RvNoticeKind.Error, stringResource(R.string.rv_failed_copy_link), stringResource(shareReason(it)), stringResource(R.string.rv_retry), { nodes.retryCopy(put) }) }
        ?: inline.added?.let { rvAddedBanner(it, if (it.unconfirmed.isEmpty()) onViewGroups else nodes::confirmGroups) }
    val rowActions = remember(nodes, inline.canManage, context, haptic) {
        RvRowActions(deleteNode = nodes::delete.takeIf { inline.canManage }, copyLink = { id -> nodes.copyLink(id, put) })
    }
    CompositionLocalProvider(LocalRvUpdating provides state.updating, LocalRvRowActions provides rowActions) {
        RvSubsPage(state.page, actions, loading = readError == null && (state.loading || inline.loading), extra = { RvInlineCard(inline.nodes, inlineActions) }, extraKeepsPage = readError != null || inline.nodes.isNotEmpty(), extraShown = inline.nodes.isNotEmpty(), banner = banner, addNode = inlineActions.add, removable = true)
        RvAddNodeSheet(inline.sheet, inlineActions, inline.readError?.let { changeBanner(stringResource(R.string.rv_failed_read_nodes), it, nodes::load) }, inline.hopNodes)
        RvNodeDeleteSheet(inline.nodes.firstOrNull { it.id == inline.deletingId }, inlineActions)
    }
}

/**
 * 新增訂閱 over [imports], the app's import in flight; 完成 and back run [onBack]. The clipboard is asked whether it may
 * hold a link each time the page comes to the front. [lanAsking] is whether the local network prompt is up: an import
 * waiting on it leaves the form as it is under the prompt. The import adds to honk; the page counts the new
 * subscription's nodes through the app's [nativeApi] unless a caller (a test) gives its own [viewModel].
 */
@Composable
internal fun SubAddRoute(
    imports: SubscriptionImports,
    lanAsking: Flow<Boolean>,
    onBack: () -> Unit,
    viewModel: SubAddViewModel = nativeApi().let { api ->
        val clipboard = LocalContext.current.applicationContext.getSystemService(ClipboardManager::class.java)
        viewModel(factory = viewModelFactory { initializer { SubAddViewModel(api, imports, AndroidClipboardLinks(clipboard), lanAsking) } })
    },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val protocols by viewModel.protocols.collectAsStateWithLifecycle()
    LifecycleResumeEffect(viewModel) {
        viewModel.refreshClipboard()
        onPauseOrDispose {}
    }
    // The import is felt when it ends: a confirm when the subscription came in, a reject when it failed.
    RvActionHaptic(state.phase) { before, now -> rvAnswered(before is RvAddPhase.Importing && now !is RvAddPhase.Importing && now !is RvAddPhase.Editing, now is RvAddPhase.Failed) }
    RvSubAdd(state, viewModel::edit, viewModel::paste, viewModel::import, onBack, protocols)
}

/**
 * Subscription [id]'s page; it leaves ([onBack]) once the subscription is gone, deleted here or elsewhere.
 */
@Composable
internal fun SubDetailRoute(
    id: String,
    onBack: () -> Unit,
    viewModel: SubDetailViewModel = localNetwork().let { net -> nativeApi().let { api -> viewModel(factory = viewModelFactory { initializer { SubDetailViewModel(api, id, localNetwork = net) } }) } },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    if (state.gone) LaunchedEffect(Unit) { onBack() }
    val failure = state.readError?.let { changeBanner(stringResource(R.string.rv_sub_failed_read), it, viewModel::retryRead) }
    // 更新 is felt when honk took it; the sheets' saves and the delete confirmed on their yes. Any refusal rejects.
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val update = remember(viewModel, haptic) { { viewModel.update { haptic.performHapticFeedback(HapticFeedbackType.Confirm) } } }
    RvRejectHaptic(state.sheet.failed)
    RvRejectHaptic(state.sheet.renameFailed)
    RvSubDetail(
        state.sub,
        state.sheet,
        viewModel::change,
        onBack,
        update,
        viewModel::setUserAgent,
        viewModel::setInterval.takeIf { state.editable },
        viewModel::rename,
        viewModel::delete,
        failure,
        state.updating,
        state.cleared,
        onCopyLink = { viewModel.copyLink { context.copySensitive(it, haptic) } },
        route = state.route,
        routeGroups = state.routeGroups,
        onRoute = viewModel::setRoute.takeIf { state.routeEditable },
    )
}
