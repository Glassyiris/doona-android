package dev.doona.android.feature.report

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.doona.android.R
import dev.doona.android.designsystem.rv.LocalFrameInsets
import dev.doona.android.designsystem.rv.RV_NO_VALUE
import dev.doona.android.designsystem.rv.Rv
import dev.doona.android.designsystem.rv.RvBannerSlot
import dev.doona.android.designsystem.rv.RvBusy
import dev.doona.android.designsystem.rv.RvButtonPair
import dev.doona.android.designsystem.rv.RvFootnote
import dev.doona.android.designsystem.rv.RvItems
import dev.doona.android.designsystem.rv.RvLargeTitle
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvNoticeKind
import dev.doona.android.designsystem.rv.RvScrollPage
import dev.doona.android.designsystem.rv.RvSettingsCard
import dev.doona.android.designsystem.rv.RvSettingsColumn
import dev.doona.android.designsystem.rv.RvSettingsRow
import dev.doona.android.designsystem.rv.RvSettingsSection
import dev.doona.android.designsystem.rv.RvSettingsSpace
import dev.doona.android.designsystem.rv.RvSize
import dev.doona.android.designsystem.rv.RvSpace
import dev.doona.android.designsystem.rv.RvSwitchRow
import dev.doona.android.designsystem.rv.SEPARATOR

/** What the report page's actions do: open the prefilled issue, hand the file to the share sheet, write it again. */
internal class RvReportActions(
    val github: () -> Unit,
    val share: () -> Unit,
    val retry: () -> Unit,
)

/**
 * 回報問題, the one report page (設定's hero and 進階 row, 關於, and 活動's crash notice open it): the large title; after
 * a failed build the library's banner with 重試, and when 在 GitHub 回報 could not open its link ([linkFailed]) the same
 * banner with 分享檔案; while the report is written, a busy row on top, as 依 App shows 正在儲存;
 * either stands a section's gap above 分享的內容, the preview, a plain list of values as the licences are; then 遮蔽, a switch for each of the four
 * things it can hide with one line of what that is, and under them two footnotes: the more is hidden, the less likely
 * the problem can be answered; and subscription links and tokens always go. The two actions stand at the foot as the
 * library's pair, one size ([RvButtonPair]): 在 GitHub 回報 opens a prefilled issue the user attaches the file to,
 * 分享檔案 hands it to the share sheet; both wait for the report. A report hides what the switches said when it was
 * written ([RvReportBuild.Ready]): once they say otherwise it is not shared, and the page shows it being written again,
 * as the caller does on each [onRedaction].
 */
@Composable
internal fun RvReportScreen(
    build: RvReportBuild,
    preview: RvReportPreview,
    redaction: RvRedaction,
    onRedaction: (RvRedaction) -> Unit,
    onBack: () -> Unit,
    actions: RvReportActions,
    linkFailed: Boolean = false,
) {
    val insets = LocalFrameInsets.current ?: WindowInsets.systemBars
    val title = stringResource(R.string.rv_report_title)
    val ready = build is RvReportBuild.Ready && build.redaction == redaction
    val building = build == RvReportBuild.Building || (build is RvReportBuild.Ready && !ready)
    RvScrollPage(title, insets, onBack = onBack, bottomAction = { Actions(ready, actions) }) { titleBlock ->
        RvLargeTitle(title, titleBlock, insets)
        val banner = failure(build, actions.retry) ?: linkFailure(linkFailed && ready, actions.share)
        // The banner, or the busy card while the report is written, stands where the first section title stood and brings
        // the title's gap above it under itself: each comes and goes as a row does, its gap with it, so the page moves
        // instead of jumping.
        RvBannerSlot(banner, gapBelow = RvSpace.sectionAbove)
        RvSettingsColumn {
            RvItems(listOfNotNull(BUILDING.takeIf { building }), { BUILDING }) {
                RvSettingsCard(Modifier.padding(bottom = RvSpace.sectionAbove)) {
                    RvSettingsRow(stringResource(R.string.rv_report_building), icon = R.drawable.rv_stats_ic_sync) { RvBusy(Modifier.width(RvSize.busy)) }
                }
            }
            RvSettingsSection(stringResource(R.string.rv_report_shared), first = true)
            Contents(preview)
            RvSettingsSection(stringResource(R.string.rv_report_redact))
            Redaction(redaction, onRedaction)
            // One paragraph, so it runs to the cards' right edge as 設定's connection footer does (owner-fix3 item 29); what a
            // report never holds is never cut, however many lines it takes.
            RvFootnote(stringResource(R.string.rv_redact_footer), whole = true)
        }
        Spacer(Modifier.height(RvSettingsSpace.bottom))
    }
}

