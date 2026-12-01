package dev.doona.android.feature.diagnostics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.rememberTextMeasurer
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RV_NO_VALUE
import dev.doona.android.designsystem.rv.Rv
import dev.doona.android.designsystem.rv.RvCard
import dev.doona.android.designsystem.rv.RvCardHeader
import dev.doona.android.designsystem.rv.RvFadeThrough
import dev.doona.android.designsystem.rv.RvFigure
import dev.doona.android.designsystem.rv.RvFootnote
import dev.doona.android.designsystem.rv.RvGutter
import dev.doona.android.designsystem.rv.RvLatencyScale
import dev.doona.android.designsystem.rv.RvLatencySpread
import dev.doona.android.designsystem.rv.RvLegendItem
import dev.doona.android.designsystem.rv.RvMeter
import dev.doona.android.designsystem.rv.RvMeterTrack
import dev.doona.android.designsystem.rv.RvProgress
import dev.doona.android.designsystem.rv.RvRow
import dev.doona.android.designsystem.rv.RvSeeAll
import dev.doona.android.designsystem.rv.RvSegmented
import dev.doona.android.designsystem.rv.RvSpace
import dev.doona.android.designsystem.rv.RvStatRow
import dev.doona.android.designsystem.rv.RvStatsSize
import dev.doona.android.designsystem.rv.RvText
import dev.doona.android.designsystem.rv.RvUsageSize
import dev.doona.android.designsystem.rv.rememberRvFormat
import dev.doona.android.feature.stats.RvStatsFigure
import dev.doona.android.feature.stats.cardBody
import kotlin.math.ceil

/**
 * DNS 統計 (doona web's DNS › 統計, `features/dns/Analysis.tsx`), over the loaded pages of `GET /dns/log` and the cache's
 * `usage` from `GET /dns/cache`. The caption counts what was loaded out of the [retained] records honk keeps, what missed
 * the cache and what went upstream. Then the web's
 * cards in the library's parts: its fact strip as key-stats rows (中位數, P95, 快取命中率, 失敗率 of the uncached);
 * 上游查詢的延遲, the web's beeswarm as the library's latency dots ([RvLatencySpread]) on the web's log axis, each lookup
 * that reached an upstream in its outcome's colour, the outcomes' key,
 * a row per upstream with its count and median, and 開啟 DNS 組態; 回應結果, 統計's 分流比例 card
 * body over the four outcomes ([RvMeter]); 查詢排行 by device or by domain, the [TOP] most asked, a row each with its count
 * and the web's bar under it ([RvMeterTrack], against the most asked), the rest counted under the card; and 快取狀態, the entries against the
 * capacity as the progress bar, what the cache keeps, and 檢視快取.
 */
@Composable
internal fun RvDnsStatsScreen(
    records: List<RvDnsLogRecord>,
    retained: Int,
    cache: RvDnsCacheUsage?,
    byDomain: Boolean,
    onByDomain: (Boolean) -> Unit,
    onBack: () -> Unit,
    onDnsConfig: () -> Unit,
    onViewCache: () -> Unit,
) {
    val s = remember(records) { RvDnsStats(records) }
    val samples = s.upstreams.flatMap { it.second }.sortedBy { it.ms }
    val all = samples.map { it.ms }
    val upstream = samples.size
    val unit = stringResource(R.string.rv_stats_ms)
    RvDiagPage(
        stringResource(R.string.rv_diag_dns_statistics),
        onBack,
        caption = stringResource(R.string.rv_diag_stats_caption, s.loaded, s.loaded - s.cached, upstream, retained),
    ) {
        RvGutter {
            RvCard {
                RvStatRow(stringResource(R.string.rv_diag_median), rvMs(median(all)))
                RvStatRow(stringResource(R.string.rv_diag_p95), rvMs(all.getOrNull(ceil(all.size * P95).toInt() - 1)))
                RvStatRow(stringResource(R.string.rv_diag_cache_hit_rate), percent(s.cached, s.loaded))
                RvStatRow(stringResource(R.string.rv_diag_failure_rate), percent(s.failed, s.loaded - s.cached))
            }
        }
        RvDiagSection(pluralStringResource(R.plurals.rv_diag_upstream_latency, upstream, upstream))
        RvGutter {
            RvCard {
                val ink = outcomeInk()
                Column(Modifier.padding(start = RvSpace.rowPadding, top = RvSpace.rowPadding, end = RvSpace.rowPadding), verticalArrangement = Arrangement.spacedBy(RvSpace.tight)) {
                    RvLatencySpread(all, null, "", median(all), unit, dotColors = samples.map { ink.getValue(it.outcome) }, scale = RvLatencyScale.Log)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(RvUsageSize.legendItemGap)) {
                        listOf(RvDnsOutcome.Answered, RvDnsOutcome.NoSuchName, RvDnsOutcome.Failed).forEach { RvLegendItem(ink.getValue(it), outcomeLabel(it)) }
                    }
                }
                s.upstreams.forEach { (name, values) ->
                    val m = median(values.map { it.ms })
                    RvStatRow(name, pluralStringResource(R.plurals.rv_diag_upstream_median, values.size, values.size, rvMs(m)))
                }
                RvSeeAll(stringResource(R.string.rv_diag_open_dns_configuration), onClick = onDnsConfig)
            }
        }
        Outcomes(s)
        Ranking(s, byDomain, onByDomain)
        Cache(cache, onViewCache)
    }
}

