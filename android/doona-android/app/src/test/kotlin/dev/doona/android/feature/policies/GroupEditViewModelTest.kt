package dev.doona.android.feature.policies

import dev.doona.android.engine.ErrorCode
import dev.doona.android.honk.HonkFixtures
import dev.doona.android.honk.HonkGroupOptions
import dev.doona.android.honk.HonkGroupPolicy
import dev.doona.android.honk.PolicyHonkFixtures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The group editor on honk's contract examples: group-proxy, its `/config` PATCH, and the editable config. */
@OptIn(ExperimentalCoroutinesApi::class)
class GroupEditViewModelTest {
    private val io = UnconfinedTestDispatcher()
    private val honk = PolicyHonkFixtures.running().apply {
        on("PATCH", "/api/v1/groups/group-proxy/config", 202, HonkFixtures.body("group-config/patch-queued"))
        on("GET", "/api/v1/operations/op-01HZX4K8WA", 200, HonkFixtures.body("operations/reload-complete"))
    }

    @Before
    fun setUp() = Dispatchers.setMain(io)

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `a restored editor leaves when its group is no longer in the catalog`() = runTest {
        assertTrue(GroupEditViewModel(honk, "obsolete", io = io).uiState.value.done != null)
    }

    @Test
    fun `the editor reads the group, its members and its file, and 套用 patches what changed`() = runTest {
        val external = """{"id":"external","name":"backup","protocol":"trojan","subscription_tag":null,"provider_id":"inline","group_ids":[],"health":[]}"""
        honk.on("GET", "/api/v1/nodes", 200, HonkFixtures.body("nodes/list").replaceFirst("[", "[$external,"))
        val vm = GroupEditViewModel(honk, "group-proxy", io = io)
        val ui = vm.uiState.value
        assertEquals("proxy", ui.draft?.name)
        assertEquals(listOf("node-hk-01" to false, "group-jp" to true), ui.members.map { it.id to it.group })
        assertTrue("backup" in ui.outbounds)
        assertEquals("config.dae", ui.source)
        val draft = checkNotNull(ui.draft)
        vm.change(draft.copy(policy = HonkGroupPolicy("selector", "selector"), config = draft.config.copy(defaultMemberId = "node-hk-01", finalOutbound = "backup")))
        vm.apply()
        advanceUntilIdle()
        assertEquals("group-proxy", vm.uiState.value.done)
        val patch = checkNotNull(honk.calls.single { it.method == "PATCH" }.body)
        assertTrue(patch, patch.contains(""""path":"/policy","value":{"kind":"selector","native":"selector"}"""))
        assertTrue(patch, patch.contains(""""path":"/config/default_member_id","value":"node-hk-01""""))
        assertTrue(patch, patch.contains(""""path":"/config/final_outbound","value":"backup""""))
    }

    @Test
    fun `a stale revision reads the group again before it writes, keeping only what the user changed`() = runTest {
        honk.on("PATCH", "/api/v1/groups/group-proxy/config", 412, HonkFixtures.body("errors/stale-revision"))
        val vm = GroupEditViewModel(honk, "group-proxy", io = io)
        val draft = checkNotNull(vm.uiState.value.draft)
        vm.change(draft.copy(config = draft.config.copy(finalOutbound = "block")))
        vm.apply()
        advanceUntilIdle()
        assertEquals(ErrorCode.Conflict, vm.uiState.value.writeFailure)
        val elsewhere = HonkFixtures.body("groups/group-proxy").replace("\"config_revision\": \"17\"", "\"config_revision\": \"18\"").replace("\"default_member_id\": null", "\"default_member_id\": \"group-jp\"")
        honk.on("GET", "/api/v1/groups/group-proxy", 200, elsewhere)
        vm.retryWrite()
        advanceUntilIdle()
        assertEquals(1, honk.calls.count { it.method == "PATCH" })
        assertEquals(null, vm.uiState.value.writeFailure)
        assertEquals(HonkGroupOptions("group-jp", "block", listOf("node-hk-01", "group-jp")), vm.uiState.value.draft?.config)
        honk.on("PATCH", "/api/v1/groups/group-proxy/config", 202, HonkFixtures.body("group-config/patch-queued"))
        vm.apply()
        advanceUntilIdle()
        assertEquals("group-proxy", vm.uiState.value.done)
        val patch = honk.calls.last { it.method == "PATCH" }
        assertEquals("\"18\"", patch.headers["If-Match"])
        assertEquals("""[{"op":"test","path":"/config/final_outbound","value":"direct"},{"op":"replace","path":"/config/final_outbound","value":"block"}]""", patch.body)
    }

    @Test
    fun `a change honk could not take now is sent again, and a group gone leaves`() = runTest {
        honk.on("PATCH", "/api/v1/groups/group-proxy/config", 503, HonkFixtures.body("errors/temporarily-unavailable"))
        val vm = GroupEditViewModel(honk, "group-proxy", io = io)
        val draft = checkNotNull(vm.uiState.value.draft)
        vm.change(draft.copy(config = draft.config.copy(finalOutbound = "block")))
        vm.apply()
        advanceUntilIdle()
        assertEquals(ErrorCode.Busy, vm.uiState.value.writeFailure)
        honk.on("PATCH", "/api/v1/groups/group-proxy/config", 404, HonkFixtures.body("errors/group-not-found"))
        vm.retryWrite()
        advanceUntilIdle()
        val patches = honk.calls.filter { it.method == "PATCH" }
        assertEquals(listOf(patches[0].body, patches[0].body), patches.map { it.body })
        assertEquals("group-proxy", vm.uiState.value.done)
    }

    @Test
    fun `a passing re-read failure keeps what the user changed, 重試 keeps it over the read, and NotFound leaves the failure page`() = runTest {
        val path = "/api/v1/groups/group-proxy"
        val vm = GroupEditViewModel(honk, "group-proxy", io = io)
        val shown = vm.uiState.value
        val edited = checkNotNull(shown.draft).let { it.copy(config = it.config.copy(finalOutbound = "block")) }
        vm.change(edited)
        honk.on("GET", path, 503, HonkFixtures.body("errors/temporarily-unavailable"))
        vm.retry()
        advanceUntilIdle()
        assertEquals(shown.copy(draft = edited, readFailure = ErrorCode.Busy), vm.uiState.value)
        honk.on("GET", path, 200, HonkFixtures.body("groups/group-proxy"))
        vm.retry()
        advanceUntilIdle()
        assertEquals(edited.config, vm.uiState.value.draft?.config)
        assertEquals(null, vm.uiState.value.readFailure)
        honk.on("GET", path, 404, HonkFixtures.body("errors/group-not-found"))
        vm.retry()
        advanceUntilIdle()
        assertEquals(GroupEditUiState(readFailure = ErrorCode.NotFound), vm.uiState.value)
    }
}
