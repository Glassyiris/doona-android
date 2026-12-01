package dev.doona.android.prototype.rv.settings

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import dev.doona.android.data.settings.UpdateCheck
import dev.doona.android.feature.NOT_WIRED
import dev.doona.android.feature.diagnostics.RvOverviewScreen
import dev.doona.android.feature.model.RvGeoData
import dev.doona.android.feature.model.RvGeoUpdate
import dev.doona.android.feature.model.RvSettingsState
import dev.doona.android.feature.report.RvRedaction
import dev.doona.android.feature.report.RvReportActions
import dev.doona.android.feature.report.RvReportBuild
import dev.doona.android.feature.report.RvReportScreen
import dev.doona.android.feature.settings.RvAboutRoutes
import dev.doona.android.feature.settings.RvAboutScreen
import dev.doona.android.feature.settings.RvGeoIntervalScreen
import dev.doona.android.feature.settings.RvIntervalScreen
import dev.doona.android.feature.settings.RvLabScreen
import dev.doona.android.feature.settings.RvLogLevel
import dev.doona.android.feature.settings.RvLogLevelScreen
import dev.doona.android.feature.settings.RvSettingsLoading
import dev.doona.android.feature.settings.RvUpdate
import dev.doona.android.prototype.rv.DNS
import dev.doona.android.prototype.rv.LICENSES
import dev.doona.android.prototype.rv.PERAPP
import dev.doona.android.prototype.rv.REPORT
import dev.doona.android.prototype.rv.RV_TEST_MS
import dev.doona.android.prototype.rv.THEME
import dev.doona.android.prototype.rv.config.RvConfigPreview
import dev.doona.android.prototype.rv.config.RvConfigPreviewRoutes
import dev.doona.android.prototype.rv.data.RvData
import dev.doona.android.prototype.rv.diag.RvDiagData
import dev.doona.android.prototype.rv.diag.RvDiagPreview
import dev.doona.android.prototype.rv.diag.RvDiagPreviewRoutes
import dev.doona.android.prototype.rv.policy.RvPolicyPreviewRoutes
import kotlinx.coroutines.delay

/**
 * The 設定 sub-page samples in the preview, reached by route (the `page` or `stack` extra of the sample's activity) or
 * from 設定's rows once they are wired. 語言 is one: 設定's row pushes it, and the preview app draws it over 設定's
 * state, so this file only names its route. 回報問題 is the preview's `report` page ([RvReportSample]); 設定's update
 * check is [rvUpdateSample]. DNS, 設定檔 and 診斷's pages each have their own routes ([RvDnsPreviewRoutes],
 * [RvConfigPreviewRoutes], [RvDiagPreviewRoutes]).
 */
internal object RvSettingsPreviewRoutes {
    const val ABOUT = "about"
    const val LANGUAGE = "language"
    const val INTERVAL = "interval"
    const val GEO_INTERVAL = "geo-interval"
    const val LAB = "lab"
    const val DIAGNOSTICS = "diagnostics"
    const val LOG_LEVEL = "log-level"
    val all = setOf(ABOUT, LANGUAGE, INTERVAL, GEO_INTERVAL, LAB, DIAGNOSTICS, LOG_LEVEL) + RvDnsPreviewRoutes.all + RvConfigPreviewRoutes.all + RvDiagPreviewRoutes.all
}

/**
 * 設定: always-on opens the system's VPN settings, the tile row adds [rvQuickTile], 檢查更新 ends as [outcome] says,
 * GeoIP/GeoSite's 更新 runs as [rvGeoSample]'s, and each row the app opens a page from [push]es the sample's.
 */
@Composable
internal fun RvSettingsPage(settings: RvSettingsState, onSettings: (RvSettingsState) -> Unit, push: (String) -> Unit, tab: (Int) -> Unit, outcome: String, level: RvLogLevel) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val tile = rvQuickTile(settings, onSettings)
    val update = rvUpdateSample(outcome)
    val geo = rvGeoSample()
    val routes = rvSettingsRoutes(
        alwaysOn = { context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS)) },
        addTile = tile.add,
        perApp = { push(PERAPP) },
        dns = { push(DNS) },
        effectiveConfig = { push(RvPolicyPreviewRoutes.EFFECTIVE) },
        report = { push(REPORT) },
        logLevel = { push(RvSettingsPreviewRoutes.LOG_LEVEL) },
        geoInterval = { push(RvSettingsPreviewRoutes.GEO_INTERVAL) },
        about = { push(RvSettingsPreviewRoutes.ABOUT) },
        checkUpdate = update.check,
        language = { push(RvSettingsPreviewRoutes.LANGUAGE) },
        interval = { push(RvSettingsPreviewRoutes.INTERVAL) },
        lab = { push(RvSettingsPreviewRoutes.LAB) },
        diagnostics = { push(RvSettingsPreviewRoutes.DIAGNOSTICS) },
        config = { push(RvConfigPreviewRoutes.OVERVIEW) },
        geoUpdate = geo.update,
        release = { activity?.let(UpdateCheck::openReleases) },
    )
    // Until the tile store answers only the page's background shows, so no row is inserted into a card already drawn.
    val added = tile.added ?: return RvSettingsLoading()
    RvSettingsScreenSample(settings.copy(tileAdded = added), onChange = onSettings, onOpenTheme = { push(THEME) }, onTab = tab, routes = routes, update = update.update, logLevel = level, geo = geo.data)
}

