package dev.doona.android.honk

import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.model.RvGeoKind
import dev.doona.android.feature.model.RvGeoOrigin
import dev.doona.android.feature.model.RvGeoRoute
import dev.doona.android.feature.model.RvGeoUpdate
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import kotlin.time.Duration.Companion.seconds

private const val SETTINGS = "/api/v1/runtime/settings"

/** The GeoIP/GeoSite page's reads and writes against honk's contract examples, as in [NativeSettingsTest]. */
class NativeGeoSourcesTest {
    private val api = SettingsHonk()
    private val utc = NativeSettings(api) { ZoneId.of("UTC") }
    private val capabilities = HonkFixtures.body("capabilities/available")

    @Test
    fun theLoadedFilesCarryTheirSizeChecksumAndSourcesGeoIpFirst() {
        api.on("GET", "/api/v1/geodata", 200, SettingsHonk.GEODATA).on("GET", "/api/v1/capabilities", 200, capabilities)

        val details = utc.geoDetails()

        assertEquals(listOf(RvGeoKind.GeoIp, RvGeoKind.GeoSite), details.files.map { it.kind })
        val geoip = details.files.first()
        assertEquals(17_406_771L, geoip.size)
        assertEquals(true, geoip.verified)
        assertEquals(LocalDate.of(2026, 8, 14), geoip.date)
        assertEquals("https://raw.githubusercontent.com/MetaCubeX/meta-rules-dat/release/geoip.dat", geoip.source)
        val geosite = details.files.last()
        assertEquals("https://fastly.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/geosite.dat", geosite.fetched)
        assertEquals(1_786_763_560_000L, details.checkedAt)
        assertEquals(1_786_676_400_000L, details.updatedAt)
        assertNull(details.error)
        assertFalse(details.updating)
        assertTrue(details.canUpdate)
    }

    @Test
    fun anUpdateUnderWayAndHonksLeaveToUpdateAreRead() {
        api.on("GET", "/api/v1/geodata", 200, SettingsHonk.GEODATA.replace("\"updating\": false", "\"updating\": true"))
            .on("GET", "/api/v1/capabilities", 200, capabilities.replace("\"can_update\": true", "\"can_update\": false"))

        val details = utc.geoDetails()

        assertTrue(details.updating)
        assertFalse(details.canUpdate)
    }

    @Test
    fun aFileHonkDidNotDownloadHasNoFetchedAddressAndAFailedAttemptNamesItsCode() {
        val loaded = Json.parseToJsonElement(SettingsHonk.geoData(error = SettingsHonk.GEODATA_ERROR)).jsonObject
        val bare = loaded.getValue("assets").jsonArray.map { JsonObject(it.jsonObject - listOf("fetched_url_redacted", "verified", "download_route")) }
        api.on("GET", "/api/v1/geodata", 200, JsonObject(loaded + ("assets" to JsonArray(bare))).toString()).on("GET", "/api/v1/capabilities", 200, capabilities)

        val details = utc.geoDetails()

        assertNull(details.files.first().fetched)
        assertNull(details.files.first().verified)
        assertEquals("download_failed", details.error)
    }

    @Test
    fun theSourcesAreHonksListsOriginRouteAndTheMostItTakes() = runTest {
        api.on("GET", SETTINGS, 200, SettingsHonk.RUNTIME_SETTINGS).on("GET", "/api/v1/capabilities", 200, HonkFixtures.body("capabilities/available"))

        val sources = checkNotNull(utc.geoSources())

        assertEquals(RvGeoOrigin.Default, sources.origin)
        assertEquals(listOf("https://raw.githubusercontent.com/MetaCubeX/meta-rules-dat/release/geoip.dat", "https://fastly.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/geoip.dat"), sources.geoip)
        assertEquals(2, sources.geosite.size)
        assertEquals(4, sources.max)
        assertEquals(RvGeoRoute.Routing, sources.route)
        assertNull(sources.group)
        api.now("GET", SETTINGS, 200, SettingsHonk.RUNTIME_SETTINGS.replace("\"source\": \"default\"", "\"source\": \"override\""))
        assertEquals(RvGeoOrigin.Custom, utc.geoSources()?.origin)
        api.now("GET", SETTINGS, 200, SettingsHonk.RUNTIME_SETTINGS.replace("\"source\": \"default\"", "\"source\": \"config\""))
        assertEquals(RvGeoOrigin.Config, utc.geoSources()?.origin)
    }

