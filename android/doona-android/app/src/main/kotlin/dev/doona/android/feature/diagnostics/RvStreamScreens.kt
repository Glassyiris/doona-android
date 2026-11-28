package dev.doona.android.feature.diagnostics

import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RV_NO_VALUE
import dev.doona.android.designsystem.rv.RvAlpha
import dev.doona.android.designsystem.rv.RvCard
import dev.doona.android.designsystem.rv.RvChipPick
import dev.doona.android.designsystem.rv.RvFilterChip
import dev.doona.android.designsystem.rv.RvFilterChipRow
import dev.doona.android.designsystem.rv.RvGutter
import dev.doona.android.designsystem.rv.RvIconDisc
import dev.doona.android.designsystem.rv.RvRow
import dev.doona.android.designsystem.rv.RvSettingsCard
import dev.doona.android.designsystem.rv.RvSettingsRow
import dev.doona.android.designsystem.rv.RvStatRow
import dev.doona.android.designsystem.rv.RvSwitchRow
import dev.doona.android.designsystem.rv.SEPARATOR
import dev.doona.android.designsystem.rv.rememberRvFormat
import dev.doona.android.feature.model.text

/**
 * 日誌檢視 (doona web's 日誌, `GET /logs`): the caption says the level honk records from and the stream's state; the
 * chips pick the lowest level shown and a target prefix. 日誌時間分布 gives the web's level map in figures: the records
 * of each level and the busiest minute. Each record is its level's glyph, its message (with its typed fields), and its
 * time, level and target under it; a gap in the stream is a row of its own. 暫停, 匯出, 清空 and 記錄設定 stay disabled
 * until doona reads the stream. Without [records] (null) the stream is not connected and the caption says so.
 */
// honk-gap:native-stream: honk serves `/logs` as SSE and NativeApi has no streaming entry, so release passes null.
@Composable
internal fun RvLogsScreen(records: List<RvLogRecord>?, onBack: () -> Unit) {
    val format = rememberRvFormat()
    RvDiagPage(
        stringResource(R.string.rv_diag_logs),
        onBack,
        caption = stringResource(if (records != null) R.string.rv_diag_engine_records_info_and_above_streaming else R.string.rv_diag_stream_off),
        control = { RvFilterChipRow(RvChipPick(stringResource(R.string.rv_diag_info_and_above)), RvChipPick(stringResource(R.string.rv_diag_all_targets))) },
    ) {
        val visible = records?.filter { it.gap || it.level <= RvLevel.Info }
        if (visible != null) {
            val logged = visible.filterNot { it.gap }
            val counts = logged.groupingBy { it.level }.eachCount()
            val peak = logged.groupingBy { it.atEpochMs / MINUTE_MS }.eachCount().entries
                .maxWithOrNull(compareBy<Map.Entry<Long, Int>> { it.value }.thenByDescending { it.key })?.key
            RvDiagSection(stringResource(R.string.rv_diag_log_activity))
            RvGutter {
                RvCard {
                    RvLevel.entries.filter { it <= RvLevel.Info }.forEach { level ->
                        val n = counts[level] ?: 0
                        RvStatRow(stringResource(level.label), pluralStringResource(R.plurals.rv_diag_n_records, n, n))
                    }
                    RvStatRow(stringResource(R.string.rv_diag_busiest), peak?.let { "${format.time(it * MINUTE_MS)}–${format.time((it + 1) * MINUTE_MS)}" } ?: RV_NO_VALUE)
                }
            }
            RvDiagSection(stringResource(R.string.rv_diag_records))
        }
        RvGutter {
            if (visible != null) {
                RvCard {
                    visible.forEach { r ->
                        if (r.gap) {
                            RvRow({ RvIconDisc(R.drawable.rv_sym_wifi_off) }, stringResource(R.string.rv_diag_logs_lost_records_from_the_disconnection), null)
                        } else {
                            RvRow(
                                { RvIconDisc(r.level.glyph) },
                                buildString {
                                    append(r.message)
                                    r.fields?.forEach { (key, value) -> append(" $key=$value") }
                                },
                                listOfNotNull(format.clock(r.atEpochMs), stringResource(r.level.label), r.target).joinToString(SEPARATOR),
                                titleKeepWords = false,
                                subtitleKeepWords = false,
                            )
                        }
                    }
                }
            }
            RvSettingsCard {
                RvSwitchRow(R.drawable.rv_sym_schedule, stringResource(R.string.rv_diag_pause), false, onChange = null)
                OffRow(stringResource(R.string.rv_config_export_confirm), R.drawable.rv_sym_download)
                OffRow(stringResource(R.string.rv_diag_clear), R.drawable.rv_sym_delete)
                OffRow(stringResource(R.string.rv_diag_recording_settings), R.drawable.rv_sym_settings, RV_NO_VALUE)
            }
        }
    }
}

/**
 * 事件 (doona web's 事件, `GET /events`): the caption says how many events the page keeps, the stream's state and that
 * it can resume; the chip picks the kinds (by default all but 運作狀態更新). Each event is its summary over its kind,
 * with its time. 匯出 JSON stays disabled until doona reads the stream. Without [events] (null) the stream is not
 * connected and the caption says so.
 */
// honk-gap:native-stream: honk serves `/events` as SSE and NativeApi has no streaming entry, so release passes null.
@Composable
internal fun RvEventsScreen(events: List<RvEvent>?, onBack: () -> Unit) {
    val format = rememberRvFormat()
    RvDiagPage(
        stringResource(R.string.rv_diag_events),
        onBack,
        caption = if (events != null) stringResource(R.string.rv_diag_events_caption, EVENT_LIMIT) else stringResource(R.string.rv_diag_stream_off),
        control = { RvFilterChip(stringResource(R.string.rv_diag_without_runtime_updates), null) },
    ) {
        RvGutter {
            if (events != null) {
                RvCard {
                    events.forEach { e ->
                        RvRow(null, e.summary.text(), e.kind.text() + SEPARATOR + format.clock(e.atEpochMs), titleKeepWords = false, subtitleKeepWords = false)
                    }
                }
            }
            RvCard { RvDiagNavRow(R.drawable.rv_sym_download, stringResource(R.string.rv_diag_export_json), onClick = null) }
        }
    }
}

/** A row of a settings card doona cannot act on yet: faded, it takes no press. */
@Composable
private fun OffRow(title: String, @DrawableRes icon: Int, subtitle: String? = null) =
    RvSettingsRow(title, Modifier.graphicsLayer { alpha = RvAlpha.DISABLED }, icon, subtitle)

/** The events the page keeps, newest first, as doona web keeps them. */
internal const val EVENT_LIMIT = 50

private const val MINUTE_MS = 60_000L