/** The sample at [route], each choosing as the real page would; [push] opens a page over it and [pop] goes back. */
@Composable
internal fun RvSettingsPreview(
    route: String,
    settings: RvSettingsState,
    onSettings: (RvSettingsState) -> Unit,
    push: (String) -> Unit,
    pop: () -> Unit,
    level: RvLogLevel,
    selectLevel: (RvLogLevel) -> Unit,
) {
    when (route.substringBefore(':')) {
        RvSettingsPreviewRoutes.ABOUT -> {
            val activity = LocalActivity.current
            val links = rvAboutRoutes({ activity?.let(UpdateCheck::openRepository) }, { push(REPORT) }, { push(LICENSES) }, { activity?.let(UpdateCheck::openPrivacy) })
            RvAboutScreen(rvSampleVersions, onBack = pop, routes = links)
        }

        RvSettingsPreviewRoutes.INTERVAL -> {
            var hours by rememberSaveable { mutableIntStateOf(RvData.UPDATE_HOURS) }
            RvIntervalScreen(hours, RvData.UPDATE_INTERVALS, { hours = it }, onBack = pop, onCustom = NOT_WIRED)
        }

        RvSettingsPreviewRoutes.GEO_INTERVAL -> RvGeoIntervalScreen(settings.geoInterval, { onSettings(settings.copy(geoInterval = it)) }, onBack = pop)

        RvSettingsPreviewRoutes.LAB -> {
            var performance by rememberSaveable { mutableStateOf(false) }
            RvLabScreen(performance, { performance = it }, onBack = pop)
        }

        RvSettingsPreviewRoutes.DIAGNOSTICS -> RvOverviewScreen(RvDiagData.overview, onBack = pop, onPage = { push("${RvDiagPreviewRoutes.PAGE}:${it.name}") })

        in RvDnsPreviewRoutes.all -> RvDnsPreview(route, settings, onSettings, push, pop)

        in RvConfigPreviewRoutes.all -> RvConfigPreview(route, push, pop)

        in RvDiagPreviewRoutes.all -> RvDiagPreview(route, push, pop)

        else -> RvLogLevelScreen(level, selectLevel, onBack = pop)
    }
}

/** 設定's update check in the sample: where it stands, and the check, which asks for [RV_CHECK_MS] and ends as [outcome] says. */
internal class RvUpdateSample(val update: RvUpdate, val check: () -> Unit)

/**
 * 設定's 檢查更新 (the hero's action and 關於's row): it asks for [RV_CHECK_MS], then ends with a newer release when
 * [outcome] is `new`, with no answer when it is `failed`, else with nothing newer (`settings:new`, `settings:failed`).
 */
@Composable
internal fun rvUpdateSample(outcome: String): RvUpdateSample {
    var update by remember { mutableStateOf<RvUpdate>(RvUpdate.Idle) }
    LaunchedEffect(update) {
        if (update != RvUpdate.Checking) return@LaunchedEffect
        delay(RV_CHECK_MS)
        update = when (outcome) {
            NEW -> RvUpdate.Available(RV_SAMPLE_RELEASE)
            FAILED -> RvUpdate.Failed
            else -> RvUpdate.Latest
        }
    }
    return RvUpdateSample(update) { update = RvUpdate.Checking }
}

/** GeoIP/GeoSite's row as [rvGeoSample] runs it, and its 更新. */
internal class RvGeoSample(val data: RvGeoData, val update: () -> Unit)

/**
 * GeoIP/GeoSite's 更新 as the app's runs on honk, at the sample's pace: it updates for [RV_TEST_MS], then the row has
 * the newer data, or says it was the latest when it already had it. A tap while it updates does nothing.
 */
@Composable
internal fun rvGeoSample(): RvGeoSample {
    var data by remember { mutableStateOf(RvGeoData(RV_SAMPLE_GEO_SHIPPED)) }
    LaunchedEffect(data.update) {
        if (data.update != RvGeoUpdate.Updating) return@LaunchedEffect
        delay(RV_TEST_MS)
        data = if (data.date == RV_SAMPLE_GEO_NEWER) data.copy(update = RvGeoUpdate.Latest) else RvGeoData(RV_SAMPLE_GEO_NEWER, RvGeoUpdate.Updated)
    }
    return RvGeoSample(data) { if (data.update != RvGeoUpdate.Updating) data = data.copy(update = RvGeoUpdate.Updating) }
}

/**
 * 回報問題: the report is written for [RV_BUILD_MS] when the page opens, again on 重試 and on each turn of a
 * switch, failed or not, as the real page writes it with the redaction it shows; with [failed] the first build fails.
 * A write hides what the switches said when it began and says so in its [RvReportBuild.Ready]: a switch turned as it
 * ends leaves it stale, and it is written again.
 */
@Composable
internal fun RvReportSample(failed: Boolean, pop: () -> Unit) {
    var redaction by remember { mutableStateOf(RvRedaction()) }
    var build by remember { mutableStateOf<RvReportBuild>(if (failed) RvReportBuild.Failed else RvReportBuild.Building) }
    val current = build
    val wanted = redaction
    val stale = current is RvReportBuild.Ready && current.redaction != wanted
    LaunchedEffect(wanted, current == RvReportBuild.Building || stale) {
        if (current != RvReportBuild.Building && !stale) return@LaunchedEffect
        delay(RV_BUILD_MS)
        build = RvReportBuild.Ready(wanted)
    }
    val actions = rvReportActions(retry = { build = RvReportBuild.Building })
    val turn = { next: RvRedaction ->
        redaction = next
        build = RvReportBuild.Building
    }
    RvReportScreen(build, rvSampleReport, redaction, turn, onBack = pop, actions = actions)
}

/** How long the sample's update check asks before it answers. */
internal const val RV_CHECK_MS = 1_200L

/** How long the sample's report takes to write. */
internal const val RV_BUILD_MS = 1_500L

private const val NEW = "new"
private const val FAILED = "failed"
