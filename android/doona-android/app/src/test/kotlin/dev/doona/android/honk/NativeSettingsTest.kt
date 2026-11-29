package dev.doona.android.honk

import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.model.RvGeoInterval
import dev.doona.android.feature.model.RvGeoUpdate
import dev.doona.android.feature.settings.RvLogLevel
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import kotlin.time.Duration.Companion.seconds

/** Response bodies are the examples of honk's native API contract (`native_api_openapi.yaml`), as in [SettingsHonk]. */
class NativeSettingsTest {
    private val api = SettingsHonk()
    private val utc = NativeSettings(api) { ZoneId.of("UTC") }

    @Test
    fun theDateIsTheNewestLoadedFilesDayInThePhonesZone() {
        api.on("GET", "/api/v1/geodata", 200, SettingsHonk.geoData(modified = "2026-08-14T23:30:00Z"))

        assertEquals(LocalDate.of(2026, 8, 14), utc.geoData().date)
        assertEquals(LocalDate.of(2026, 8, 15), NativeSettings(api) { ZoneId.of("Australia/Melbourne") }.geoData().date)
        assertEquals(RvGeoUpdate.Idle, utc.geoData().update)
    }

    @Test
    fun honksLastFailedAttemptShowsAsAFailureAndAnUpdateUnderWayAsOne() {
        api.on("GET", "/api/v1/geodata", 200, SettingsHonk.geoData(error = SettingsHonk.GEODATA_ERROR))
        assertEquals(RvGeoUpdate.Failed, utc.geoData().update)

        api.now("GET", "/api/v1/geodata", 200, RUNNING)
        assertEquals(RvGeoUpdate.Updating, utc.geoData().update)
    }

    @Test
    fun anUpdateFollowsItsOperationAndSeesTheReplacedFileWithoutAStatusStore() = runTest {
        val replaced = Json.parseToJsonElement(SettingsHonk.geoData(modified = "2026-08-15T10:00:08Z").replace("3f5a9c1e", "0a1b2c3d")).jsonObject
        val bare = JsonObject(replaced - listOf("last_checked_at", "last_updated_at", "next_check_at", "last_error")).toString()
        api.on("GET", "/api/v1/geodata", 200, SettingsHonk.GEODATA)
            .on("POST", "/api/v1/geodata/update", 202, SettingsHonk.GEODATA_QUEUED)
            .on("GET", SettingsHonk.GEODATA_OPERATION, 200, SettingsHonk.geoUpdate(status = "running"))
            .on("GET", SettingsHonk.GEODATA_OPERATION, 200, SettingsHonk.geoUpdate(bare))

        val row = utc.updateGeo(1.seconds)

        assertEquals(RvGeoUpdate.Updated, row.update)
        assertEquals(LocalDate.of(2026, 8, 15), row.date)
        assertEquals(listOf("GET /api/v1/geodata", "POST /api/v1/geodata/update", "GET ${SettingsHonk.GEODATA_OPERATION}", "GET ${SettingsHonk.GEODATA_OPERATION}"), api.calls.map { "${it.method} ${it.path}" })
        assertNull(api.calls[1].body)
    }

    @Test
    fun theSameBytesAreLatestAndAFailedOperationIsAFailure() = runTest {
        api.on("GET", "/api/v1/geodata", 200, SettingsHonk.GEODATA)
            .on("POST", "/api/v1/geodata/update", 202, SettingsHonk.GEODATA_QUEUED)
            .on("GET", SettingsHonk.GEODATA_OPERATION, 200, SettingsHonk.geoUpdate())
        assertEquals(RvGeoUpdate.Latest, utc.updateGeo(1.seconds).update)

        val failing = SettingsHonk()
            .on("GET", "/api/v1/geodata", 200, SettingsHonk.GEODATA)
            .on("POST", "/api/v1/geodata/update", 202, SettingsHonk.GEODATA_QUEUED)
            .on("GET", SettingsHonk.GEODATA_OPERATION, 200, SettingsHonk.geoUpdate(status = "failed"))
        assertEquals(RvGeoUpdate.Failed, NativeSettings(failing).updateGeo(1.seconds).update)
    }