/**
 * 回應結果, in 統計's 分流比例 grammar: its title in the card ([RvCardHeader]), the share served from the cache as the figure, and a meter each for the four
 * outcomes with its count, filled to its share of what was loaded, in the outcomes' colours.
 */
@Composable
private fun Outcomes(s: RvDnsStats) {
    val ink = outcomeInk()
    val outcomes = listOf(RvDnsOutcome.Cached to s.cached, RvDnsOutcome.Answered to s.answered, RvDnsOutcome.NoSuchName to s.nxdomain, RvDnsOutcome.Failed to s.failed)
    RvGutter {
        RvCard {
            RvCardHeader(stringResource(R.string.rv_diag_outcomes))
            Row(cardBody, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    RvStatsFigure(RvFigure(percent(s.cached, s.loaded), ""))
                    RvText(stringResource(R.string.rv_diag_from_the_cache), Rv.type.rowSub, color = Rv.colors.textSecondary)
                }
                val texts = outcomes.map { (o, n) -> rvCount(n.toLong()) to meterLabel(o) }
                val measurer = rememberTextMeasurer()
                val style = Rv.type.rowSub
                val widest = with(LocalDensity.current) { texts.maxOf { (n, label) -> measurer.measure("$n $label", style).size.width }.toDp() }
                BoxWithConstraints(Modifier.weight(1f)) {
                    // The labels take at most this share of the column, so the tracks keep the rest; longer ones wrap.
                    val labelWidth = minOf(maxOf(widest, RvStatsSize.ratingLabel), maxWidth * LABEL_SHARE)
                    Column {
                        outcomes.forEachIndexed { i, (o, n) ->
                            RvMeter(if (s.loaded == 0) 0f else n.toFloat() / s.loaded, texts[i].first, texts[i].second, ink.getValue(o), known = true, labelWidth = labelWidth)
                        }
                    }
                }
            }
        }
    }
}

/**
 * What each outcome is drawn in: a cache hit and an answer the library's two series, first and second as 分流比例's
 * meters are, no such name the fair hue and a failure the error's.
 */
@Composable
private fun outcomeInk(): Map<RvDnsOutcome, Color> = mapOf(
    RvDnsOutcome.Cached to Rv.colors.down.line,
    RvDnsOutcome.Answered to Rv.colors.up.line,
    RvDnsOutcome.NoSuchName to Rv.colors.fair,
    RvDnsOutcome.Failed to Rv.colors.error,
)

/** An outcome's short name for its meter, as short as 分流比例's 代理 and 直連. */
@Composable
private fun meterLabel(o: RvDnsOutcome): String = when (o) {
    RvDnsOutcome.Cached -> stringResource(R.string.rv_diag_cached)
    RvDnsOutcome.Answered -> stringResource(R.string.rv_diag_upstream)
    RvDnsOutcome.NoSuchName -> stringResource(R.string.rv_diag_nxdomain)
    RvDnsOutcome.Failed -> stringResource(R.string.rv_score_trial_failed)
}

@Composable
private fun outcomeLabel(o: RvDnsOutcome): String = when (o) {
    RvDnsOutcome.Cached -> stringResource(R.string.rv_diag_from_the_cache_2)
    RvDnsOutcome.Answered -> stringResource(R.string.rv_diag_answered_upstream)
    RvDnsOutcome.NoSuchName -> stringResource(R.string.rv_diag_no_such_name)
    RvDnsOutcome.Failed -> stringResource(R.string.rv_score_trial_failed)
}

/**
 * 查詢排行: devices or domains, the most asked first, each with its count and its bar against the first, in the web's two
 * series' colours (devices the first, domains the second), the first [TOP]; the rest in one line under the card.
 */
