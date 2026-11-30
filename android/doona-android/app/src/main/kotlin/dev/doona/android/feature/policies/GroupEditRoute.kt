package dev.doona.android.feature.policies

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.doona.android.R
import dev.doona.android.app.nativeApi
import dev.doona.android.feature.settings.RvSettingsLoading
import dev.doona.android.feature.settings.changeBanner
import dev.doona.android.feature.settings.readBanner

/**
 * The group editor in the app, on honk's group [groupId]: it leaves ([onDone] with the group's id, new after a rename)
 * once honk took the change; 名稱 and 成員 change in place where honk takes them, else open the file that writes them
 * ([onOpenSource] with its path); 預設, 全部不可用時 and 出口節點 open their picker in place.
 */
@Composable
internal fun GroupEditRoute(groupId: String, onBack: () -> Unit, onDone: (String) -> Unit, onOpenSource: (String) -> Unit) {
    val viewModel: GroupEditViewModel = viewModel(factory = GroupEditViewModel.factory(nativeApi(), groupId))
    GroupEditRoute(viewModel, onBack, onOpenSource, onDone)
}

/** The group editor on a given [viewModel], for a caller (a test) that makes its own. */
@Composable
internal fun GroupEditRoute(
    viewModel: GroupEditViewModel,
    onBack: () -> Unit,
    onOpenSource: (String) -> Unit = {},
    onDone: (String) -> Unit = { onBack() },
) {
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    var picking by rememberSaveable { mutableStateOf<RvGroupOption?>(null) }
    LaunchedEffect(ui.done) { ui.done?.let(onDone) }
    val title = stringResource(R.string.rv_group_edit_title)
    val read = ui.read
    val draft = ui.draft
    if (read == null || draft == null) {
        return ui.readFailure?.let { RvRuleFormFailed(title, readBanner(it, viewModel::retry), onBack) } ?: RvSettingsLoading()
    }
    val known = (ui.members + ui.available).associateBy { it.id }
    val members = draft.config.memberIds.mapNotNull(known::get)
    val option = picking
    if (option != null) {
        BackHandler { picking = null }
        val exits = ui.available.filterNot { it.group }
        val exit = option == RvGroupOption.Exit
        return RvGroupOptionPage(option, if (exit) exits else members, draft, viewModel::change, onBack = { picking = null }, outbounds = if (exit) exits.map { it.name } else ui.outbounds)
    }
    val name = draft.name.trim()
    RvGroupEditPage(
        draft.name,
        members,
        read,
        draft,
        viewModel::change,
        onBack = onBack,
        onApply = viewModel::apply,
        onOpenSource = { ui.source?.let(onOpenSource) },
        onPick = { picking = it },
        banner = ui.writeFailure?.let { changeBanner(stringResource(R.string.rv_config_apply_failed), it, viewModel::retryWrite) } ?: ui.readFailure?.let { readBanner(it, viewModel::retry) },
        onName = { it: String -> viewModel.change(draft.copy(name = it)) }.takeIf { read.writes("name") },
        nameError = if (name != read.name && ui.available.any { it.group && it.name == name }) stringResource(R.string.rv_group_name_taken) else null,
        available = ui.available,
        onMembers = { ids: List<String> ->
            viewModel.change(draft.copy(config = draft.config.copy(memberIds = ids, defaultMemberId = draft.config.defaultMemberId?.takeIf { it in ids })))
        }.takeIf { read.writes("member_ids") },
    )
}
