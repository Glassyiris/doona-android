package dev.doona.android.feature.traffic

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.doona.android.app.nativeApi
import dev.doona.android.engine.Status
import kotlinx.coroutines.flow.StateFlow

/** The 流量詳情 entry (`TrafficKey`), on 上傳 when [upload]: the ViewModel on honk's native API, its state collected while the page is started. */
@Composable
internal fun TrafficRoute(status: StateFlow<Status>, upload: Boolean, onBack: () -> Unit) {
    val viewModel: TrafficViewModel = viewModel(factory = TrafficViewModel.factory(nativeApi(), status))
    val state by viewModel.ui.collectAsStateWithLifecycle()
    val current by status.collectAsStateWithLifecycle()
    val start = (current as? Status.Running)?.sinceEpochMs
    RvTrafficScreen(if (state.sessionStart == start) state else RvTrafficState(null, null, start, null, null), onRange = viewModel::onRange, onBack = onBack, initialUpload = upload)
}
