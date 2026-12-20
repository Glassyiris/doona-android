package dev.doona.android.honk

import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import org.junit.Assert.assertEquals
import org.junit.Test

/** honk's refusals that say neither "busy" nor "internal": the bodies are the shapes honk b17561d6e sends. */
class NativeCallsTest {
    private val fake = FakeHonk()

    @Test
    fun honksRefusalsSayWhatHappened() {
        fake.on("DELETE", "/api/v1/nodes/n1", 409, error("state_conflict", """{"groups":["g1"],"chains":["c1"]}"""))
        fake.on("DELETE", "/api/v1/nodes/n2", 409, error("state_conflict", """{"groups":[]}"""))
        fake.on("POST", "/api/v1/nodes", 403, error("permission_denied", """{"reason":"listener_secret_in_content","written":false}"""))
        fake.on("PUT", "/api/v1/config/sources/main", 403, error("permission_denied", """{"reason":"listener_settings_changed"}"""))
        fake.on("GET", "/api/v1/nodes", 503, error("snapshot_unavailable"))
        fake.on("GET", "/api/v1/rules", 503, error("snapshot_unavailable"))
        fake.on("GET", "/api/v1/x-honk/config/revisions", 503, error("temporarily_unavailable", """{"stage":"store"}"""))
        fake.on("PUT", "/api/v1/groups/g1/selection", 503, error("temporarily_unavailable"))
        fake.on("POST", "/api/v1/routing/trace", 429, error("rate_limited"))

        assertEquals(ErrorCode.InUse to listOf("g1", "c1"), failure("DELETE", "/api/v1/nodes/n1"))
        assertEquals(ErrorCode.Busy to emptyList<String>(), failure("DELETE", "/api/v1/nodes/n2"))
        assertEquals(ErrorCode.SecretInContent to emptyList<String>(), failure("POST", "/api/v1/nodes"))
        assertEquals(ErrorCode.Refused to emptyList<String>(), failure("PUT", "/api/v1/config/sources/main"))
        assertEquals(ErrorCode.ListTooLarge to emptyList<String>(), failure("GET", "/api/v1/nodes"))
        assertEquals(ErrorCode.ReadFailed to emptyList<String>(), failure("GET", "/api/v1/rules"))
        assertEquals(ErrorCode.ReadFailed to emptyList<String>(), failure("GET", "/api/v1/x-honk/config/revisions"))
        assertEquals(ErrorCode.Busy to emptyList<String>(), failure("PUT", "/api/v1/groups/g1/selection"))
        assertEquals(ErrorCode.RateLimited to emptyList<String>(), failure("POST", "/api/v1/routing/trace"))
    }

    @Test
    fun aTunOptionARunningRefreshAndAHalfWrittenFileReadAsThemselves() {
        val diagnostics = """{"diagnostics":[{"level":"error","source_id":"main","line":2,"column":3,"span":null,"code":"unsupported-embedded-tun-setting","message":"m"}]}"""
        fake.on("PUT", "/api/v1/config/sources/main", 422, error("unsupported_value", diagnostics))
        fake.on("PUT", "/api/v1/config/sources/nodes", 422, error("unsupported_value", diagnostics.replace("unsupported-embedded-tun-setting", "parse-error")))
        fake.on("POST", "/api/v1/providers/s1/refresh", 409, error("state_conflict", """{"operation_id":"op-1"}"""))
        fake.on("POST", "/api/v1/config/sources", 503, error("temporarily_unavailable", """{"stage":"partial_replace","written":true,"committed":false}"""))

        assertEquals(ErrorCode.TunSetting to emptyList<String>(), failure("PUT", "/api/v1/config/sources/main"))
        assertEquals(ErrorCode.InvalidArgument to emptyList<String>(), failure("PUT", "/api/v1/config/sources/nodes"))
        val refresh = runCatching { fake.expect("POST", "/api/v1/providers/s1/refresh") }.exceptionOrNull() as EngineException
        assertEquals(ErrorCode.Busy to "op-1", refresh.code to refresh.operationId)
        assertEquals(ErrorCode.Unconfirmed to emptyList<String>(), failure("POST", "/api/v1/config/sources"))
    }

    @Test
    fun aSettingThatNeedsARestartIsNamedByItsStructuredField() {
        val restart = """{"diagnostics":[{"level":"error","source_id":"main","line":null,"column":null,"span":null,"code":"restart-required","field":"assets.geodata","message":"Changing assets.geodata requires restarting honk"}]}"""
        fake.on("PUT", "/api/v1/config/sources/main", 422, error("unsupported_value", restart))
        val named = runCatching { fake.expect("PUT", "/api/v1/config/sources/main") }.exceptionOrNull() as EngineException
        assertEquals(ErrorCode.InvalidArgument to "assets.geodata", named.code to named.restartSetting)
        // Without structured field, no regex scraping is attempted.
        val withoutField = """{"diagnostics":[{"level":"error","source_id":"main","line":null,"column":null,"span":null,"code":"restart-required","message":"Changing assets.geodata requires restarting honk"}]}"""
        fake.on("PUT", "/api/v1/config/sources/nodes", 422, error("unsupported_value", withoutField))
        val unnamed = runCatching { fake.expect("PUT", "/api/v1/config/sources/nodes") }.exceptionOrNull() as EngineException
        assertEquals(null, unnamed.restartSetting)
    }

    @Test
    fun http413MapsToRequestTooLarge() {
        fake.on("POST", "/api/v1/probes", 413, error("request_too_large", """{"group_id":"g-big","group_name":"big","max_results":256}"""))
        val oversized = runCatching { fake.expect("POST", "/api/v1/probes") }.exceptionOrNull() as EngineException
        assertEquals(ErrorCode.RequestTooLarge, oversized.code)
    }

    @Test
    fun http422DiagnosticMessagePopulatesEngineExceptionNativeMessage() {
        val message = "replace datapath.backend with datapath { tun {} }"
        val diagnostics = """{"diagnostics":[{"level":"error","source_id":"main","line":2,"column":3,"span":null,"code":"removed-datapath-setting","message":"$message"}]}"""
        fake.on("PUT", "/api/v1/config/sources/main", 422, error("config_invalid", diagnostics))
        val rejected = runCatching { fake.expect("PUT", "/api/v1/config/sources/main") }.exceptionOrNull() as EngineException
        assertEquals(ErrorCode.InvalidArgument, rejected.code)
        assertEquals(message, rejected.nativeMessage)
    }

    private fun failure(method: String, path: String): Pair<ErrorCode, List<String>> {
        val error = runCatching { fake.expect(method, path) }.exceptionOrNull() as EngineException
        return error.code to error.users
    }

    private fun error(code: String, details: String = "null") =
        """{"error":{"code":"$code","message":"m","details":$details},"request_id":"request-1"}"""
}