    @Test
    fun anUpdateAlreadyRunningIsFollowedUntilHonkReportsNoneAndARefusalThrows() = runTest {
        api.on("GET", "/api/v1/geodata", 200, SettingsHonk.GEODATA)
            .on("GET", "/api/v1/geodata", 200, RUNNING)
            .on("GET", "/api/v1/geodata", 200, SettingsHonk.GEODATA.replace("3f5a9c1e", "0a1b2c3d"))
            .on("POST", "/api/v1/geodata/update", 409, SettingsHonk.GEODATA_IN_FLIGHT)
        assertEquals(RvGeoUpdate.Updated, utc.updateGeo(1.seconds).update)
        assertEquals("read before, while running, after", 3, api.calls.count { it.path == "/api/v1/geodata" })

        val refusing = SettingsHonk()
            .on("GET", "/api/v1/geodata", 200, SettingsHonk.GEODATA)
            .on("POST", "/api/v1/geodata/update", 503, "")
        val thrown = runCatching { NativeSettings(refusing).updateGeo(1.seconds) }.exceptionOrNull()
        assertTrue(thrown is IllegalStateException)
    }

    @Test
    fun onlyExactIntervalsArePresets() {
        val cases = listOf(
            SettingsHonk.RUNTIME_SETTINGS to RvGeoInterval.Daily,
            SettingsHonk.runtimeSettings(hours = 24) to RvGeoInterval.Daily,
            SettingsHonk.runtimeSettings(hours = 24, cron = "0 3 * * 1-5") to RvGeoInterval.Custom,
            SettingsHonk.runtimeSettings(hours = 48) to RvGeoInterval.Custom,
            SettingsHonk.runtimeSettings(hours = 120) to RvGeoInterval.Custom,
            SettingsHonk.runtimeSettings(hours = 168) to RvGeoInterval.Weekly,
            SettingsHonk.runtimeSettings(enabled = false, hours = 24) to RvGeoInterval.Off,
        )
        for ((body, interval) in cases) {
            val honk = SettingsHonk().on("GET", "/api/v1/runtime/settings", 200, body)
            assertEquals(body, interval, NativeSettings(honk).geoInterval())
        }
    }

    @Test
    fun noScheduleWhenHonkReportsNoGeodataSettings() {
        val settings = Json.parseToJsonElement(SettingsHonk.RUNTIME_SETTINGS).jsonObject
        api.on("GET", "/api/v1/runtime/settings", 200, JsonObject(settings - "geodata").toString())

        assertNull(utc.geoInterval())
    }

    @Test
    fun eachChoicePatchesHonksAutomaticUpdate() {
        api.on("PATCH", "/api/v1/runtime/settings", 200, SettingsHonk.RUNTIME_SETTINGS)

        listOf(RvGeoInterval.Off, RvGeoInterval.Daily, RvGeoInterval.Weekly).forEach(utc::setGeoInterval)

        assertEquals(
            listOf(
                """{"geodata":{"auto_update":{"enabled":false}}}""",
                """{"geodata":{"auto_update":{"enabled":true,"interval_hours":24}}}""",
                """{"geodata":{"auto_update":{"enabled":true,"interval_hours":168}}}""",
            ).map(Json::parseToJsonElement),
            api.calls.map { Json.parseToJsonElement(it.body!!) },
        )
    }

    @Test
    fun theSubscriptionSwitchIsHonksOnlyWhileHonkKeepsOne() {
        api.on("GET", "/api/v1/runtime/settings", 200, SettingsHonk.RUNTIME_SETTINGS)
            .on("PATCH", "/api/v1/runtime/settings", 200, SettingsHonk.RUNTIME_SETTINGS)
        assertEquals(true, utc.subscriptionAutoUpdate())
        utc.setSubscriptionAutoUpdate(false)
        assertEquals(Json.parseToJsonElement("""{"subscriptions":{"auto_update":false}}"""), Json.parseToJsonElement(api.calls.last().body!!))

        val settings = Json.parseToJsonElement(SettingsHonk.RUNTIME_SETTINGS).jsonObject
        api.now("GET", "/api/v1/runtime/settings", 200, JsonObject(settings - "subscriptions").toString())
        assertNull("no state database", utc.subscriptionAutoUpdate())
    }

    @Test
    fun theLogLevelIsARuntimePatchAndARefusalThrows() {
        api.on("PATCH", "/api/v1/runtime/settings", 200, SettingsHonk.RUNTIME_SETTINGS)
            .on("PATCH", "/api/v1/runtime/settings", 422, "")

        utc.setLogLevel(RvLogLevel.Debug)

        assertEquals(Json.parseToJsonElement("""{"log":{"level":"debug"}}"""), Json.parseToJsonElement(api.calls.single().body!!))
        val thrown = assertThrows(EngineException::class.java) { utc.setLogLevel(RvLogLevel.Warn) }
        assertEquals(ErrorCode.InvalidArgument, thrown.code)
    }
}

/** `geodata/loaded` while honk runs an update. */
private val RUNNING = SettingsHonk.GEODATA.replace("\"updating\": false", "\"updating\": true")
