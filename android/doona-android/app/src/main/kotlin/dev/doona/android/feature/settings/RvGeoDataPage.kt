package dev.doona.android.feature.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RV_NO_VALUE
import dev.doona.android.designsystem.rv.RvBanner
import dev.doona.android.designsystem.rv.RvBannerSlot
import dev.doona.android.designsystem.rv.RvButtonPair
import dev.doona.android.designsystem.rv.RvConfirmSheet
import dev.doona.android.designsystem.rv.RvFieldStack
import dev.doona.android.designsystem.rv.RvFootnote
import dev.doona.android.designsystem.rv.RvFormat
import dev.doona.android.designsystem.rv.RvItems
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvNoticeKind
import dev.doona.android.designsystem.rv.RvRowRemove
import dev.doona.android.designsystem.rv.RvSettingsAddRow
import dev.doona.android.designsystem.rv.RvSettingsCard
import dev.doona.android.designsystem.rv.RvSettingsColumn
import dev.doona.android.designsystem.rv.RvSettingsPage
import dev.doona.android.designsystem.rv.RvSettingsRow
import dev.doona.android.designsystem.rv.RvSettingsSection
import dev.doona.android.designsystem.rv.RvSkeletonCard
import dev.doona.android.designsystem.rv.RvSkeletonFade
import dev.doona.android.designsystem.rv.RvSkeletonRow
import dev.doona.android.designsystem.rv.RvSpace
import dev.doona.android.designsystem.rv.RvTextField
import dev.doona.android.designsystem.rv.rememberRvFormat
import dev.doona.android.designsystem.rv.rememberRvLast
import dev.doona.android.designsystem.rv.rvDoneInput
import dev.doona.android.feature.messageRes
import dev.doona.android.feature.model.RvGeoData
import dev.doona.android.feature.model.RvGeoDetails
import dev.doona.android.feature.model.RvGeoFile
import dev.doona.android.feature.model.RvGeoKind
import dev.doona.android.feature.model.RvGeoOrigin
import dev.doona.android.feature.model.RvGeoRoute
import dev.doona.android.feature.model.RvGeoSources
import dev.doona.android.feature.model.RvGeoUpdate
import dev.doona.android.feature.readMessageRes
import dev.doona.android.feature.rereads

/** What the page's controls do: the add sheet, the draft's edits, the save and the reset, the update and the read again. */
internal class GeoDataActions(
    val onAdding: (GeoAdding?) -> Unit,
    val onAdd: () -> Unit,
    val onRemove: (RvGeoKind, String) -> Unit,
    val onSave: () -> Unit,
    val onReset: () -> Unit,
    val onUpdate: () -> Unit,
    val onRetry: () -> Unit,
)

/**
 * GeoIP/GeoSite, titled as 設定's row and opened by it: the row's data and update ([RvGeoDataRow], so 更新, 重試, the
 * busy bar and 未連線 are the row's), when honk last checked, last updated and why its last attempt failed; then, for
 * GeoIP and GeoSite each, the loaded file (its date, size, checksum, the address it is configured from and the one it
 * came from) and its 下載來源, the addresses in the order honk tries them, with 新增下載位址 and a remove control on each
 * (an address is its host over its path); once, above both lists, where the addresses come from; the download route,
 * read-only; and 儲存 over 恢復預設 and what it resets. Editing a list changes a draft, which 儲存 sends in one request, the
 * lists that changed only, and waits for a change and for no empty list; nothing is edited while it is sent. The saved
 * addresses take effect at the next update, which the notice after a save offers (立即更新, or, before the VPN is up or
 * where honk takes no update, says only that). A refusal stays a banner with honk's words. A read that failed stays on
 * the page with 重試. Before the first read the title stands over a card of skeleton rows, or over the read's failure alone.
 */
@Composable
internal fun RvGeoDataScreen(state: GeoDataUiState, actions: GeoDataActions, onBack: () -> Unit) {
    val title = stringResource(R.string.rv_settings_geodata)
    val banner = geoDataBanner(state, actions)
    RvSettingsPage(title, onBack) {
        RvBannerSlot(banner)
        RvSettingsColumn {
            RvSkeletonFade(state.details == null && banner == null, { RvSkeletonCard(description = title) { repeat(SKELETON_ROWS) { RvSkeletonRow(it) } } }) {
                state.details?.let { Body(state, it, actions) }
            }
        }
    }
    AddUrlSheet(state, actions)
}

