package dev.doona.android.feature.policies

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.doona.android.R
import dev.doona.android.app.nativeApi
import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.RvActionHaptic
import dev.doona.android.feature.RvRejectHaptic
import dev.doona.android.feature.rereads
import dev.doona.android.feature.settings.changeBanner
import dev.doona.android.feature.settings.readBanner

/** 新增服務規則 on the app's [nativeApi]. */
@Composable
internal fun ServiceRulesRoute(onBack: () -> Unit) {
    ServiceRulesRoute(viewModel(factory = ServiceRulesViewModel.factory(nativeApi())), onBack)
}

/**
 * 新增服務規則 on a given [viewModel], for a caller (a test) that makes its own. A failed read keeps the page and its
 * services as they stand before a read, under the read's banner with 重試.
 */
@Composable
internal fun ServiceRulesRoute(viewModel: ServiceRulesViewModel, onBack: () -> Unit) {
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(ui.done) { if (ui.done) onBack() }
    RvActionHaptic(ui.done) { _, now -> HapticFeedbackType.Confirm.takeIf { now } }
    RvRejectHaptic(ui.writeFailure)
    // A failed read shows nothing it read before (keeping that is the owner's call), so 加入並套用 has no group and stays off.
    val failure = ui.failure
    RvServiceRulesPage(
        ui.main.takeIf { failure == null },
        if (failure == null) ui.rules else emptyMap(),
        ui.selected,
        onBack,
        viewModel::toggle,
        onApply = viewModel::apply,
        banner = if (failure != null) {
            readBanner(failure, viewModel::load)
        } else {
            ui.writeFailure?.let { changeBanner(stringResource(R.string.rv_config_apply_failed), it, if (it == ErrorCode.Busy || it.rereads) viewModel::load else viewModel::apply) }
        },
    )
}
