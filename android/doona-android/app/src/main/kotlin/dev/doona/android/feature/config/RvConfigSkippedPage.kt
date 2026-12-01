package dev.doona.android.feature.config

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.doona.android.R
import dev.doona.android.designsystem.rv.LocalFrameInsets
import dev.doona.android.designsystem.rv.RV_NO_VALUE
import dev.doona.android.designsystem.rv.RvBannerSlot
import dev.doona.android.designsystem.rv.RvCaption
import dev.doona.android.designsystem.rv.RvCard
import dev.doona.android.designsystem.rv.RvGutter
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvPageHeader
import dev.doona.android.designsystem.rv.RvScrollPage
import dev.doona.android.designsystem.rv.RvSectionTitle
import dev.doona.android.designsystem.rv.RvSettingsNavRow
import dev.doona.android.designsystem.rv.RvSettingsRow
import dev.doona.android.designsystem.rv.RvSkeletonFade
import dev.doona.android.designsystem.rv.RvSpace
import dev.doona.android.designsystem.rv.RvWhole
import dev.doona.android.designsystem.rv.rvConfigLine

/**
 * 已略過 (config plan, "follow a skip to its reason"; `effectiveConfig`'s support records), from 設定檔's 相容性: the
 * count under the large title, then one card per file in load order, each record a plain navigation row: the
 * declaration or rule as the file spells it, over its line and every reason. A row opens the file at that line.
 * Before the first read ([state] null) the page is its title over the read's failure ([banner]); the cards fade in
 * under the same title once read, and a read again that failed is the [banner] above them.
 */
@Composable
internal fun RvConfigSkippedPage(state: RvConfigState?, onBack: () -> Unit, banner: RvNotice? = null, onOpen: (RvSkipped) -> Unit = {}) {
    val insets = LocalFrameInsets.current ?: WindowInsets.systemBars
    val title = stringResource(R.string.rv_rules_skipped)
    RvScrollPage(title, insets, onBack = onBack) { titleBlock ->
        val count = state?.skipped?.size ?: 0
        RvPageHeader(title, titleBlock, insets, caption = if (state == null) null else ({ RvCaption(pluralStringResource(R.plurals.rv_config_items, count, count)) }))
        RvBannerSlot(banner, RvSpace.none)
        RvSkeletonFade(state == null && banner == null, {}) {
            Column(Modifier.fillMaxWidth()) {
                val byFile = state?.skipped.orEmpty().groupBy { it.source }
                (state?.files.orEmpty().map { it.path } + listOf(null)).filter { it in byFile }.forEachIndexed { i, path ->
                    val records = byFile.getValue(path)
                    RvSectionTitle(path ?: RV_NO_VALUE, Modifier.padding(horizontal = RvSpace.gutter), first = i == 0 && banner == null)
                    RvGutter { RvCard { records.forEach { SkippedRow(it, onOpen) } } }
                }
            }
        }
    }
}

@Composable
private fun SkippedRow(record: RvSkipped, onOpen: (RvSkipped) -> Unit) {
    val reasons = record.reasons.map { stringResource(it.label) }.joinToString(stringResource(R.string.rv_effective_list_separator))
    if (record.line == null) return RvSettingsRow(reasons, titleLines = Int.MAX_VALUE)
    val line = rvConfigLine(listOf(stringResource(R.string.rv_config_line, record.line), reasons))
    RvSettingsNavRow(record.text, null, { onOpen(record) }, subtitle = line, code = true, titleLines = Int.MAX_VALUE, titleWhole = RvWhole.HonkText)
}
