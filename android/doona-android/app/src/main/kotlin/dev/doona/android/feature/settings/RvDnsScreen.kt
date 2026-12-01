package dev.doona.android.feature.settings

import android.content.res.Configuration
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.doona.android.R
import dev.doona.android.designsystem.rv.LocalFrameInsets
import dev.doona.android.designsystem.rv.RvBannerSlot
import dev.doona.android.designsystem.rv.RvChevron
import dev.doona.android.designsystem.rv.RvFootnote
import dev.doona.android.designsystem.rv.RvInputContent
import dev.doona.android.designsystem.rv.RvInputSheet
import dev.doona.android.designsystem.rv.RvLargeTitle
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvPageEnd
import dev.doona.android.designsystem.rv.RvRadioRow
import dev.doona.android.designsystem.rv.RvScrollPage
import dev.doona.android.designsystem.rv.RvSettingsCard
import dev.doona.android.designsystem.rv.RvSettingsColumn
import dev.doona.android.designsystem.rv.RvSettingsNavRow
import dev.doona.android.designsystem.rv.RvSettingsRow
import dev.doona.android.designsystem.rv.RvSettingsSection
import dev.doona.android.designsystem.rv.RvSettingsSpace
import dev.doona.android.designsystem.rv.RvSkeletonFade
import dev.doona.android.designsystem.rv.RvSpace
import dev.doona.android.designsystem.rv.RvTheme
import dev.doona.android.designsystem.rv.rvRowPress
import dev.doona.android.designsystem.rv.rvSystemScheme
import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.RvRejectHaptic
import dev.doona.android.feature.messageRes
import dev.doona.android.feature.model.RvDnsUpstream
import dev.doona.android.honk.NativeApi

/**
 * The page 進階 → DNS opens, in 主題's language: the large title, then one titled card of servers, each its name over
 * its address with a radio, and 自訂 last, which opens [RvDnsCustomSheet]; a footer says the query goes out through the
 * main node (rule-mode decision 10). A [selected] null (servers no preset names) leaves every radio empty. Under 設定檔,
 * DNS 規則 opens the config's DNS lists ([onRules]) and DNS 伺服器 the servers it declares ([onServers]; owner 2026-11-26
 * 13:53, q-dns-servers: the servers page sits beside DNS rules). While honk has not answered yet ([loading]) the title
 * stands alone, and the cards fade in under it once it has.
 */
@Composable
internal fun RvDnsScreen(
    selected: RvDnsUpstream?,
    onSelect: (RvDnsUpstream) -> Unit,
    onBack: () -> Unit,
    onCustom: () -> Unit,
    onServers: () -> Unit,
    onRules: () -> Unit = {},
    banner: RvNotice? = null,
    loading: Boolean = false,
) {
    val insets = LocalFrameInsets.current ?: WindowInsets.systemBars
    val title = stringResource(R.string.rv_settings_dns)
    RvScrollPage(title, insets, onBack = onBack, end = RvPageEnd.Inset(RvSettingsSpace.bottom)) { titleBlock ->
        RvLargeTitle(title, titleBlock, insets)
        RvBannerSlot(banner)
        RvSkeletonFade(loading, {}) { DnsCards(selected, onSelect, onCustom, onServers, onRules) }
    }
}

/** The servers' card under its title, the footer, and 設定檔's card. */
@Composable
private fun DnsCards(selected: RvDnsUpstream?, onSelect: (RvDnsUpstream) -> Unit, onCustom: () -> Unit, onServers: () -> Unit, onRules: () -> Unit) {
    RvSettingsColumn {
        // The first section sits on the header's gap, as 主題's does.
        RvSettingsSection(stringResource(R.string.rv_settings_dns_server), first = true)
        RvSettingsCard {
            RvDnsUpstream.entries.forEach { RvRadioRow(null, stringResource(it.label), it == selected, it.address, subtitleKeepWords = false, onSelect = { onSelect(it) }) }
            // No glyph, so its text lines up with the servers above it.
            RvSettingsRow(stringResource(R.string.rv_settings_dns_custom), Modifier.rvRowPress(Role.Button, onCustom), subtitle = stringResource(R.string.rv_settings_dns_custom_sub)) {
                RvChevron()
            }
        }
        RvFootnote(stringResource(R.string.rv_settings_dns_footer))
        RvSettingsSection(stringResource(R.string.rv_config_title))
        RvSettingsCard {
            RvSettingsNavRow(stringResource(R.string.rv_dns_rules_title), R.drawable.rv_sym_rule, onRules)
            RvSettingsNavRow(stringResource(R.string.rv_config_dns_servers), R.drawable.rv_sym_dns, onServers)
        }
    }
}

