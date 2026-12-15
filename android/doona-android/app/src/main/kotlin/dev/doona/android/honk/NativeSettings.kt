package dev.doona.android.honk

import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.model.RvGeoData
import dev.doona.android.feature.model.RvGeoDetails
import dev.doona.android.feature.model.RvGeoFile
import dev.doona.android.feature.model.RvGeoInterval
import dev.doona.android.feature.model.RvGeoKind
import dev.doona.android.feature.model.RvGeoOrigin
import dev.doona.android.feature.model.RvGeoRoute
import dev.doona.android.feature.model.RvGeoSources
import dev.doona.android.feature.model.RvGeoUpdate
import dev.doona.android.feature.settings.RvLogLevel
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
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
    /** One write of the download sources and one read of them at a time, so a page opened again waits for a save its predecessor left in flight. */
    private val geoWrites = Mutex()

    /**
     * The loaded data's date, null when honk reports none; [RvGeoUpdate.Updating] while honk runs an update, asked here
     * or scheduled, and [RvGeoUpdate.Failed], with honk's error code, while honk's last attempt failed.
     */
    fun geoData(): RvGeoData = api.geoData().let {
        it.toRv(
            when {
                it.updating -> RvGeoUpdate.Updating
                it.lastError != null -> RvGeoUpdate.Failed
                else -> RvGeoUpdate.Idle
            },
            it.lastError,
        )
    }

    /**
     * Asks honk to update the data and follows the operation honk accepted to its end: failed, a replaced file
     * ([RvGeoUpdate.Updated]) or the same bytes ([RvGeoUpdate.Latest]). An update honk is already running (409) names
     * no operation, so it is followed by reading the data every [poll] until honk no longer reports one `updating`; any
     * other refusal throws.
     */
    suspend fun updateGeo(poll: Duration): RvGeoData = updateGeo(api.geoData(), poll)

    /**
     * Follows the update honk runs, reading the data every [poll] until it ends, and never asks for one: what a page does
     * on opening, where nobody pressed 更新. With none running it answers the data as it stands, [RvGeoUpdate.Idle] or
     * [RvGeoUpdate.Failed].
     */
    suspend fun watchGeo(poll: Duration): RvGeoData {
        val before = api.geoData()
        if (before.updating) return followGeoUpdate(before, poll)
        return before.toRv(if (before.lastError != null) RvGeoUpdate.Failed else RvGeoUpdate.Idle, before.lastError)
    }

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
                operation.error ?: now.lastError,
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
                now.lastError,
            )
        }
    }

    /**
     * The loaded files and the last update attempt, the files' days in the phone's zone; whether an update runs now, and
     * whether honk takes an update request (`resources.geodata.can_update`).
     */
    fun geoDetails(): RvGeoDetails = geoFiles().copy(canUpdate = geoCanUpdate())

    /** [geoDetails] without the capability query, so a failed query leaves the files readable: [RvGeoDetails.canUpdate] is false until [geoCanUpdate] says otherwise. */
    fun geoFiles(): RvGeoDetails = api.geoData().let { data ->
        RvGeoDetails(
            files = data.assets.mapNotNull { asset -> geoKind(asset.kind)?.let { asset.toFile(it) } }.sortedBy { it.kind },
            checkedAt = data.lastCheckedAt?.let { epochMillis(it) },
            updatedAt = data.lastUpdatedAt?.let { epochMillis(it) },
            error = data.lastError?.code,
            updating = data.updating,
            canUpdate = false,
        )
    }

    /** Whether honk takes an update request at all (`resources.geodata.can_update`). */
    fun geoCanUpdate(): Boolean = api.capabilities().flag("geodata", "can_update")

    /**
     * The download addresses honk uses for each file, where they come from and how many it takes; null when honk keeps
     * no such settings (they are absent from its runtime settings, or its capabilities give no address limit). It waits
     * for a [setGeoSources] or [resetGeoSources] still in flight, so a read never shows the lists before that write.
     */
    suspend fun geoSources(): RvGeoSources? = geoWrites.withLock { readGeoSources() }

    private fun readGeoSources(): RvGeoSources? {
        val geodata = settings().geodata ?: return null
        val origin = geoOrigin(geodata.source) ?: return null
        val max = api.capabilities().takeIf { it.flag("geodata", "configurable_sources") }?.number("geodata", "max_urls") ?: return null
        val download = geodata.download
        return RvGeoSources(
            origin = origin,
            geoip = geodata.geoip?.urls ?: return null,
            geosite = geodata.geosite?.urls ?: return null,
            max = max,
            route = download?.route?.let { geoRoute(it) },
            group = download?.groupId,
        )
    }

    /**
     * Sets the download addresses of the files given, each list in fallback order; honk keeps them as an override and
     * downloads nothing. A list left null stays as it is: honk overrides only the lists the patch names. A 409 (a download
     * group that is gone) is [ErrorCode.Conflict].
     */
    suspend fun setGeoSources(geoip: List<String>? = null, geosite: List<String>? = null) {
        require(geoip != null || geosite != null) { "No list to set" }
        geoWrites.withLock {
            patch(
                buildJsonObject {
                    putJsonObject("geodata") {
                        geoip?.let { urls -> putJsonObject("geoip") { putJsonArray("urls") { urls.forEach { add(it) } } } }
                        geosite?.let { urls -> putJsonObject("geosite") { putJsonArray("urls") { urls.forEach { add(it) } } } }
                    }
                },
                ErrorCode.Conflict,
            )
        }
    }

    /**
     * Removes every geodata override and file value, so honk's built-in addresses and defaults apply again: the URL lists,
     * the automatic update, the download route and the checksum check. The schedule may change with them, so the host
     * plans its checks again.
     */
    suspend fun resetGeoSources() {
        geoWrites.withLock { patch(buildJsonObject { put("geodata", JsonNull) }, ErrorCode.Conflict) }
        onGeoScheduleChanged()
    }

    fun geoSchedule(): GeoDataAutoUpdate? = settings().geodata?.autoUpdate

    /**
     * honk's automatic update as 自動更新's choice: off; 每天 for honk's default cron or 24 hours; 每週 for 168 hours;
     * 自訂 for any other cron or interval. Null when honk reports no schedule.
     */
    fun geoInterval(auto: GeoDataAutoUpdate? = geoSchedule()): RvGeoInterval? {
        if (auto == null) return null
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
    fun subscriptionAutoUpdate(): Boolean? = settings().subscriptions?.autoUpdate

    fun settings(): RuntimeSettings = api.read("GET", SETTINGS, RuntimeSettings.serializer())

    /** Turns honk's scheduled subscription fetches on or off; honk keeps the choice in its state database. */
    fun setSubscriptionAutoUpdate(on: Boolean) = patch(buildJsonObject { putJsonObject("subscriptions") { put("auto_update", on) } })

    /** The level honk logs at and its override's version; null when honk reports no log settings. */
    fun logSettings(): LogSettings? = api.read("GET", SETTINGS, RuntimeSettings.serializer()).log

    /**
     * Sets the runtime log level and returns the override's version. With [ifMatch], honk changes the level only
     * while that override still stands. A newer override or configuration activation fails with [ErrorCode.Conflict].
     */
    fun overrideLogLevel(level: RvLogLevel, ifMatch: String? = null): String? {
        val body = buildJsonObject { putJsonObject("log") { put("level", level.name.lowercase()) } }.toString()
        val headers = ifMatch?.let { mapOf("If-Match" to "\"$it\"") }.orEmpty()
        val reply = api.expect("PATCH", SETTINGS, body, ErrorCode.Conflict, headers)
        return nativeJson.decodeFromString(RuntimeSettings.serializer(), reply).log?.levelVersion
    }

    private fun patch(body: JsonObject, conflict: ErrorCode = ErrorCode.Busy) {
        api.expect("PATCH", SETTINGS, body.toString(), conflict)
    }

    /** The newest loaded file's day in the phone's zone, as the row shows a calendar day. */
    private fun GeoData.toRv(update: RvGeoUpdate, error: SafeError?) = RvGeoData(
        date = assets.mapNotNull { it.modifiedAt?.let(OffsetDateTime::parse) }.maxOrNull()?.atZoneSameInstant(zone())?.toLocalDate(),
        update = update,
        reason = error?.code?.takeIf { update == RvGeoUpdate.Failed },
    )

    private fun GeoAsset.toFile(kind: RvGeoKind) = RvGeoFile(
        kind = kind,
        date = modifiedAt?.let(OffsetDateTime::parse)?.atZoneSameInstant(zone())?.toLocalDate(),
        size = sizeBytes?.toLongOrNull(),
        verified = verified,
        source = sourceRedacted,
        fetched = fetchedUrlRedacted,
    )

    private fun epochMillis(time: String): Long = OffsetDateTime.parse(time).toInstant().toEpochMilli()

    private fun geoKind(kind: String): RvGeoKind? = when (kind) {
        "geoip" -> RvGeoKind.GeoIp
        "geosite" -> RvGeoKind.GeoSite
        else -> null
    }

    private fun geoOrigin(source: String?): RvGeoOrigin? = when (source) {
        "default" -> RvGeoOrigin.Default
        "config" -> RvGeoOrigin.Config
        "override" -> RvGeoOrigin.Custom
        else -> null
    }

    private fun geoRoute(route: String): RvGeoRoute? = when (route) {
        "routing" -> RvGeoRoute.Routing
        "group" -> RvGeoRoute.Group
        "direct" -> RvGeoRoute.Direct
        else -> null
    }

    private companion object {
        const val SETTINGS = "/api/v1/runtime/settings"
        const val DAY_HOURS = 24
        const val WEEK_HOURS = 7 * DAY_HOURS
    }
}
