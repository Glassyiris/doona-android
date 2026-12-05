package dev.doona.android.honk

import dev.doona.android.feature.model.RvGeoData
import dev.doona.android.feature.model.RvGeoInterval
import dev.doona.android.feature.model.RvGeoUpdate
import dev.doona.android.feature.settings.RvLogLevel
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.time.OffsetDateTime
import java.time.ZoneId
import kotlin.time.Duration

/**
 * honk's GeoIP/GeoSite data and its runtime settings through the native API, decoded into honk's own types
 * ([dev.doona.android.honk]) and mapped to the pages' models: the loaded data and its update
 * (`/geodata`), the automatic update schedule and the log level (`/runtime/settings`). honk downloads and verifies;
 * the Android host schedules checks while a tunnel runs. Blocking API calls belong on `Dispatchers.IO`.
 */
internal class NativeSettings(val api: NativeApi, private val onGeoScheduleChanged: () -> Unit = {}, private val zone: () -> ZoneId = ZoneId::systemDefault) {
    /**
     * The loaded data's date, null when honk reports none; [RvGeoUpdate.Updating] while honk runs an update, asked here
     * or scheduled, and [RvGeoUpdate.Failed] while honk's last attempt failed.
     */
    fun geoData(): RvGeoData = api.geoData().let {
        it.toRv(
            when {
                it.updating -> RvGeoUpdate.Updating
                it.lastError != null -> RvGeoUpdate.Failed
                else -> RvGeoUpdate.Idle
            },
        )
    }

    /**
     * Asks honk to update the data and follows the operation honk accepted to its end: failed, a replaced file
     * ([RvGeoUpdate.Updated]) or the same bytes ([RvGeoUpdate.Latest]). An update honk is already running (409) names
     * no operation, so it is followed by reading the data every [poll] until honk no longer reports one `updating`; any
     * other refusal throws.
     */
    suspend fun updateGeo(poll: Duration): RvGeoData = updateGeo(api.geoData(), poll)

    suspend fun updateGeo(before: GeoData, poll: Duration): RvGeoData {
        if (before.updating) return followGeoUpdate(before, poll)
        val reply = api.call("POST", "/api/v1/geodata/update", null)
        check(reply.status == 202 || reply.status == 409) { "geodata update refused with ${reply.status}" }
        if (reply.status == 202) {
            val operation = api.finished(nativeJson.decodeFromString(OperationAccepted.serializer(), reply.body).href)
            val now = operation.result?.let { nativeJson.decodeFromJsonElement(GeoData.serializer(), it) } ?: api.geoData()
            return now.toRv(
                when {
                    operation.status == OperationStatus.Failed -> RvGeoUpdate.Failed
                    now.assets.map { it.sha256 } != before.assets.map { it.sha256 } -> RvGeoUpdate.Updated
                    else -> RvGeoUpdate.Latest
                },
            )
        }
        return followGeoUpdate(before, poll)
    }

    private suspend fun followGeoUpdate(before: GeoData, poll: Duration): RvGeoData {
        while (true) {
            delay(poll)
            val now = api.geoData()
            if (now.updating) continue
            return now.toRv(
                when {
                    now.lastError != null -> RvGeoUpdate.Failed
                    now.assets.map { it.sha256 } != before.assets.map { it.sha256 } -> RvGeoUpdate.Updated
                    else -> RvGeoUpdate.Latest
                },
            )
        }
    }

    fun geoSchedule(): GeoDataAutoUpdate? = api.read("GET", SETTINGS, RuntimeSettings.serializer()).geodata?.autoUpdate

    /**
     * honk's automatic update as 自動更新's choice: off; 每天 for honk's default cron or 24 hours; 每週 for 168 hours;
     * 自訂 for any other cron or interval. Null when honk reports no schedule.
     */
    fun geoInterval(): RvGeoInterval? {
        val auto = geoSchedule() ?: return null
        return when {
            !auto.enabled -> RvGeoInterval.Off
            auto.cron == "0 3 * * *" -> RvGeoInterval.Daily
            auto.cron != null -> RvGeoInterval.Custom
            auto.intervalHours == DAY_HOURS -> RvGeoInterval.Daily
            auto.intervalHours == WEEK_HOURS -> RvGeoInterval.Weekly
            else -> RvGeoInterval.Custom
        }
    }

    /** Sets honk's automatic update; honk keeps it as an override of the configuration file's value. */
    fun setGeoInterval(interval: RvGeoInterval) = patch(
        buildJsonObject {
            putJsonObject("geodata") {
                putJsonObject("auto_update") {
                    put("enabled", interval != RvGeoInterval.Off)
                    when (interval) {
                        RvGeoInterval.Off -> Unit
                        RvGeoInterval.Custom, RvGeoInterval.Unavailable -> error("Not a selectable interval")
                        RvGeoInterval.Daily -> put("interval_hours", DAY_HOURS)
                        RvGeoInterval.Weekly -> put("interval_hours", WEEK_HOURS)
                    }
                }
            }
        },
    ).also { onGeoScheduleChanged() }

    /**
     * Whether honk fetches subscriptions on their intervals; null when honk keeps no such switch, which needs its state
     * database. Off pauses the scheduled fetches only: each interval stays, and 立即更新 still fetches.
     */
    fun subscriptionAutoUpdate(): Boolean? = api.read("GET", SETTINGS, RuntimeSettings.serializer()).subscriptions?.autoUpdate

    /** Turns honk's scheduled subscription fetches on or off; honk keeps the choice in its state database. */
    fun setSubscriptionAutoUpdate(on: Boolean) = patch(buildJsonObject { putJsonObject("subscriptions") { put("auto_update", on) } })

    /** Sets the level honk logs at until it restarts or activates a configuration; the configuration file keeps its own. */
    fun setLogLevel(level: RvLogLevel) = patch(buildJsonObject { putJsonObject("log") { put("level", level.name.lowercase()) } })

    private fun patch(body: JsonObject) {
        api.expect("PATCH", SETTINGS, body.toString())
    }

    /** The newest loaded file's day in the phone's zone, as the row shows a calendar day. */
    private fun GeoData.toRv(update: RvGeoUpdate) = RvGeoData(
        date = assets.mapNotNull { it.modifiedAt?.let(OffsetDateTime::parse) }.maxOrNull()?.atZoneSameInstant(zone())?.toLocalDate(),
        update = update,
    )

    private companion object {
        const val SETTINGS = "/api/v1/runtime/settings"
        const val DAY_HOURS = 24
        const val WEEK_HOURS = 7 * DAY_HOURS
    }
}
