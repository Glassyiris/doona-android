package dev.doona.android.feature.settings

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import dev.doona.android.R
import dev.doona.android.designsystem.rv.LocalFrameInsets
import dev.doona.android.designsystem.rv.RvChevron
import dev.doona.android.designsystem.rv.RvLargeTitle
import dev.doona.android.designsystem.rv.RvPageEnd
import dev.doona.android.designsystem.rv.RvRadioRow
import dev.doona.android.designsystem.rv.RvScrollPage
import dev.doona.android.designsystem.rv.RvSettingsColumn
import dev.doona.android.designsystem.rv.RvSettingsRadioCard
import dev.doona.android.designsystem.rv.RvSettingsRow
import dev.doona.android.designsystem.rv.RvSettingsSpace
import dev.doona.android.designsystem.rv.rvRowPress

internal val SUBSCRIPTION_INTERVAL_HOURS = listOf(1, 6, 12, 24)

/**
 * 更新間隔, opened from 設定's 訂閱 card, laid out as the DNS page is: one card of radio rows, each preset of [choices] in
 * hours, then 自訂, which runs [onCustom]. With [onSelect] and [onCustom] null the rows are drawn disabled.
 */
@Composable
internal fun RvIntervalScreen(selected: Int?, choices: List<Int>, onSelect: ((Int) -> Unit)?, onBack: () -> Unit, onCustom: (() -> Unit)?) {
    val insets = LocalFrameInsets.current ?: WindowInsets.systemBars
    val title = stringResource(R.string.rv_settings_update_interval)
    RvScrollPage(title, insets, onBack = onBack, end = RvPageEnd.Inset(RvSettingsSpace.bottom)) { titleBlock ->
        RvLargeTitle(title, titleBlock, insets)
        RvSettingsColumn {
            RvSettingsRadioCard {
                choices.forEach { hours ->
                    RvRadioRow(null, pluralStringResource(R.plurals.rv_interval_hours, hours, hours), hours == selected, enabled = onSelect != null) { onSelect?.invoke(hours) }
                }
                // As DNS's 自訂: no radio, a chevron, since it opens a field rather than choosing.
                val custom = if (onCustom == null) Modifier.semantics { disabled() } else Modifier.rvRowPress(Role.Button, onCustom)
                RvSettingsRow(stringResource(R.string.rv_settings_dns_custom), custom) { RvChevron() }
            }
        }
    }
}

