package dev.doona.android.feature.policies

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performSemanticsAction
import dev.doona.android.R
import dev.doona.android.feature.model.RV_DIRECT
import dev.doona.android.feature.model.RvLabel
import dev.doona.android.feature.model.RvMatchKind
import dev.doona.android.honk.FakeHonk
import dev.doona.android.honk.HonkFixtures
import dev.doona.android.honk.HonkGroupPolicy
import dev.doona.android.honk.PolicyHonkFixtures
import dev.doona.android.prototype.rv.RvTaps
import dev.doona.android.prototype.rv.rvContent
import dev.doona.android.prototype.rv.rvText
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 策略's actions felt on honk's fixtures (owner, 2026-12-01: 「其他操作要加震動的你都加上」): a pick on a group's page
 * confirms once honk has switched to it and a refused one rejects; 套用 on a rule, on a group and on the service rules
 * confirms once honk took it and a refused one rejects; on 全部規則 a write honk refused rejects and 套用 of the held rules
 * confirms; a template picked ticks once, and its 套用 confirms, or rejects when refused. Nothing is felt on the tap itself.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class PolicyHapticTest {
    @get:Rule
    val compose = createComposeRule()

    private val taps = RvTaps()

    /** honk's calls, on a clock the test runs: a write waits for honk's operation on it. */
    private val io = UnconfinedTestDispatcher()

    @Test
    fun aPickConfirmsOnceHonkSwitchedAndARefusedOneRejects() {
        val honk = HonkFixtures.rvSample().apply { on("PUT", "/api/v1/groups/$STREAMING/selection", 200, HonkFixtures.SELECTED) }
        felt {
            val vm = remember { GroupViewModel(honk, STREAMING, io = io) }
            GroupRoute(vm, STREAMING, onBack = {})
        }
        val members = streaming().getValue("members").jsonArray.map { it.jsonObject }
        // honk has switched both networks to the last member when the page reads the group after the pick.
        honk.on("GET", "/api/v1/groups/$STREAMING", 200, JsonObject(streaming() + ("runtime" to runtimeOn(members.last().text("id")))).toString())
        tap(members.last().text("name"))
        assertEquals(listOf(HapticFeedbackType.Confirm), answers())
        honk.on("PUT", "/api/v1/groups/$STREAMING/selection", 409, CONFLICT)
        tap(members.first().text("name"))
        assertEquals(listOf(HapticFeedbackType.Confirm, HapticFeedbackType.Reject), answers())
    }

    @Test
    fun aRuleAppliedConfirms() = assertEquals(listOf(HapticFeedbackType.Confirm), ruleApplied(refused = false))

    @Test
    fun aRuleRefusedRejects() = assertEquals(listOf(HapticFeedbackType.Reject), ruleApplied(refused = true))

    @Test
    fun aGroupAppliedConfirms() = assertEquals(listOf(HapticFeedbackType.Confirm), groupApplied(refused = false))

    @Test
    fun aGroupRefusedRejects() = assertEquals(listOf(HapticFeedbackType.Reject), groupApplied(refused = true))

    @Test
    fun serviceRulesAppliedConfirm() = assertEquals(listOf(HapticFeedbackType.Confirm), servicesApplied(refused = false))

    @Test
    fun serviceRulesRefusedReject() = assertEquals(listOf(HapticFeedbackType.Reject), servicesApplied(refused = true))

    /** A removal is felt on its sheet's yes; here a pause honk refused rejects, and 套用 of the held rules confirms. */
    @Test
    fun allRulesRejectARefusedWriteAndConfirmTheHeldRulesApplied() {
        val honk = handWritten().refusing(true)
        val vm = RulesViewModel(honk, io = io)
        felt { RulesRoute(vm, onBack = {}, onTemplate = {}) }
        compose.runOnIdle { vm.toggle(1) }
        compose.waitForIdle()
        assertEquals(listOf(HapticFeedbackType.Reject), answers())
        honk.on("PUT", "/api/v1/config/sources/source-main", 202, HonkFixtures.body("config-replace/queued"))
        compose.runOnIdle { vm.hold(RvRuleDraft(RvMatchKind.Suffix, "a.example", RV_DIRECT)) }
        press(RuntimeEnvironment.getApplication().resources.getQuantityString(R.plurals.rv_rules_apply_held, 1, 1))
        assertEquals(listOf(HapticFeedbackType.Reject, HapticFeedbackType.Confirm), answers())
    }

    /** A template is a radio row: it ticks once when the choice moves, and the route adds nothing. */
    @Test
    fun aTemplatePickedTicksOnlyWhenTheChoiceMoves() {
        val vm = TemplateViewModel(handWritten(), io = io)
        felt { TemplateRoute(vm, onBack = {}, onReview = {}) }
        val other = checkNotNull(vm.uiState.value.templates).last { it.unsupported == null }
        val name = rvText((other.name as RvLabel.Res).id)
        tap(name)
        tap(name)
        assertEquals(listOf(HapticFeedbackType.SegmentTick), taps.kinds)
    }

    @Test
    fun aTemplateAppliedConfirms() = assertEquals(listOf(HapticFeedbackType.Confirm), templateApplied(refused = false))

    @Test
    fun aTemplateRefusedRejects() = assertEquals(listOf(HapticFeedbackType.Reject), templateApplied(refused = true))

    /** 套用 on rule traffic:4's page, honk taking the write unless [refused]: the answers felt. */
    private fun ruleApplied(refused: Boolean): List<HapticFeedbackType> {
        val honk = handWritten().refusing(refused)
        felt { RuleEditRoute(remember { RuleEditViewModel(honk, "traffic:4", io = io) }, adding = false, onBack = {}) }
        press(rvText(R.string.rv_policy_apply))
        return answers()
    }

    /** 套用 on group-proxy's editor after a change, honk taking the patch unless [refused]: the answers felt. */
    private fun groupApplied(refused: Boolean): List<HapticFeedbackType> {
        val honk = PolicyHonkFixtures.running().apply {
            if (refused) {
                on("PATCH", "/api/v1/groups/group-proxy/config", 503, HonkFixtures.body("errors/snapshot-unavailable"))
            } else {
                on("PATCH", "/api/v1/groups/group-proxy/config", 202, HonkFixtures.body("group-config/patch-queued"))
            }
            on("GET", "/api/v1/operations/op-01HZX4K8WA", 200, HonkFixtures.body("operations/reload-complete"))
        }
        val vm = GroupEditViewModel(honk, "group-proxy", io = io)
        felt { GroupEditRoute(vm, onBack = {}) }
        // As GroupEditViewModelTest's 套用: a policy and a default member the editor can patch.
        compose.runOnIdle {
            val draft = checkNotNull(vm.uiState.value.draft)
            vm.change(draft.copy(policy = HonkGroupPolicy("selector", "selector"), config = draft.config.copy(defaultMemberId = "node-hk-01")))
        }
        press(rvText(R.string.rv_policy_apply))
        return answers()
    }

    /** 加入並套用 with Steam ticked, honk taking the write unless [refused]: the answers felt. */
    private fun servicesApplied(refused: Boolean): List<HapticFeedbackType> {
        val honk = PolicyHonkFixtures.rvSample().apply {
            on("PUT", "/api/v1/config/sources/source-main", 202, HonkFixtures.body("config-replace/queued"))
            on("GET", "/api/v1/operations/op-config-01", 200, HonkFixtures.body("operations/reload-complete"))
        }
        val vm = ServiceRulesViewModel(honk.refusing(refused), io = io)
        felt { ServiceRulesRoute(vm, onBack = {}) }
        compose.runOnIdle { vm.toggle(STEAM) }
        press(rvText(R.string.rv_service_apply))
        return answers()
    }

    /** 套用 on the services template's review, honk taking the write unless [refused]: the answers felt. */
    private fun templateApplied(refused: Boolean): List<HapticFeedbackType> {
        val honk = handWritten().refusing(refused)
        var left = 0
        felt { TemplateImpactRoute(remember { TemplateImpactViewModel(honk, SERVICES, io = io) }, onBack = {}, onApplied = { left++ }) }
        press(rvText(R.string.rv_policy_apply))
        assertEquals("it leaves only once honk took it", if (refused) 0 else 1, left)
        return answers()
    }

    /** [content] with its haptics recorded in [taps]; nothing is felt as it opens. */
    private fun felt(content: @Composable () -> Unit) {
        compose.rvContent(dark = false) { CompositionLocalProvider(LocalHapticFeedback provides taps, content = content) }
        compose.waitForIdle()
        assertEquals("nothing on opening", emptyList<HapticFeedbackType>(), answers())
    }

    /** The click of the first control whose words are [text], as a tap does, then honk's answer. */
    private fun tap(text: String) {
        compose.onAllNodes(hasText(text) and hasClickAction())[0].performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
    }

    /** A tap on the page's one enabled button that reads [text], then honk's answer. */
    private fun press(text: String) {
        val buttons = compose.onAllNodes(hasText(text) and hasClickAction())
        buttons.assertCountEquals(1)
        buttons[0].assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { io.scheduler.advanceUntilIdle() }
        compose.waitForIdle()
    }

    /** The confirms and rejects felt so far: the actions' answers, apart from the ticks of the controls tapped. */
    private fun answers() = taps.kinds.filter { it == HapticFeedbackType.Confirm || it == HapticFeedbackType.Reject }

    /** The hand-written sample that takes a write of its main file, as the view models' tests have it. */
    private fun handWritten(): FakeHonk = PolicyHonkFixtures.handWritten().apply {
        on("GET", "/api/v1/rules", 200, HonkFixtures.body("rules/rv-sample-hand"))
        on("PUT", "/api/v1/config/sources/source-main", 202, HonkFixtures.body("config-replace/queued"))
        on("GET", "/api/v1/operations/op-config-01", 200, HonkFixtures.body("operations/reload-complete"))
    }

    /** This honk refusing a write of the main file when [refused]. */
    private fun FakeHonk.refusing(refused: Boolean): FakeHonk = apply {
        if (refused) on("PUT", "/api/v1/config/sources/source-main", 503, HonkFixtures.body("errors/snapshot-unavailable"))
    }

    private fun streaming(): JsonObject = Json.parseToJsonElement(HonkFixtures.body("groups/rv-sample-$STREAMING")).jsonObject

    /** 串流's runtime with both networks on [member]. */
    private fun runtimeOn(member: String): JsonObject {
        val runtime = streaming().getValue("runtime").jsonObject
        val on = buildJsonObject {
            put("member_id", member)
            put("resolved_leaf_node_id", member)
            put("source", "override")
        }
        return JsonObject(runtime + ("selection" to JsonObject(runtime.getValue("selection").jsonObject + mapOf("tcp" to on, "udp" to on))))
    }

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

    private companion object {
        const val STREAMING = "g-Streaming"
        const val STEAM = "steam"
        const val SERVICES = "services"
        const val CONFLICT = """{"error":{"code":"conflict","message":"The request conflicts with the current state."},"request_id":"request-1"}"""
    }
}
