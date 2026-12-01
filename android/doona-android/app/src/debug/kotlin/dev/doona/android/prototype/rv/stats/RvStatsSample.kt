package dev.doona.android.prototype.rv.stats

import android.content.res.Configuration
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.tooling.preview.Preview
import dev.doona.android.designsystem.rv.RvTheme
import dev.doona.android.designsystem.rv.rvSystemScheme
import dev.doona.android.engine.ScoreCounters
import dev.doona.android.feature.NOT_WIRED
import dev.doona.android.feature.model.RvDay
import dev.doona.android.feature.model.RvNode
import dev.doona.android.feature.model.RvSubscription
import dev.doona.android.feature.model.rvScorePick
import dev.doona.android.feature.stats.RvStatsPeriod
import dev.doona.android.feature.stats.RvStatsRange
import dev.doona.android.feature.stats.RvStatsScore
import dev.doona.android.feature.stats.RvStatsScoreGroup
import dev.doona.android.feature.stats.RvStatsScreen
import dev.doona.android.feature.stats.RvStatsState
import dev.doona.android.prototype.rv.RvSampleRun
import dev.doona.android.prototype.rv.data.RvData
import dev.doona.android.prototype.rv.policy.RvScoreSample
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields

/**
 * The 統計 page as [RvData] has it at 10:24: today so far, both subscriptions, every node, the current one selected; or
 * as the chips picked it, the [range] ([rvStatsPeriod], a week from [firstDay]) and the [subscriptionId], on the run's
 * [nodes] and [subscriptions].
 */
internal fun rvStatsSample(
    score: RvStatsScore? = null,
    range: RvStatsRange = RvStatsRange.Today,
    subscriptionId: String? = null,
    nodes: List<RvNode> = RvData.nodes,
    subscriptions: List<RvSubscription> = RvData.subscriptions,
    firstDay: DayOfWeek = DayOfWeek.MONDAY,
) = RvStatsState(
    range = range,
    today = RvData.today,
    yesterdaySoFar = RvData.YESTERDAY_BY_NOW,
    subscriptions = subscriptions,
    nodes = nodes,
    selectedId = RvData.CURRENT_ID,
    split = RvData.split,
    nowEpochMs = RvData.nowEpochMs,
    nowHour = RvData.nowHour,
    score = score,
    period = rvStatsPeriod(range, firstDay),
    subscriptionId = subscriptionId,
    daily = true,
)

/**
 * 本週 or 本月 by the day, as the app counts it, on [RvData]'s UTC days: each day from the range's first through today,
 * the earlier ones' totals invented ([DAY_DOWN]), today's RvData's so far; null for 今天.
 */
private fun rvStatsPeriod(range: RvStatsRange, firstDay: DayOfWeek): RvStatsPeriod? {
    val date = LocalDate.ofEpochDay(Math.floorDiv(RvData.nowEpochMs, MS_PER_DAY))
    val (first, slots) = when (range) {
        RvStatsRange.Today -> return null
        RvStatsRange.Week -> date.with(TemporalAdjusters.previousOrSame(firstDay)) to DAYS_PER_WEEK
        RvStatsRange.Month -> date.withDayOfMonth(1) to date.lengthOfMonth()
    }
    val dates = generateSequence(first) { it.plusDays(1) }.takeWhile { it <= date }.toList()
    val down = dates.map { if (it == date) RvData.today.downTotal else DAY_DOWN[it.toEpochDay().mod(DAY_DOWN.size)] }
    val up = dates.map { if (it == date) RvData.today.upTotal else DAY_DOWN[it.toEpochDay().mod(DAY_DOWN.size)] / UP_SHARE }
    return RvStatsPeriod(RvDay(down, up, null), slots, dates.size - 1 + RvData.nowHour / HOURS_PER_DAY, before = null)
}

/**
 * 統計 in the running sample, answered as the app's: the chips pick the range and the subscription, and the tools run on
 * [run] as on honk, 測試所有節點 a test of every node and 更新所有訂閱 an update of every subscription, each taking no
 * tap while it runs. A week starts on the locale's first day, as the app's.
 */
