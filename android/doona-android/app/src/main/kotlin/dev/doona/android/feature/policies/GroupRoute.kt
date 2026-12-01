package dev.doona.android.feature.policies

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.doona.android.R
import dev.doona.android.app.nativeApi
import dev.doona.android.designsystem.rv.LocalFrameInsets
import dev.doona.android.designsystem.rv.LocalRvTesting
import dev.doona.android.designsystem.rv.RvGutter
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvNoticeKind
import dev.doona.android.designsystem.rv.RvPageHeader
import dev.doona.android.designsystem.rv.RvScrollPage
import dev.doona.android.feature.RvActionHaptic
import dev.doona.android.feature.messageRes

/**
 * A group's page, pushed over 策略: builds the ViewModel and draws [RvGroupPage] from its state while the screen is
 * started. A group honk no longer has, such as after a subscription update, leaves the page once read; before honk
 * has answered the first read the page draws [seen], the group as 策略's list read it, where a tap chooses nothing and
 * 測試群組 is off; with no [seen] (another way in, or a restored page) it draws the name and 測試群組, off (owner,
 * q-group-cold 2026-11-29). A first read that fails shows its banner with 重試 under the name instead.
 * [onNodeDetail] opens a node's detail (a wiring point: the 節點 lane's page). A member group is a row a tap chooses;
 * its own page opens from 策略's groups card, so this page opens none. [onEdit], when set, is the bar's 編輯: the group
 * editor (owner, q-group-edit-entry 2026-11-26).
 */
@Composable
internal fun GroupRoute(
    groupId: String,
    onBack: () -> Unit,
    onNodeDetail: (String) -> Unit = {},
    onEdit: (() -> Unit)? = null,
    onMissing: () -> Unit = onBack,
    seen: RvGroupContent? = null,
) {
    val viewModel: GroupViewModel = viewModel(factory = GroupViewModel.factory(nativeApi(), groupId, seen))
    GroupRoute(viewModel, groupId, onBack, onNodeDetail, onEdit, onMissing)
}

/** A group's page on a given [viewModel]: the page as [GroupRoute] draws it, for a caller (a test) that makes its own. */
@Composable
internal fun GroupRoute(viewModel: GroupViewModel, groupId: String, onBack: () -> Unit, onNodeDetail: (String) -> Unit = {}, onEdit: (() -> Unit)? = null, onMissing: () -> Unit = onBack) {
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.onResume() }
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    val group = ui.group
    val choice = ui.choice
    val failure = ui.failure
    val seen = viewModel.seen
    val read = group != null && choice != null
    // A pick is felt once honk has switched to it (a Score group picks its own; the switch ticks by itself); a refused action rejects.
    val picked = rememberSaveable { booleanArrayOf(false) }
    RvActionHaptic(choice?.let { it.tcpId to it.udpId }) { _, _ -> HapticFeedbackType.Confirm.takeIf { picked[0] }.also { picked[0] = false } }
    RvActionHaptic(failure?.takeIf { it.action != GroupAction.Read }) { _, now -> now?.let { HapticFeedbackType.Reject.also { picked[0] = false } } }
    val pick = { id: String ->
        picked[0] = !ui.isScore && choice?.let { id == it.tcpId && id == it.udpId } != true
        viewModel.onTap(id)
    }
    val apart = { on: Boolean ->
        picked[0] = false
        viewModel.onApart(on)
    }
    // The group as 策略's list read it, until honk answers: drawn by the same page as the read group, so its rows,
    // sections and scroll carry over and only what the read changed moves.
    val shown = when {
        read -> RvGroupContent(group, ui.subscriptions, choice, ui.apply, ui.isScore, ui.nowEpochMs, ui.score, group.tcpLeaf, group.udpLeaf)
        failure?.action == GroupAction.Read -> null
        ui.loading -> seen
        else -> null
    }
    // Known by its id alone, the group is the page's header and 測試群組, off, on the same page the read fills in.
    val headerOnly = shown == null && failure?.action != GroupAction.Read && ui.loading
    when {
        shown != null || headerOnly -> CompositionLocalProvider(LocalRvTesting provides (if (read) ui.testing else LocalRvTesting.current)) {
            RvGroupPage(
                shown,
                if (read) {
                    RvGroupActions(onBack, pick, onNodeDetail, apart, viewModel::onApply, viewModel::onTest, onEdit)
                } else {
                    RvGroupActions(onBack, tap = null, detail = onNodeDetail, apart = null, apply = null, test = null, edit = onEdit.takeUnless { headerOnly })
                },
                banner = failure?.takeIf { read }?.let { groupBanner(it, viewModel::retry) },
                title = groupId.removePrefix(GROUP_ID_PREFIX),
            )
        }

        failure?.action == GroupAction.Read -> GroupUnread(groupId.removePrefix(GROUP_ID_PREFIX), onBack, groupBanner(failure, viewModel::retry))

        else -> LaunchedEffect(Unit) { onMissing() }
    }
}

/** The page when its first read failed: the name and [banner], which reads again. */
@Composable
private fun GroupUnread(title: String, onBack: () -> Unit, banner: RvNotice) {
    val insets = LocalFrameInsets.current ?: WindowInsets.systemBars
    RvScrollPage(title, insets, onBack = onBack) { titleBlock ->
        RvPageHeader(title, titleBlock, insets)
        RvGutter(banner = banner) {}
    }
}

/** The banner of a failed [failure]: what failed over honk's reason, and 重試 ([onRetry]). */
@Composable
private fun groupBanner(failure: GroupFailure, onRetry: () -> Unit) = RvNotice(
    RvNoticeKind.Error,
    stringResource(failure.action.title),
    stringResource(failure.code.messageRes()),
    stringResource(R.string.rv_retry),
    onRetry,
)

/** What a failed action's banner is titled, as 策略's and the picker's failures are (pv-d M8). */
@get:StringRes
private val GroupAction.title: Int
    get() = when (this) {
        GroupAction.Select, GroupAction.Apart -> R.string.rv_failed_switch_node
        GroupAction.Test -> R.string.rv_failed_test_latency
        GroupAction.Read -> R.string.rv_group_read_failed
    }

private const val GROUP_ID_PREFIX = "g-"
