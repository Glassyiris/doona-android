package dev.doona.android.feature.connections

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvNoticeKind
import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.messageRes
import dev.doona.android.feature.settings.readBanner

/**
 * The 連線 tab (`ConnectionsKey`): [model]'s list, read each time the page starts during [session],
 * and the search kept across a rotation. [onOpen] opens a connection's page by its id; [onTab] switches tabs.
 */
@Composable
internal fun ConnectionsRoute(model: ConnectionsViewModel, session: Long?, onOpen: (String) -> Unit, onTab: (Int) -> Unit) {
    LifecycleStartEffect(model, session) {
        val job = model.watch(session)
        onStopOrDispose { job.cancel() }
    }
    val ui by model.ui.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf<String?>(null) }
    val live = session != null && session == ui.session
    val failed = ui.error?.takeIf { live }?.let { readBanner(it, onRetry = { model.refresh.trySend(Unit) }) }
    val closed = model.closedAll?.takeIf { live }?.let { closedBanner(it) { model.closedAll = null } }
    RvConnectionsPage(
        if (ui.session == session) ui.connections else emptyList(),
        RvConnectionsRoutes(open = onOpen, query = { query = it }, tab = onTab, closeAll = { ids -> session?.let { model.closeAll(it, ids) } }),
        query,
        session != null,
        ui.nowEpochMs,
        loaded = ui.session == session && ui.loaded,
        truncatedTotal = ui.truncatedTotal,
        banner = failed ?: closed,
        closing = live && model.closingAll == session,
    )
}

/** 全部關閉's outcome, until [dismiss]; it says why when some are skipped. */
@Composable
private fun closedBanner(count: CloseAllCount, dismiss: () -> Unit) = RvNotice(
    RvNoticeKind.Info,
    stringResource(R.string.rv_conn_closed_all, count.closed, count.skipped),
    if (count.skipped > 0) stringResource(R.string.rv_conn_closed_all_skipped) else null,
    stringResource(R.string.rv_done),
    dismiss,
)

/**
 * A connection's page (`ConnectionKey`), from the list [model] last read: 關閉連線 closes it and goes back, and a
 * connection no longer in the list (closed, or gone after a read) leaves the page.
 */
@Composable
internal fun ConnectionRoute(model: ConnectionsViewModel, id: String, session: Long?, onBack: () -> Unit, onNewRule: (String) -> Unit) {
    LifecycleStartEffect(model, session, id) {
        val job = model.watch(session)
        onStopOrDispose { job.cancel() }
    }
    val ui by model.ui.collectAsStateWithLifecycle()
    val snapshot = ui.takeIf { it.session == session }
    val notice = snapshot?.let { model.closeNotices[id] }
    val connection = snapshot?.connections?.firstOrNull { it.id == id }
    // A connection past the first 1,000 of a cut list cannot be followed either: the page leaves rather than wait on it.
    if (session == null || notice == CloseResult.Closed || (connection == null && snapshot?.loaded == true)) {
        LaunchedEffect(session, id) { onBack() }
        return
    }
    // Before the list is read the page stands as its skeleton (or says why the list could not be read), and the
    // connection fades in under the same bar once it is.
    RvConnectionDetail(
        connection,
        onBack = onBack,
        closeNotice = closeNotice(notice),
        onClose = if (model.canClose(id)) ({ model.close(session, id) }) else null,
        onNewRule = { connection?.let { onNewRule(rvRuleTarget(it.host)) } },
        nowEpochMs = ui.nowEpochMs,
        banner = snapshot?.error?.let { readBanner(it, onRetry = { model.refresh.trySend(Unit) }) },
    )
}

/** What a connection's page says of its close: nothing before one is asked or once it is done. */
@Composable
private fun closeNotice(notice: CloseResult?): String? = when (notice) {
    CloseResult.Closing -> stringResource(R.string.rv_a11y_busy)
    CloseResult.NotClosable -> stringResource(R.string.rv_conn_not_closable)
    is CloseResult.Failed -> stringResource(if (notice.code == ErrorCode.Busy) R.string.rv_conn_close_unknown else notice.code.messageRes())
    CloseResult.Closed, null -> null
}