/** The preview: each part of the report over what it holds, with no glyph, as a list of values. */
@Composable
private fun Contents(preview: RvReportPreview) {
    val settings = listOf(
        preview.nodes?.let { pluralStringResource(R.plurals.rv_nodes_nodes, it, it) } ?: stringResource(R.string.rv_report_unknown_nodes, RV_NO_VALUE),
        preview.subscriptions?.let { pluralStringResource(R.plurals.rv_stats_subscriptions, it, it) } ?: stringResource(R.string.rv_report_unknown_subscriptions, RV_NO_VALUE),
        preview.rules?.let { pluralStringResource(R.plurals.rv_report_rules, it, it) } ?: stringResource(R.string.rv_report_unknown_rules, RV_NO_VALUE),
    )
    val log = listOf(
        preview.events?.let { pluralStringResource(R.plurals.rv_report_events, it, it) } ?: stringResource(R.string.rv_report_unknown_events, RV_NO_VALUE),
        preview.crashes?.let { pluralStringResource(R.plurals.rv_report_crashes, it, it) } ?: stringResource(R.string.rv_report_unknown_crashes, RV_NO_VALUE),
    )
    RvSettingsCard {
        // The app's version alone: the core ships in the same APK, so its version is the app's.
        RvSettingsRow(stringResource(R.string.rv_settings_version), subtitle = preview.app, subtitleKeepWords = false)
        RvSettingsRow(stringResource(R.string.rv_report_device), subtitle = preview.device, subtitleKeepWords = false)
        RvSettingsRow(stringResource(R.string.rv_report_settings), subtitle = settings.joinToString(SEPARATOR))
        RvSettingsRow(stringResource(R.string.rv_report_log), subtitle = log.joinToString(SEPARATOR))
    }
}

@Composable
private fun Redaction(redaction: RvRedaction, onChange: (RvRedaction) -> Unit) {
    RvSettingsCard {
        RvSwitchRow(R.drawable.rv_sym_dns, stringResource(R.string.rv_redact_nodes), redaction.nodes, stringResource(R.string.rv_redact_nodes_sub), onChange = { onChange(redaction.copy(nodes = it)) })
        RvSwitchRow(R.drawable.rv_sym_vpn_lock, stringResource(R.string.rv_redact_ip), redaction.ip, stringResource(R.string.rv_redact_ip_sub), onChange = { onChange(redaction.copy(ip = it)) })
        RvSwitchRow(R.drawable.rv_settings_ic_language, stringResource(R.string.rv_redact_domains), redaction.domains, stringResource(R.string.rv_redact_domains_sub), onChange = { onChange(redaction.copy(domains = it)) })
        RvSwitchRow(R.drawable.rv_sym_apps, stringResource(R.string.rv_redact_apps), redaction.apps, stringResource(R.string.rv_redact_apps_sub), onChange = { onChange(redaction.copy(apps = it)) })
    }
}

/**
 * The two actions as the library's pair, one size, the main one over the other; neither takes a tap until the report is
 * [ready], written with the redaction the switches show. The pair floats over the page as it scrolls, so it is opaque
 * on the page's colour.
 */
@Composable
private fun Actions(ready: Boolean, actions: RvReportActions) {
    RvButtonPair(stringResource(R.string.rv_report_github), actions.github, stringResource(R.string.rv_report_share), actions.share, enabled = ready, over = Rv.colors.page)
}

/** 在 GitHub 回報 could not open its link: the library's error banner, whose action hands the report to the share sheet. */
@Composable
private fun linkFailure(shown: Boolean, onShare: () -> Unit): RvNotice? = if (shown) {
    RvNotice(RvNoticeKind.Error, stringResource(R.string.rv_report_link_failed), stringResource(R.string.rv_report_link_failed_reason), stringResource(R.string.rv_report_share), onShare)
} else {
    null
}

/** A failed export does not identify its cause. */
@Composable
private fun failure(build: RvReportBuild, onRetry: () -> Unit): RvNotice? = if (build == RvReportBuild.Failed) {
    RvNotice(RvNoticeKind.Error, stringResource(R.string.rv_report_failed), null, stringResource(R.string.rv_retry), onRetry)
} else {
    null
}

/** The key of the busy card while the report is written. */
private val BUILDING = Any()
