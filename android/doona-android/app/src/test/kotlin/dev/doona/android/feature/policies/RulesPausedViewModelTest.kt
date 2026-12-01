package dev.doona.android.feature.policies

import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.model.RV_BLOCK
import dev.doona.android.feature.model.RV_DIRECT
import dev.doona.android.feature.model.RvMatchKind
import dev.doona.android.feature.model.RvRuleMatch
import dev.doona.android.feature.model.RvRuleState
import dev.doona.android.honk.FakeHonk
import dev.doona.android.honk.HonkFixtures
import dev.doona.android.honk.NativeConfig
import dev.doona.android.honk.PolicyHonkFixtures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.builtins.serializer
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
 * 全部規則 on the hand-written sample with line 62 of config.dae paused (`# domain(suffix: paused.example) -> direct`);
 * the same text as a comment in the group block and a paused DNS rule are not traffic rules.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RulesPausedViewModelTest {
    private val io = UnconfinedTestDispatcher()
    private val config = HonkFixtures.body("config/rv-sample-hand")
        .replace("# AI services.", "# doona:paused $PAUSED")
        .replace("# Mainland China.", "# domain(suffix: example.org) -> block")
        .replace("# Block ads: answer ad domains with an empty reply.", "# qname(geosite:category-ads-all) -> reject")
    private val honk: FakeHonk = PolicyHonkFixtures.handWritten().apply {
        on("GET", "/api/v1/config", 200, config)
        on("GET", "/api/v1/rules", 200, HonkFixtures.body("rules/rv-sample-hand"))
        on("PUT", "/api/v1/config/sources/source-main", 202, HonkFixtures.body("config-replace/queued"))
        on("GET", "/api/v1/operations/op-config-01", 200, HonkFixtures.body("operations/reload-complete"))
    }

    @Test
    fun retryCannotWriteAnUnchangedFileAfterAnotherSourceChanged() {
        val vm = RulesViewModel(honk, io = io)
        honk.on("PUT", "/api/v1/config/sources/source-main", 503, HonkFixtures.body("errors/snapshot-unavailable"))
        vm.toggle(1)
        honk.on("GET", "/api/v1/config", 200, config.replace("generation-42", "generation-43"))
        vm.retryWrite()
        assertEquals(1, honk.calls.count { it.method == "PUT" })
        assertEquals(ErrorCode.Busy, vm.uiState.value.writeFailure)
        honk.on("GET", "/api/v1/rules", 200, HonkFixtures.body("rules/rv-sample-hand").replace("generation-42", "generation-43"))
        vm.retryWrite()
        assertNull(vm.uiState.value.writeFailure)
        assertEquals(1, honk.calls.count { it.method == "PUT" })
    }

    private val before = Json.parseToJsonElement(config).jsonObject.getValue("sources").jsonArray[0]
        .jsonObject.getValue("content").jsonPrimitive.content.lines()

    @Before
    fun setUp() = Dispatchers.setMain(io)

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun pausedTargetsKeepNamesAndRestoreTheOriginalAction() {
        val targets = listOf(
            "direct(mark:0x10,must)" to "direct",
            "direct(mark:'0x10')" to "direct",
            "direct( must )" to "direct",
            "direct()" to "direct",
            "Hong Kong(must)" to "Hong Kong",
            "港澳(must)" to "港澳",
            "Hong Kong (office)(must)" to "Hong Kong (office)",
            "East -> West(must)" to "East -> West",
            "East->West" to "East->West",
        )
        for ((target, name) in targets) {
            val text = config.replace(PAUSED, PAUSED.substringBefore(" ->") + " -> $target")
            honk.on("GET", "/api/v1/config", 200, text)
            val source = NativeConfig(honk).config()
            val rule = pausedRules(source).single()
            assertEquals(name, rule.outbound)
            assertEquals("domain(suffix: paused.example) -> $target", rule.expression)
        }
    }

    @Test
    fun `a paused rule is listed 已停用 where it is written, with no honk id`() = runTest {
        val state = RulesViewModel(honk, io = io).uiState.value

        assertEquals(7, state.rules.size)
        val paused = state.rules[1]
        assertEquals(RvRuleState.Off, paused.state)
        assertEquals(RvMatchKind.Suffix, (paused.match as RvRuleMatch.Value).kind)
        assertEquals("paused.example", (paused.match as RvRuleMatch.Value).value)
        assertEquals(listOf("traffic:0", null, "traffic:1", "traffic:2", "traffic:3", "traffic:4", "traffic:5"), state.ids)
        assertEquals(RvRuleState.On, state.rules[2].state)
    }

    @Test
    fun `啟用 writes a paused rule's line back`() = runTest {
        RulesViewModel(honk, io = io).toggle(1)

        assertEquals(before.toMutableList().also { it[61] = "    $PAUSED" }, written())
    }

    @Test
    fun `刪除 deletes a paused rule's line`() = runTest {
        RulesViewModel(honk, io = io).remove(1)

        assertEquals(before.filterIndexed { i, _ -> i != 61 }, written())
    }

    @Test
    fun `停用 keeps a rule as a comment`() = runTest {
        RulesViewModel(honk, io = io).toggle(2)

        assertEquals(before.toMutableList().also { it[62] = "    # doona:paused domain(geosite:openai, geosite:anthropic) -> ai" }, written())
    }

    @Test
    fun `a rule dragged down goes after the rule it passed last, with its comment line`() = runTest {
        RulesViewModel(honk, io = io).move(0, 3)

        // Line 64's comment goes with line 65's rule; line 62, a paused rule, keeps line 63's from climbing.
        assertEquals(before.take(59) + before.slice(listOf(61, 62, 63, 64, 59, 60)) + before.drop(65), written())
    }

    @Test
    fun `a rule dragged up goes before a paused rule, which takes no comment from the rule above it`() = runTest {
        val vm = RulesViewModel(honk, io = io)
        vm.move(3, 6)
        assertEquals(0, honk.calls.count { it.method == "PUT" })

        vm.move(3, 1)
        assertEquals(before.take(61) + before.slice(listOf(63, 64, 61, 62)) + before.drop(65), written())
    }

    @Test
    fun `新增 holds rules until one 套用 writes them all before the fallback`() = runTest {
        val vm = RulesViewModel(honk, io = io)
        honk.on("PUT", "/api/v1/config/sources/source-main", 503, HonkFixtures.body("errors/snapshot-unavailable"))
        vm.hold(RvRuleDraft(RvMatchKind.Suffix, "a.example", RV_DIRECT))
        vm.hold(RvRuleDraft(RvMatchKind.Cidr, "203.0.113.0/24", RV_BLOCK, must = true))
        assertEquals(0, honk.calls.count { it.method == "PUT" })
        assertEquals(2, vm.uiState.value.pending.size)
        assertEquals(7, vm.uiState.value.rules.size)

        vm.applyHeld()
        assertEquals(2, vm.uiState.value.pending.size)
        honk.on("PUT", "/api/v1/config/sources/source-main", 202, HonkFixtures.body("config-replace/queued"))
        honk.calls.clear()
        vm.retryWrite()
        io.scheduler.advanceUntilIdle()

        val fallback = before.indexOfFirst { it.trim().startsWith("fallback:") }
        val indent = before[fallback].takeWhile(Char::isWhitespace)
        val lines = listOf("domain(suffix: a.example) -> direct", "dip(203.0.113.0/24) -> block(must)").map { indent + it }
        assertEquals(before.toMutableList().also { it.addAll(fallback, lines) }, written())
        assertNull(vm.uiState.value.writeFailure)
        assertEquals(emptyList<Any>(), vm.uiState.value.pending)
    }

    @Test
    fun `捨棄 drops a failed 套用, so 重試 cannot write it over the next rule`() = runTest {
        val vm = RulesViewModel(honk, io = io)
        honk.on("PUT", "/api/v1/config/sources/source-main", 503, HonkFixtures.body("errors/snapshot-unavailable"))
        vm.hold(RvRuleDraft(RvMatchKind.Suffix, "a.example", RV_DIRECT))
        vm.applyHeld()
        vm.discard()
        vm.hold(RvRuleDraft(RvMatchKind.Suffix, "b.example", RV_DIRECT))
        honk.on("PUT", "/api/v1/config/sources/source-main", 202, HonkFixtures.body("config-replace/queued"))
        honk.calls.clear()

        vm.retryWrite()
        assertEquals(0, honk.calls.count { it.method == "PUT" })
        vm.applyHeld()
        io.scheduler.advanceUntilIdle()

        assertEquals(listOf("domain(suffix: b.example) -> direct"), written().map(String::trim) - before.map(String::trim).toSet())
        assertEquals(emptyList<Any>(), vm.uiState.value.pending)
    }

    @Test
    fun `套用 after a failed one that landed does not add the rules again`() = runTest {
        val vm = RulesViewModel(honk, io = io)
        honk.on("PUT", "/api/v1/config/sources/source-main", 503, HonkFixtures.body("errors/snapshot-unavailable"))
        vm.hold(RvRuleDraft(RvMatchKind.Suffix, "a.example", RV_DIRECT))
        vm.applyHeld()
        val landed = written().joinToString("\n")
        val quoted = { text: String -> Json.encodeToString(String.serializer(), text) }
        honk.on("GET", "/api/v1/config", 200, config.replace(quoted(before.joinToString("\n")), quoted(landed)).also { check(it != config) })
        vm.retry()
        honk.calls.clear()

        vm.applyHeld()
        io.scheduler.advanceUntilIdle()

        assertEquals(0, honk.calls.count { it.method == "PUT" })
        assertEquals(emptyList<Any>(), vm.uiState.value.pending)
    }

    /** The text of config.dae the one PUT wrote, by line. */
    private fun written(): List<String> = Json.parseToJsonElement(checkNotNull(honk.calls.single { it.method == "PUT" }.body)).jsonObject
        .getValue("content").jsonPrimitive.content.lines()

    private companion object {
        const val PAUSED = "domain(suffix: paused.example) -> direct(must)"
    }
}
