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
        fake.on("GET", "/api/v1/nodes", 503, error("snapshot_unavailable"))
        fake.on("GET", "/api/v1/rules", 503, error("snapshot_unavailable"))
        fake.on("GET", "/api/v1/x-honk/config/revisions", 503, error("temporarily_unavailable", """{"stage":"store"}"""))
        fake.on("PUT", "/api/v1/groups/g1/selection", 503, error("temporarily_unavailable"))

        assertEquals(ErrorCode.InUse to listOf("g1", "c1"), failure("DELETE", "/api/v1/nodes/n1"))
        assertEquals(ErrorCode.Busy to emptyList<String>(), failure("DELETE", "/api/v1/nodes/n2"))
        assertEquals(ErrorCode.SecretInContent to emptyList<String>(), failure("POST", "/api/v1/nodes"))
        assertEquals(ErrorCode.ListTooLarge to emptyList<String>(), failure("GET", "/api/v1/nodes"))
        assertEquals(ErrorCode.ReadFailed to emptyList<String>(), failure("GET", "/api/v1/rules"))
        assertEquals(ErrorCode.ReadFailed to emptyList<String>(), failure("GET", "/api/v1/x-honk/config/revisions"))
        assertEquals(ErrorCode.Busy to emptyList<String>(), failure("PUT", "/api/v1/groups/g1/selection"))
    }

    private fun failure(method: String, path: String): Pair<ErrorCode, List<String>> {
        val error = runCatching { fake.expect(method, path) }.exceptionOrNull() as EngineException
        return error.code to error.users
    }

    private fun error(code: String, details: String = "null") =
        """{"error":{"code":"$code","message":"m","details":$details},"request_id":"request-1"}"""
}