@Composable
private fun Body(state: GeoDataUiState, details: RvGeoDetails, actions: GeoDataActions) {
    val format = rememberRvFormat()
    val sources = state.sources
    val draft = state.draft
    // Under the read banner the lists may not be honk's: nothing is edited or sent until a read lands.
    val editable = state.readFailure == null
    Column(Modifier.fillMaxWidth()) {
        StatusCard(state, details, format, actions.onUpdate)
        if (state.readFailure != null) RvBanner(readBanner(state.readFailure, actions.onRetry, enabled = !state.reading), Modifier.padding(top = RvSpace.cardGap))
        if (sources != null) RvFootnote(stringResource(R.string.rv_geodata_origin, stringResource(sources.origin.label())))
        RvGeoKind.entries.forEach { kind ->
            details.files.firstOrNull { it.kind == kind }?.let { FileCard(kind, it, format) }
            if (editable && sources != null && draft != null) SourcesCard(kind, draft, state.writing, actions)
        }
        if (sources != null) {
            sources.route?.let { RouteCard(it, sources.group) }
            if (editable) SaveActions(state, sources, actions)
        }
    }
}

/** The data's row with its update, then the last check, the last update and, when the last attempt failed, why. */
@Composable
private fun StatusCard(state: GeoDataUiState, details: RvGeoDetails, format: RvFormat, onUpdate: () -> Unit) {
    // An update that runs is shown whoever asked for it, so no press after a save asks for a second one.
    val update = if (details.updating) RvGeoUpdate.Updating else state.update
    val data = RvGeoData(details.files.mapNotNull { it.date }.maxByOrNull { it.toEpochDay() }, update, state.connected)
    RvSettingsCard {
        RvGeoDataRow(data, onUpdate, title = stringResource(R.string.rv_geodata_latest), icon = null, canUpdate = details.canUpdate)
        RvSettingsRow(stringResource(R.string.rv_geodata_checked), subtitle = details.checkedAt?.let { stamp(format, it) } ?: RV_NO_VALUE)
        RvSettingsRow(stringResource(R.string.rv_geodata_updated_at), subtitle = details.updatedAt?.let { stamp(format, it) } ?: RV_NO_VALUE)
        details.error?.let { code ->
            RvSettingsRow(stringResource(R.string.rv_geodata_last_error), subtitle = geoReason(code)?.let { stringResource(it) } ?: code, subtitleKeepWords = false, error = true)
        }
    }
}

/** A moment as the page writes it: the locale's short date, then the time in the device's hour format. */
private fun stamp(format: RvFormat, epochMs: Long): String = "${format.date(epochMs)} ${format.time(epochMs)}"

/**
 * One loaded file's facts; a value honk does not give is the no-value mark, and the downloaded-from row comes only for a
 * file honk downloaded. An address is the row's value, cut at the row's three lines (LAYOUT-RULES R14).
 */
@Composable
private fun FileCard(kind: RvGeoKind, file: RvGeoFile, format: RvFormat) {
    RvSettingsSection(stringResource(kind.label()))
    RvSettingsCard {
        RvSettingsRow(stringResource(R.string.rv_geodata_file_date), subtitle = file.date?.let { format.date(it) } ?: RV_NO_VALUE)
        RvSettingsRow(stringResource(R.string.rv_geodata_file_size), subtitle = file.size?.let { format.bytes(it).toString() } ?: RV_NO_VALUE)
        RvSettingsRow(stringResource(R.string.rv_geodata_file_checksum), subtitle = verified(file.verified))
        RvSettingsRow(stringResource(R.string.rv_geodata_file_source), subtitle = file.source ?: RV_NO_VALUE, subtitleKeepWords = false)
        file.fetched?.let { RvSettingsRow(stringResource(R.string.rv_geodata_file_fetched), subtitle = it, subtitleKeepWords = false) }
    }
}

@Composable
private fun verified(verified: Boolean?): String = when (verified) {
    true -> stringResource(R.string.rv_geodata_checksum_ok)
    false -> stringResource(R.string.rv_geodata_checksum_no)
    null -> RV_NO_VALUE
}