@Composable
private fun Ranking(s: RvDnsStats, byDomain: Boolean, onByDomain: (Boolean) -> Unit) {
    val shown = (if (byDomain) s.domains else s.devices).sumOf { it.second }
    RvDiagSection(stringResource(R.string.rv_diag_top_queries))
    RvGutter {
        RvCard {
            RvSegmented(listOf(stringResource(R.string.rv_diag_devices), stringResource(R.string.rv_diag_domains)), if (byDomain) 1 else 0, { onByDomain(it == 1) }, Modifier.padding(start = RvSpace.rowPadding, top = RvSpace.rowPadding, end = RvSpace.rowPadding))
            // The control stays; the other ranking fades through this one under it.
            RvFadeThrough(byDomain, "ranking", alignment = Alignment.TopCenter) { domains ->
                val ranking = if (domains) s.domains else s.devices
                val top = ranking.firstOrNull()?.second?.toFloat() ?: 1f
                val ink = if (domains) Rv.colors.up.line else Rv.colors.down.line
                Column(Modifier.fillMaxWidth()) {
                    ranking.forEach { (key, n) ->
                        val name = key ?: stringResource(R.string.rv_diag_the_resolver_itself)
                        RvRow(null, name, null, titleKeepWords = false, trailing = { RvEndValue(count(n)) })
                        RvMeterTrack(n / top, ink, Modifier.padding(start = RvSpace.rowPadding, end = RvSpace.rowPadding, bottom = RvSpace.rowPadding))
                    }
                }
            }
        }
    }
    if (shown < s.loaded) RvFootnote(pluralStringResource(R.plurals.rv_diag_more_lookups, s.loaded - shown, s.loaded - shown))
}

/** 快取狀態: the entries against the capacity, as figures and as the bar, what the cache keeps, and 檢視快取; 「—」 without [cache]. */
@Composable
private fun Cache(cache: RvDnsCacheUsage?, onViewCache: () -> Unit) {
    RvDiagSection(stringResource(R.string.rv_diag_cache_2))
    RvGutter {
        RvCard {
            RvStatRow(stringResource(R.string.rv_diag_entries), cache?.entries?.let(::rvCount) ?: RV_NO_VALUE)
            RvStatRow(stringResource(R.string.rv_diag_capacity), cache?.capacity?.let(::rvCount) ?: RV_NO_VALUE)
            Column(Modifier.padding(start = RvSpace.rowPadding, end = RvSpace.rowPadding, bottom = RvSpace.rowPadding)) {
                cache?.let { c -> c.capacity?.let { RvProgress(c.entries.toFloat() / it) } }
                // The line says what honk reports on a phone; another scope has no line yet.
                if (cache != null && cache.positive && cache.negative && !cache.persistent) {
                    RvText(
                        stringResource(R.string.rv_diag_caches_positive_answers_negative_answers),
                        Rv.type.rowSub,
                        Modifier.padding(top = RvSpace.barGap),
                        color = Rv.colors.textSecondary,
                        maxLines = Int.MAX_VALUE,
                    )
                }
            }
            RvSeeAll(stringResource(R.string.rv_diag_view_cache), onClick = onViewCache)
        }
    }
}

@Composable
private fun count(n: Int): String = pluralStringResource(R.plurals.rv_diag_n_lookups, n, n)

@Composable
private fun percent(n: Int, of: Int): String = if (of == 0) RV_NO_VALUE else rememberRvFormat().percent(n.toDouble() / of)

private fun median(values: List<Int>): Int? = values.sorted().takeIf { it.isNotEmpty() }?.let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }

private const val LABEL_SHARE = 0.7f
private const val P95 = 0.95

/** How many devices or domains 查詢排行 lists. */
private const val TOP = 10

/** Statistics over the same loaded page shown in the DNS log. */
private class RvDnsStats(records: List<RvDnsLogRecord>) {
    val loaded = records.size
    val cached = records.count { it.cached }
    val answered = records.count { !it.cached && it.status == DNS_OK }
    val nxdomain = records.count { !it.cached && it.status == "NXDOMAIN" }
    val failed = loaded - cached - answered - nxdomain
    val upstreams = records.filter { !it.cached && it.upstream != null }.groupBy({ it.upstream!! }) {
        RvDnsSample(
            it.elapsedMs,
            when (it.status) {
                DNS_OK -> RvDnsOutcome.Answered
                "NXDOMAIN" -> RvDnsOutcome.NoSuchName
                else -> RvDnsOutcome.Failed
            },
        )
    }.toList()
    val domains: List<Pair<String?, Int>> = records.groupingBy { it.name }.eachCount().toList().sortedByDescending { it.second }.take(TOP)
    val devices: List<Pair<String?, Int>> = records.groupingBy { it.src?.substringBeforeLast(':') }.eachCount().toList().sortedByDescending { it.second }.take(TOP)
}

/** How a lookup ended, as the web's DNS statistics split them: a cache hit, an answer, no such name, or no answer. */
internal enum class RvDnsOutcome { Cached, Answered, NoSuchName, Failed }

/** A lookup that reached an upstream: how long it took and how it ended. */
internal class RvDnsSample(val ms: Int, val outcome: RvDnsOutcome)

/** What `GET /dns/cache` says of the whole cache: its entries and capacity (null when honk sets none), and what it keeps. */
internal class RvDnsCacheUsage(val entries: Long, val capacity: Long?, val positive: Boolean, val negative: Boolean, val persistent: Boolean)