@Composable
internal fun RvStatsSampleRoute(run: RvSampleRun, onBack: () -> Unit, onExport: () -> Unit) {
    var range by rememberSaveable { mutableStateOf(RvStatsRange.Today) }
    var subscription by rememberSaveable { mutableStateOf<String?>(null) }
    val firstDay = WeekFields.of(LocalLocale.current.platformLocale).firstDayOfWeek
    val state = rvStatsSample(range = range, subscriptionId = subscription, nodes = run.nodes, subscriptions = run.subscriptions, firstDay = firstDay)
    RvStatsScreen(
        state,
        onBack,
        onSubscription = { subscription = it },
        onRange = { range = it },
        onTestAll = if (run.testing) null else run::test,
        onUpdateAll = if (run.updating.isEmpty()) run::updateAll else null,
        onExport = onExport,
    )
}

/** The same page before the first byte of the day, with no subscription quota and no test run yet. */
internal fun rvStatsQuiet() = RvStatsState(
    range = RvStatsRange.Today,
    today = RvData.quietDay,
    yesterdaySoFar = null,
    subscriptions = emptyList(),
    nodes = RvData.nodes.map { it.untested() },
    selectedId = RvData.CURRENT_ID,
    split = null,
    nowEpochMs = RvData.nowEpochMs,
    nowHour = RvData.nowHour,
    daily = true,
)

/**
 * The Score card's sample: the 香港 region of the group page's samples, TCP verified on its fastest node as there, UDP on
 * the second but still waiting for comparable traffic, with the counters honk would have after a morning's use.
 */
internal fun rvStatsScore(): RvStatsScore {
    val chosen = RvScoreSample.chosen
    val group = chosen.copy(
        tcp = chosen.tcp.copy(counters = ScoreCounters(BUSINESS_TCP, TRIALS_OK_TCP, TRIALS_FAILED_TCP, 1)),
        udp = chosen.udp.copy(state = "provisional", waitReason = "comparableTraffic", counters = ScoreCounters(BUSINESS_UDP, TRIALS_OK_UDP, 0, 0)),
    )
    // One group, so the card never shows its name; the sample's name is a string resource, and the id stands in.
    val members = RvStatsScoreGroup(RvScoreSample.group.id, RvScoreSample.group.id, RvScoreSample.group.members, rvScorePick(group.tcp), rvScorePick(group.udp))
    val networks = listOf(group.tcp, group.udp)
    return RvStatsScore(BUSINESS_ROOT, networks.sumOf { it.counters.trialSuccess }, networks.sumOf { it.counters.trialFailure }, listOf(members))
}

private const val BUSINESS_TCP = 128L
private const val BUSINESS_UDP = 41L

/** Deduplicated across networks: a connection that tried both counts once. */
private const val BUSINESS_ROOT = 152L
private const val TRIALS_OK_TCP = 9L
private const val TRIALS_FAILED_TCP = 2L
private const val TRIALS_OK_UDP = 3L

/** The earlier days' downloads, by the day of the week from 1970-01-01's (a Thursday): about 2 to 4 GB a day. */
private val DAY_DOWN = listOf(3_412_000_000L, 2_587_000_000L, 4_108_000_000L, 3_865_000_000L, 2_241_000_000L, 2_903_000_000L, 3_176_000_000L)

/** A day uploads about a fifteenth of what it downloads. */
private const val UP_SHARE = 15L
private const val DAYS_PER_WEEK = 7
private const val HOURS_PER_DAY = 24f
private const val MS_PER_DAY = 86_400_000L

/** The page on a sample [state], its chips and tools not wired (the prototype's, the goldens' and the previews'). */
@Composable
internal fun RvStatsScreenSample(state: RvStatsState, onBack: () -> Unit = {}, onExport: () -> Unit = NOT_WIRED) =
    RvStatsScreen(state, onBack, onSubscription = {}, onRange = {}, NOT_WIRED, NOT_WIRED, onExport)

@Preview(name = "Light", locale = "zh-rTW", widthDp = 412, heightDp = 2200)
@Preview(name = "Dark", locale = "zh-rTW", widthDp = 412, heightDp = 2200, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun RvStatsScreenPreview() {
    val dark = isSystemInDarkTheme()
    RvTheme(rvSystemScheme(dark), dark) { RvStatsScreenSample(rvStatsSample()) }
}

@Preview(name = "Quiet", locale = "zh-rTW", widthDp = 412, heightDp = 2200)
@Composable
private fun RvStatsQuietPreview() {
    RvTheme(rvSystemScheme(false), false) { RvStatsScreenSample(rvStatsQuiet()) }
}
