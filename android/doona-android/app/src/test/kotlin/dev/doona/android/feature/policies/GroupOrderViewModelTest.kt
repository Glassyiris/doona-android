package dev.doona.android.feature.policies

import dev.doona.android.R
import dev.doona.android.engine.ErrorCode
import dev.doona.android.engine.fake.rvSampleEngine
import dev.doona.android.honk.HonkFixtures
import dev.doona.android.honk.PolicyHonkFixtures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * The groups card's move and remove on honk serving the RV sample, its file's groups named as `GET /groups` names them
 * ([PolicyHonkFixtures.namedGroups]): a move writes the group's block next to the one it passed, and a group whose lines
 * hold other code, or a move into another file, is refused before honk sees it (as3-01).
 */
class GroupOrderViewModelTest {
    private val honk = PolicyHonkFixtures.rvSample().apply {
        on("GET", "/api/v1/config", 200, PolicyHonkFixtures.namedGroups())
        on("PUT", "/api/v1/config/sources/source-main", 202, HonkFixtures.body("config-replace/queued"))
        on("GET", "/api/v1/operations/op-config-01", 200, HonkFixtures.body("operations/reload-complete"))
    }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `a group dropped below the one it passed is written after it, its lines whole`() = runTest {
        val vm = loaded()
        vm.moveGroup("g-HK", "g-JP")
        advanceUntilIdle()
        assertNull(vm.uiState.value.failure)
        assertEquals(listOf("Proxy", "Auto", "Streaming", "AI", "TW", "JP", "HK", "sg", "US", "kr"), order(replaced()!!))
        assertEquals("only the order changed", content().lines().sorted(), replaced()!!.lines().sorted())
    }

    @Test
    fun `a group dropped above the one it passed is written before it`() = runTest {
        val vm = loaded()
        vm.moveGroup("g-US", "g-HK")
        advanceUntilIdle()
        assertNull(vm.uiState.value.failure)
        assertEquals(listOf("Proxy", "Auto", "Streaming", "AI", "US", "HK", "TW", "JP", "sg", "kr"), order(replaced()!!))
    }

    @Test
    fun `a group still removes alone`() = runTest {
        val vm = loaded()
        vm.removeGroup("g-US")
        advanceUntilIdle()
        assertNull(vm.uiState.value.failure)
        assertEquals(listOf("Proxy", "Auto", "Streaming", "AI", "HK", "TW", "JP", "sg", "kr"), order(replaced()!!))
    }

    @Test
    fun `a group closing on the line another opens is neither removed nor moved, nor moved past`() = runTest {
        serve(PolicyHonkFixtures.namedGroups({ it.replace("        policy: score\n    }\n    TW {", "        policy: score\n    } TW {") }))
        val vm = loaded()
        vm.removeGroup("g-HK")
        advanceUntilIdle()
        assertEquals(PolicyFailure(PolicyAction.RemoveGroup, ErrorCode.Internal, R.string.rv_group_shared_line), vm.uiState.value.failure)
        vm.moveGroup("g-HK", "g-JP")
        advanceUntilIdle()
        assertEquals(PolicyFailure(PolicyAction.MoveGroup, ErrorCode.Internal, R.string.rv_group_shared_line), vm.uiState.value.failure)
        vm.moveGroup("g-US", "g-HK")
        advanceUntilIdle()
        assertEquals(PolicyFailure(PolicyAction.MoveGroup, ErrorCode.Internal, R.string.rv_group_shared_line), vm.uiState.value.failure)
        assertNull("nothing was written", replaced())
    }

    @Test
    fun `two groups on one line are not removed`() = runTest {
        val oneLine = Regex("""    HK \{.*?\n    }\n    TW \{.*?\n    }""", RegexOption.DOT_MATCHES_ALL)
        serve(PolicyHonkFixtures.namedGroups({ oneLine.replace(it, "    HK { policy: score } TW { policy: score }") }))
        val vm = loaded()
        vm.removeGroup("g-HK")
        advanceUntilIdle()
        assertEquals(PolicyFailure(PolicyAction.RemoveGroup, ErrorCode.Internal, R.string.rv_group_shared_line), vm.uiState.value.failure)
        assertNull("nothing was written", replaced())
    }

    @Test
    fun `a group is not moved past one in another file`() = runTest {
        val us = Regex("""    US \{.*?\n    }\n""", RegexOption.DOT_MATCHES_ALL)
        serve(PolicyHonkFixtures.namedGroups({ us.replace(it, "") }, include = "group {\n    US {\n        policy: score\n    }\n}\n"))
        val vm = loaded()
        vm.moveGroup("g-US", "g-JP")
        advanceUntilIdle()
        assertEquals(PolicyFailure(PolicyAction.MoveGroup, ErrorCode.Internal, R.string.rv_group_other_file), vm.uiState.value.failure)
        assertNull("nothing was written", replaced())
    }

    /** The view model after its first read, collected as the screen collects it. */
    private fun TestScope.loaded() = PoliciesViewModel(rvSampleEngine(), honk, clock = { NOW }, io = UnconfinedTestDispatcher(testScheduler)).also { vm ->
        vm.load()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()
        assertNull("the first read", vm.uiState.value.failure)
    }

    private fun serve(config: String) = honk.on("GET", "/api/v1/config", 200, config)

    /** The entry file's text as honk serves it. */
    private fun content(): String = Json.parseToJsonElement(PolicyHonkFixtures.namedGroups()).jsonObject.getValue("sources").jsonArray.first().jsonObject.getValue("content").jsonPrimitive.content

    /** The text of the entry file honk was last sent, or null when nothing was. */
    private fun replaced(): String? = honk.calls.lastOrNull { it.method == "PUT" }?.body?.let { Json.parseToJsonElement(it).jsonObject.getValue("content").jsonPrimitive.content }

    /** The groups [text] writes in its `group { }` block, in its order. */
    private fun order(text: String): List<String> =
        Regex("""^ {4}(\w+) \{""", RegexOption.MULTILINE).findAll(text.substringAfter("group {\n").substringBefore("\n}\n")).map { it.groupValues[1] }.toList()

    private companion object {
        const val NOW = 1_780_000_000_000L
    }
}