/**
 * [kind]'s 下載來源: the draft's addresses in fallback order, each as its host over its path and query (R14: a title of
 * one line, a subtitle of three), a remove control on each, and 新增下載位址 ending the card. While a save is in flight
 * ([writing]) nothing is added or removed. A list with no address says one is needed, as honk takes none.
 */
@Composable
private fun SourcesCard(kind: RvGeoKind, draft: GeoLists, writing: Boolean, actions: GeoDataActions) {
    val urls = draft.of(kind)
    RvSettingsSection(stringResource(R.string.rv_geodata_sources, stringResource(kind.label())))
    RvSettingsCard {
        RvItems(urls, { it }) { url ->
            val (host, path) = geoUrlParts(url)
            val remove = RvRowRemove(if (writing) null else ({ actions.onRemove(kind, url) }))
            RvSettingsRow(host, titleKeepWords = false, titleLines = 1, subtitle = path, subtitleKeepWords = false, remove = remove, removeLabel = stringResource(R.string.rv_list_remove, url))
        }
        RvSettingsAddRow(stringResource(R.string.rv_geodata_url_add), { actions.onAdding(GeoAdding(kind, "")) }, disc = false, enabled = !writing)
    }
    if (urls.isEmpty()) RvFootnote(stringResource(R.string.rv_geodata_url_empty))
}

/** An address as the two lines of its row: the host with its port (with `http://` when it is not HTTPS), and under it the path and query (null when it has none). */
private fun geoUrlParts(url: String): Pair<String, String?> {
    val rest = url.substringAfter("://")
    val cut = rest.indexOfFirst { it == '/' || it == '?' }
    val host = (if (cut < 0) rest else rest.take(cut)).let { if (url.startsWith("http://", ignoreCase = true)) "http://$it" else it }
    return host to (if (cut < 0) null else rest.drop(cut))
}

/** How downloads leave the phone, read-only: the route, and for a group the group's id. */
@Composable
private fun RouteCard(route: RvGeoRoute, group: String?) {
    RvSettingsSection(stringResource(R.string.rv_geodata_route))
    RvSettingsCard {
        RvSettingsRow(stringResource(route.label()), subtitle = group?.takeIf { route == RvGeoRoute.Group }, subtitleKeepWords = false)
    }
}

/**
 * 儲存 over 恢復預設, with what 恢復預設 resets under it, then what a save tells: the new addresses are used at the next
 * update, with 立即更新 once the VPN runs and honk takes an update (not while one runs), and without it before. 儲存 waits
 * for a change and for every list to hold an address; 恢復預設 for addresses that are not honk's built-in ones; both wait
 * for a save in flight.
 */
@Composable
private fun SaveActions(state: GeoDataUiState, sources: RvGeoSources, actions: GeoDataActions) {
    if (state.saved) {
        if (state.connected && state.details?.canUpdate != false) {
            val notice = RvNotice(
                RvNoticeKind.Info,
                stringResource(R.string.rv_geodata_saved_title),
                stringResource(R.string.rv_geodata_saved_reason),
                stringResource(R.string.rv_geodata_update_now),
                actions.onUpdate,
                actionEnabled = !state.updating,
            )
            RvBanner(notice, Modifier.padding(top = RvSpace.cardGap))
        } else {
            RvFootnote(stringResource(R.string.rv_geodata_saved_reason))
        }
    }
    Spacer(Modifier.height(RvSpace.sectionAbove))
    RvButtonPair(
        stringResource(R.string.rv_save),
        actions.onSave,
        stringResource(R.string.rv_geodata_reset),
        actions.onReset,
        enabled = state.canSave,
        secondaryEnabled = sources.origin != RvGeoOrigin.Default && !state.writing,
    )
    RvFootnote(stringResource(R.string.rv_geodata_reset_note))
}

/**
 * The banner on top: honk's refusal of a save or a reset with 重試, which reads again where the change may have met
 * another (409, unconfirmed) and sends it again otherwise, and waits for a read in flight; or the read's failure while
 * nothing has been read. Honk not taking the request now (503) says so, not that another change is being applied.
 */
