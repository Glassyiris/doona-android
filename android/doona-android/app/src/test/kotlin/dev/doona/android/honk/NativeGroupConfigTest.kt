package dev.doona.android.honk

import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A group's policy, `default` and `final` on honk's contract examples for `/groups/{id}` and its `/config`. */
class NativeGroupConfigTest {
    private val honk = FakeHonk().apply {
        on("GET", "/api/v1/groups/group-proxy", 200, HonkFixtures.body("groups/group-proxy"))
        on("PATCH", "/api/v1/groups/group-proxy/config", 202, HonkFixtures.body("group-config/patch-queued"))
        on("GET", "/api/v1/operations/op-01HZX4K8WA", 200, HonkFixtures.body("operations/reload-complete"))
    }

    @Test
    fun aChangeTestsEachOldValueBeforeItReplacesItAndWaitsForTheReload() = runTest {
        val groups = NativeGroupConfig(honk)
        val before = groups.read("group-proxy")
        assertEquals(HonkGroupConfig(HonkGroupPolicy("urltest", "urltest"), HonkGroupOptions(null, "direct", listOf("node-hk-01", "group-jp")), "17", "proxy"), before.copy(capabilities = null))
        assertTrue(before.writes("name") && before.writes("member_ids") && before.writes("exit"))
        groups.write("group-proxy", before, before.copy(policy = HonkGroupPolicy("selector", "selector"), config = before.config.copy(defaultMemberId = "node-hk-01")))
        val patch = honk.calls.single { it.method == "PATCH" }
        val expected = """[{"op":"test","path":"/policy","value":{"kind":"urltest","native":"urltest"}},""" +
            """{"op":"replace","path":"/policy","value":{"kind":"selector","native":"selector"}},""" +
            """{"op":"test","path":"/config/default_member_id","value":null},""" +
            """{"op":"replace","path":"/config/default_member_id","value":"node-hk-01"}]"""
        assertEquals(expected, patch.body)
        assertEquals(mapOf("Content-Type" to "application/json-patch+json", "If-Match" to "\"17\""), patch.headers)
        assertEquals("GET /api/v1/operations/op-01HZX4K8WA", honk.calls.last().let { "${it.method} ${it.path}" })
    }

    @Test
    fun nothingChangedSendsNothingAndAFailedTestOrAStaleRevisionIsAConflict() = runTest {
        val groups = NativeGroupConfig(honk)
        val before = groups.read("group-proxy")
        groups.write("group-proxy", before, before)
        assertTrue(honk.calls.none { it.method == "PATCH" })
        val after = before.copy(config = before.config.copy(finalOutbound = "block"))
        honk.on("PATCH", "/api/v1/groups/group-proxy/config", 409, HonkFixtures.body("errors/state-conflict"))
        assertEquals(ErrorCode.Conflict, (runCatching { groups.write("group-proxy", before, after) }.exceptionOrNull() as EngineException).code)
        honk.on("PATCH", "/api/v1/groups/group-proxy/config", 412, HonkFixtures.body("errors/stale-revision"))
        assertEquals(ErrorCode.Conflict, (runCatching { groups.write("group-proxy", before, after) }.exceptionOrNull() as EngineException).code)
    }

    @Test
    fun aRenameAndDirectMembersAreTestedThenReplacedAndTheWriteReturnsTheRenamedGroupsId() = runTest {
        val groups = NativeGroupConfig(honk)
        val before = groups.read("group-proxy")
        val renamed = HonkFixtures.body("operations/reload-complete").replace("\"kind\": \"reload\"", "\"kind\": \"group_update\"")
            .replace(Regex(""""result": \{[^}]*\}"""), "\"result\": {\"group_id\": \"group-proxy-2\", \"config_revision\": \"18\"}")
        honk.on("GET", "/api/v1/operations/op-01HZX4K8WA", 200, renamed)
        val id = groups.write("group-proxy", before, before.copy(name = "proxy-2", config = before.config.copy(memberIds = listOf("group-jp"), exit = "hk-01")))
        assertEquals("group-proxy-2", id)
        val expected = """[{"op":"test","path":"/name","value":"proxy"},{"op":"replace","path":"/name","value":"proxy-2"},""" +
            """{"op":"test","path":"/config/member_ids","value":["node-hk-01","group-jp"]},""" +
            """{"op":"replace","path":"/config/member_ids","value":["group-jp"]},""" +
            """{"op":"test","path":"/config/exit","value":null},{"op":"replace","path":"/config/exit","value":"hk-01"}]"""
        assertEquals(expected, honk.calls.single { it.method == "PATCH" }.body)
    }
}
