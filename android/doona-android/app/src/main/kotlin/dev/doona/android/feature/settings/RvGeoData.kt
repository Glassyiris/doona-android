package dev.doona.android.feature.settings

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RV_NO_VALUE
import dev.doona.android.designsystem.rv.RvBusy
import dev.doona.android.designsystem.rv.RvFadeThrough
import dev.doona.android.designsystem.rv.RvSecondaryButton
import dev.doona.android.designsystem.rv.RvSettingsRow
import dev.doona.android.designsystem.rv.RvSize
import dev.doona.android.designsystem.rv.rememberRvFormat
import dev.doona.android.designsystem.rv.rvConfigLine
import dev.doona.android.designsystem.rv.rvRowPress
import dev.doona.android.feature.model.RvGeoData
import dev.doona.android.feature.model.RvGeoUpdate

/**
 * 設定's GeoIP/GeoSite row in 進階: the data's date as its second line, with where an update stands after it, and 更新
 * at its end, the library's in-card action sized to its label and centred on the row (as every in-row action,
 * [RvSettingsRow]). While it runs, the busy bar takes the action's place, fading through it. A failure stays on the
 * row (M8: the page shows it in place, no dialog or toast): 無法更新 in the error hue with why honk says it failed, and
 * the action says 重試. Before the VPN is up, the action is the library's disabled pill
 * and the line says 未連線, so the update waits for the connection; after a failure it says both, 無法更新，未連線, so
 * a disabled 重試 always shows why. With [onOpen] the whole row opens the page of the data (the button keeps its own tap);
 * the page repeats the row as its first, under its own [title] and with no [icon]. With no [canUpdate] (honk takes no
 * update request) the row has no action.
 */
@Composable
internal fun RvGeoDataRow(
    data: RvGeoData,
    onUpdate: () -> Unit,
    onOpen: (() -> Unit)? = null,
    title: String = stringResource(R.string.rv_settings_geodata),
    @DrawableRes icon: Int? = R.drawable.rv_sym_directions,
    canUpdate: Boolean = true,
) {
    val failed = data.update == RvGeoUpdate.Failed
    val format = rememberRvFormat()
    val date = data.date?.let(format::date) ?: RV_NO_VALUE
    // Each part whole, so a line that wraps at a large font size breaks after the dot, never inside 已是最新.
    // Without the VPN, 未連線 is why; with it, honk's own error, in words where doona knows the code.
    val why = data.reason?.takeIf { failed && data.connected }?.let { code -> geoReason(code)?.let { stringResource(it) } ?: code }
    val line = rvConfigLine(listOf(date) + geoState(data).map { stringResource(it) } + listOfNotNull(why))
    val action: @Composable () -> Unit = {
        RvFadeThrough(data.update == RvGeoUpdate.Updating, "busy") { updating ->
            if (updating) {
                RvBusy(Modifier.width(RvSize.busy))
            } else {
                val label = stringResource(if (failed) R.string.rv_retry else R.string.rv_menu_update)
                // As wide as its label rather than the row.
                RvSecondaryButton(label, onUpdate, Modifier.width(IntrinsicSize.Max), enabled = data.connected)
            }
        }
    }
    val press = onOpen?.let { Modifier.rvRowPress(Role.Button, it) } ?: Modifier
    RvSettingsRow(title, press, icon = icon, subtitle = line, error = failed, action = action.takeIf { canUpdate })
}

/**
 * What follows the date on the row's second line: the update's outcome, else 未連線 while the update waits, else
 * nothing. A failure keeps 未連線 after it, as 重試 is disabled until the VPN is up.
 */
private fun geoState(data: RvGeoData): List<Int> {
    val waiting = R.string.status_stopped.takeIf { !data.connected }
    return when (data.update) {
        RvGeoUpdate.Updating -> listOf(R.string.rv_geodata_updating)
        RvGeoUpdate.Failed -> listOfNotNull(R.string.rv_geodata_failed, waiting)
        RvGeoUpdate.Updated -> listOf(waiting ?: R.string.rv_geodata_updated)
        RvGeoUpdate.Latest -> listOf(waiting ?: R.string.rv_update_latest)
        RvGeoUpdate.Idle -> listOfNotNull(waiting)
    }
}

/** honk's geodata error codes in doona's words; null for one it does not know. The page's last error says it the same way. */
internal fun geoReason(code: String): Int? = when (code) {
    "download_failed" -> R.string.rv_geodata_reason_download
    "checksum_mismatch", "checksum_unavailable" -> R.string.rv_geodata_reason_checksum
    "group_unavailable" -> R.string.rv_geodata_reason_group
    else -> null
}