@Composable
private fun geoDataBanner(state: GeoDataUiState, actions: GeoDataActions): RvNotice? {
    val failure = state.failure
    val read = state.readFailure
    val waiting = state.writing || state.reading
    return when {
        failure is GeoDataFailure.Save -> RvNotice(
            RvNoticeKind.Error,
            stringResource(R.string.rv_geodata_save_failed),
            failure.message ?: stringResource(failure.reasonRes()),
            stringResource(R.string.rv_retry),
            if (failure.code.rereads) actions.onRetry else actions.onSave,
            reasonKeepWords = failure.message == null,
            actionEnabled = !waiting,
        )

        failure is GeoDataFailure.Reset -> RvNotice(
            RvNoticeKind.Error,
            stringResource(R.string.rv_geodata_reset_failed),
            stringResource(failure.reasonRes()),
            stringResource(R.string.rv_retry),
            if (failure.code.rereads) actions.onRetry else actions.onReset,
            actionEnabled = !waiting,
        )

        read != null && state.details == null -> readBanner(read, actions.onRetry, enabled = !state.reading)

        else -> null
    }
}

@StringRes
private fun GeoDataFailure.reasonRes(): Int = if (unavailable) code.readMessageRes() else code.messageRes()

/**
 * 新增下載位址: the address, which goes to the end of its list in the draft. 新增 waits for an address [geoUrlProblem]
 * finds nothing wrong with, and the field says what is wrong with one that is typed.
 */
@Composable
private fun AddUrlSheet(state: GeoDataUiState, actions: GeoDataActions) {
    // The sheet keeps drawing its last form while it falls; visible reads the state itself.
    val form = rememberRvLast(state.adding)
    val max = state.sources?.max ?: 0
    val url = geoAddress(form?.text.orEmpty())
    val problem = geoUrlProblem(url, form?.let { state.draft?.of(it.kind) }.orEmpty(), max)
    RvConfirmSheet(
        visible = state.adding != null,
        title = stringResource(R.string.rv_geodata_url_add),
        body = null,
        confirm = stringResource(R.string.rv_list_add),
        dismiss = stringResource(R.string.rv_cancel),
        onConfirm = actions.onAdd,
        onDismiss = { actions.onAdding(null) },
        confirmEnabled = problem == null,
        titleKeepWords = false,
    ) {
        form?.let { typed ->
            RvFieldStack {
                RvTextField(
                    value = typed.text,
                    onValueChange = { actions.onAdding(typed.copy(text = it)) },
                    label = stringResource(R.string.rv_geodata_url_label),
                    error = if (url.isNotEmpty()) problem?.let { problemText(it, max) } else null,
                    input = rvDoneInput(actions.onAdd.takeIf { problem == null }),
                )
            }
        }
    }
}

@Composable
private fun problemText(problem: GeoUrlProblem, max: Int): String = when (problem) {
    GeoUrlProblem.Scheme -> stringResource(R.string.rv_geodata_url_scheme)
    GeoUrlProblem.Userinfo -> stringResource(R.string.rv_geodata_url_userinfo)
    GeoUrlProblem.Fragment -> stringResource(R.string.rv_geodata_url_fragment)
    GeoUrlProblem.TooLong -> stringResource(R.string.rv_geodata_url_long)
    GeoUrlProblem.Duplicate -> stringResource(R.string.rv_geodata_url_duplicate)
    GeoUrlProblem.Full -> pluralStringResource(R.plurals.rv_geodata_url_full, max, max)
}

@StringRes
private fun RvGeoKind.label(): Int = if (this == RvGeoKind.GeoIp) R.string.rv_geodata_ip else R.string.rv_geodata_site

@StringRes
private fun RvGeoOrigin.label(): Int = when (this) {
    RvGeoOrigin.Default -> R.string.rv_geodata_origin_default
    RvGeoOrigin.Config -> R.string.rv_geodata_origin_config
    RvGeoOrigin.Custom -> R.string.rv_geodata_origin_custom
}

@StringRes
private fun RvGeoRoute.label(): Int = when (this) {
    RvGeoRoute.Routing -> R.string.rv_geodata_route_routing
    RvGeoRoute.Group -> R.string.rv_geodata_route_group
    RvGeoRoute.Direct -> R.string.rv_geodata_route_direct
}

/** The row skeletons the page waits on. */
private const val SKELETON_ROWS = 3