/** DNS in the app: honk's server, a tap on a preset saves it, 自訂 opens the sheet that saves a typed one. */
@Composable
internal fun DnsRoute(api: NativeApi, onBack: () -> Unit, onServers: () -> Unit, onRules: () -> Unit) {
    val viewModel: DnsViewModel = viewModel(factory = DnsViewModel.factory(api))
    // One page from the first wait on: the title alone until honk answers, then the cards fade in under it.
    val state = viewModel.uiState.collectAsStateWithLifecycle().value
    // A preset ticked as its row was picked; 自訂's 儲存 confirmed on the tap. Either felt again only when honk refuses.
    RvRejectHaptic(state?.presetFailure)
    RvRejectHaptic(state?.customError)
    val banner = state?.presetFailure?.let { (choice, code) -> changeBanner(stringResource(R.string.rv_perapp_save_failed), code) { viewModel.select(choice) } }
    RvDnsScreen(rvDnsUpstream(state?.servers?.firstOrNull()), viewModel::select, onBack, onCustom = viewModel::openCustom, onServers = onServers, onRules = onRules, banner = banner, loading = state == null)
    if (state != null) RvDnsCustomSheet(state, viewModel::editCustom, viewModel::saveCustom, viewModel::dismissCustom)
}

/**
 * 自訂: a sheet titled by what it sets, one field for one server address (honk names one upstream), with a preset's as
 * its placeholder, and 儲存 and 取消. A save the core refuses keeps the sheet open with why under the field.
 */
@Composable
internal fun RvDnsCustomSheet(state: DnsUiState, onText: (String) -> Unit, onSave: () -> Unit, onDismiss: () -> Unit) {
    val (title, hint, error) = customWords(state)
    RvInputSheet(state.customOpen, title, state.customText, onText, onSave, onDismiss, PLACEHOLDER, hint, error, KeyboardType.Uri)
}

/** What [RvDnsCustomSheet] shows in its card. */
@Composable
internal fun ColumnScope.RvDnsCustomContent(state: DnsUiState, onText: (String) -> Unit, onSave: () -> Unit, onDismiss: () -> Unit) {
    val (title, hint, error) = customWords(state)
    RvInputContent(title, state.customText, onText, onSave, onDismiss, PLACEHOLDER, hint, error, KeyboardType.Uri)
}

/** 自訂's title, hint and, once a save failed, why. */
@Composable
private fun customWords(state: DnsUiState): Triple<String, String, String?> = Triple(
    stringResource(R.string.rv_settings_dns_custom_title),
    stringResource(R.string.rv_settings_dns_custom_hint),
    state.customError?.let { stringResource(if (it == ErrorCode.InvalidArgument) R.string.rv_settings_dns_custom_invalid else it.messageRes()) },
)

/** 自訂's placeholder: a preset's address, the form the field takes. */
private val PLACEHOLDER = RvDnsUpstream.Cloudflare.address

@Preview(name = "Light", locale = "zh-rTW", widthDp = 412, heightDp = 915)
@Preview(name = "Dark", locale = "zh-rTW", widthDp = 412, heightDp = 915, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun RvDnsScreenPreview() {
    val dark = isSystemInDarkTheme()
    var selected by remember { mutableStateOf(RvDnsUpstream.Cloudflare) }
    RvTheme(rvSystemScheme(dark), dark) { RvDnsScreen(selected, { selected = it }, onBack = {}, onCustom = {}, onServers = {}) }
}
