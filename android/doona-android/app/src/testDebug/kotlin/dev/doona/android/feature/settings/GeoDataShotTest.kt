package dev.doona.android.feature.settings

import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.v2.createComposeRule
import dev.doona.android.engine.Status
import dev.doona.android.engine.fake.FakeEngine
import dev.doona.android.feature.model.RvGeoKind
import dev.doona.android.honk.HonkFixtures
import dev.doona.android.honk.NativeSettings
import dev.doona.android.honk.SettingsHonk
import dev.doona.android.prototype.rv.RV_FS200
import dev.doona.android.prototype.rv.Utc
import dev.doona.android.prototype.rv.rvAnimatorScale
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.putJsonArray
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.ZoneId

/**
 * GeoIP/GeoSite (`app-rv-settings-geodata*`) as the app builds it, over honk's contract examples, each whole, light and
 * dark and at font scale 2: honk's built-in sources, a user's own sources through a group with three addresses for
 * GeoSite, and the error state, where the last update failed and honk refused a save with its words. The windows are
 * taller than the page (its height was not measured where these were written), so a golden ends in empty page
 * background until the windows are cut to the page's height.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class GeoDataShotTest {
    @get:Rule
    val utc = Utc()

    @get:Rule
    val compose = createComposeRule()

    @After
    fun restoreScale() = rvAnimatorScale(1f)

    @Test
    @Config(qualifiers = DEFAULT)
    fun defaultLight() = compose.app("settings-geodata", dark = false, whole = true) { GeoDataPage(remember { geoPage(geoDefaults()) }, onBack = {}) }

    @Test
    @Config(qualifiers = DEFAULT)
    fun defaultDark() = compose.app("settings-geodata", dark = true, whole = true) { GeoDataPage(remember { geoPage(geoDefaults()) }, onBack = {}) }

    @Test
    @Config(qualifiers = DEFAULT_FS200)
    fun defaultFs200() = compose.app("settings-geodata", fontScale = RV_FS200, whole = true) { GeoDataPage(remember { geoPage(geoDefaults()) }, onBack = {}) }

    @Test
    @Config(qualifiers = CUSTOM)
    fun customLight() = compose.app("settings-geodata-custom", dark = false, whole = true) { GeoDataPage(remember { geoPage(geoCustom()) }, onBack = {}) }

    @Test
    @Config(qualifiers = CUSTOM)
    fun customDark() = compose.app("settings-geodata-custom", dark = true, whole = true) { GeoDataPage(remember { geoPage(geoCustom()) }, onBack = {}) }

    @Test
    @Config(qualifiers = CUSTOM_FS200)
    fun customFs200() = compose.app("settings-geodata-custom", fontScale = RV_FS200, whole = true) { GeoDataPage(remember { geoPage(geoCustom()) }, onBack = {}) }

    @Test
    @Config(qualifiers = ERROR)
    fun errorLight() = compose.app("settings-geodata-error", dark = false, whole = true) { GeoDataPage(remember { refusedSave() }, onBack = {}) }

    @Test
    @Config(qualifiers = ERROR)
    fun errorDark() = compose.app("settings-geodata-error", dark = true, whole = true) { GeoDataPage(remember { refusedSave() }, onBack = {}) }

    @Test
    @Config(qualifiers = ERROR_FS200)
    fun errorFs200() = compose.app("settings-geodata-error", fontScale = RV_FS200, whole = true) { GeoDataPage(remember { refusedSave() }, onBack = {}) }
}

private const val DEFAULT = "+h2639dp"
private const val CUSTOM = "+h2580dp"
private const val ERROR = "+h2976dp"
private const val DEFAULT_FS200 = "+h3616dp"
private const val CUSTOM_FS200 = "+h3436dp"
private const val ERROR_FS200 = "+h4095dp"

/** The page's ViewModel over [honk] with the VPN up, the days read in UTC. */
private fun geoPage(honk: SettingsHonk) = GeoDataViewModel(FakeEngine(Status.Running(0)), NativeSettings(honk) { ZoneId.of("UTC") }, Dispatchers.Unconfined)

/** honk as the contract's examples have it: built-in addresses, downloads through the routing rules, the last update fine. */
private fun geoDefaults() = SettingsHonk.running().on("GET", "/api/v1/capabilities", 200, HonkFixtures.body("capabilities/available"))

/** The user's own addresses (`override`), GeoSite with three, downloads through the group `group-proxy`. */
private fun geoCustom(): SettingsHonk {
    val current = Json.parseToJsonElement(SettingsHonk.RUNTIME_SETTINGS).jsonObject
    val geodata = current.getValue("geodata").jsonObject
    val own = JsonObject(
        geodata + mapOf(
            "source" to JsonPrimitive("override"),
            "geoip" to urls("https://cdn.example.org/rules/geoip.dat"),
            "geosite" to urls(
                "https://cdn.example.org/rules/geosite.dat",
                "https://mirror.example.net/meta-rules-dat/release/geosite.dat",
                "https://raw.githubusercontent.com/MetaCubeX/meta-rules-dat/release/geosite.dat",
            ),
            "download" to JsonObject(mapOf("route" to JsonPrimitive("group"), "group_id" to JsonPrimitive("group-proxy"))),
        ),
    )
    return geoDefaults().now("GET", "/api/v1/runtime/settings", 200, JsonObject(current + ("geodata" to own)).toString())
}

private fun urls(vararg addresses: String) = buildJsonObject { putJsonArray("urls") { addresses.forEach { add(it) } } }

/** The last update failed, and a save of one more GeoIP address was refused with honk's message. */
private fun refusedSave(): GeoDataViewModel {
    val honk = geoDefaults()
        .now("GET", "/api/v1/geodata", 200, SettingsHonk.geoData(error = SettingsHonk.GEODATA_ERROR))
        .now("PATCH", "/api/v1/runtime/settings", 400, """{"error":{"code":"invalid_request","message":"geodata.geoip.urls[2] must not point at a private address."},"request_id":"r1"}""")
    return geoPage(honk).apply {
        adding(GeoAdding(RvGeoKind.GeoIp, "https://192.168.1.2/geoip.dat"))
        add()
        save()
    }
}
