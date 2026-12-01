package dev.doona.android.feature.policies

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.doona.android.R
import dev.doona.android.app.nativeApi
import dev.doona.android.designsystem.rv.RvDiffAt
import dev.doona.android.feature.RvActionHaptic
import dev.doona.android.feature.RvRejectHaptic
import dev.doona.android.feature.settings.changeBanner
import dev.doona.android.feature.settings.readBanner

/**
 * A rule's page in the app: on [ruleId]'s rule, or a new one when it is null. It leaves ([onBack]) once a write landed;
 * a line of a match the form cannot hold opens its file ([onOpenSource] with the file's path). With [onHold] (新增 on
 * 全部規則) 暫存 hands the new rule to it instead of writing.
 */
@Composable
internal fun RuleEditRoute(ruleId: String?, onBack: () -> Unit, onOpenSource: (String, Int) -> Unit, destination: String? = null, onHold: ((RvRuleDraft) -> Unit)? = null) =
    RuleEditRoute(viewModel(factory = RuleEditViewModel.factory(nativeApi(), ruleId, destination)), ruleId == null, onBack, onOpenSource, onHold)

/** A rule's page on a given [viewModel], a new rule's when [adding], for a caller (a test) that makes its own. */
@Composable
internal fun RuleEditRoute(viewModel: RuleEditViewModel, adding: Boolean, onBack: () -> Unit, onOpenSource: (String, Int) -> Unit = { _, _ -> }, onHold: ((RvRuleDraft) -> Unit)? = null) {
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(ui.done) { if (ui.done) onBack() }
    // 套用 is felt once honk took it (刪除 confirmed on its sheet's yes), 上移 and 下移 once the page stands on the new place.
    val applied = rememberSaveable { booleanArrayOf(false) }
    RvActionHaptic(ui.done) { _, now -> HapticFeedbackType.Confirm.takeIf { now && applied[0] } }
    RvActionHaptic(ui.at?.index) { before, now -> HapticFeedbackType.Confirm.takeIf { before != null && now != null } }
    RvRejectHaptic(ui.writeFailure)
    // One page from the first wait on: the title alone, over a failed first read's banner, until the rule is read.
    val draft = ui.draft
    val failed = ui.writeFailure?.let { changeBanner(stringResource(R.string.rv_config_apply_failed), it, viewModel::retryWrite) }
    RvRuleEditPage(
        draft,
        viewModel::change,
        onBack = onBack,
        onApply = {
            applied[0] = onHold == null
            if (onHold == null) viewModel.apply() else draft?.let(onHold)
        },
        onDelete = {
            applied[0] = false
            viewModel.delete()
        },
        targets = ui.targets,
        native = ui.at,
        adding = adding,
        holds = onHold != null,
        onMove = viewModel::move,
        onOpenSource = { at: RvDiffAt -> ui.at?.statement?.source?.let { onOpenSource(it, at.line) } },
        banner = failed ?: ui.readFailure?.let { readBanner(it, viewModel::retry) },
    )
}