    @Test
    fun honkWithoutConfigurableSourcesGivesNone() = runTest {
        val settings = Json.parseToJsonElement(SettingsHonk.RUNTIME_SETTINGS).jsonObject
        api.on("GET", SETTINGS, 200, JsonObject(settings - "geodata").toString()).on("GET", "/api/v1/capabilities", 200, HonkFixtures.body("capabilities/available"))
        assertNull(utc.geoSources())

        api.now("GET", SETTINGS, 200, SettingsHonk.RUNTIME_SETTINGS)
            .now("GET", "/api/v1/capabilities", 200, HonkFixtures.body("capabilities/available").replace("\"configurable_sources\": true", "\"configurable_sources\": false"))
        assertNull(utc.geoSources())
    }

    @Test
    fun savingSendsOnlyTheListsGivenInOrderAndResetSendsNull() = runTest {
        api.on("PATCH", SETTINGS, 200, SettingsHonk.RUNTIME_SETTINGS)

        utc.setGeoSources(listOf("https://a.example/geoip.dat", "https://b.example/geoip.dat"), null)
        utc.setGeoSources(geosite = listOf("https://a.example/geosite.dat"))
        utc.setGeoSources(listOf("https://c.example/geoip.dat"), listOf("https://c.example/geosite.dat"))
        utc.resetGeoSources()

        val bodies = api.calls.map { Json.parseToJsonElement(it.body!!) }
        assertEquals(Json.parseToJsonElement("""{"geodata":{"geoip":{"urls":["https://a.example/geoip.dat","https://b.example/geoip.dat"]}}}"""), bodies[0])
        assertEquals(Json.parseToJsonElement("""{"geodata":{"geosite":{"urls":["https://a.example/geosite.dat"]}}}"""), bodies[1])
        assertEquals(Json.parseToJsonElement("""{"geodata":{"geoip":{"urls":["https://c.example/geoip.dat"]},"geosite":{"urls":["https://c.example/geosite.dat"]}}}"""), bodies[2])
        assertEquals(Json.parseToJsonElement("""{"geodata":null}"""), bodies[3])
    }

    @Test
    fun resettingTellsTheHostToPlanItsChecksAgainButSavingDoesNot() = runTest {
        api.on("PATCH", SETTINGS, 200, SettingsHonk.RUNTIME_SETTINGS)
        var changed = 0
        val settings = NativeSettings(api, { changed++ }) { ZoneId.of("UTC") }

        settings.setGeoSources(listOf("https://a.example/geoip.dat"), null)
        assertEquals(0, changed)

        settings.resetGeoSources()
        assertEquals(1, changed)
    }

    @Test
    fun aRefusedPatchCarriesHonksMessageAndAConflictIsOneToReadAgainFor() = runTest {
        api.on("PATCH", SETTINGS, 400, """{"error":{"code":"invalid_request","message":"geodata.geoip.urls[1] repeats an earlier URL."},"request_id":"r1"}""")
            .on("PATCH", SETTINGS, 409, """{"error":{"code":"state_conflict","message":"A group is gone."},"request_id":"r2"}""")

        val invalid = runCatching { utc.setGeoSources(listOf("a"), listOf("b")) }.exceptionOrNull() as EngineException
        assertEquals(ErrorCode.InvalidArgument, invalid.code)
        assertEquals("geodata.geoip.urls[1] repeats an earlier URL.", invalid.nativeMessage)

        val conflict = runCatching { utc.resetGeoSources() }.exceptionOrNull() as EngineException
        assertEquals(ErrorCode.Conflict, conflict.code)
        assertNull(conflict.nativeMessage)
    }

    @Test
    fun watchingNeverAsksHonkForAnUpdateWhetherOneRunsOrNot() = runTest {
        api.on("GET", "/api/v1/geodata", 200, SettingsHonk.GEODATA)
        assertEquals(RvGeoUpdate.Idle, utc.watchGeo(1.seconds).update)

        val running = SettingsHonk.GEODATA.replace("\"updating\": false", "\"updating\": true")
        api.now("GET", "/api/v1/geodata", 200, running).on("GET", "/api/v1/geodata", 200, SettingsHonk.GEODATA)
        assertEquals(RvGeoUpdate.Latest, utc.watchGeo(1.seconds).update)

        assertTrue(api.calls.none { it.method == "POST" })
    }
}
