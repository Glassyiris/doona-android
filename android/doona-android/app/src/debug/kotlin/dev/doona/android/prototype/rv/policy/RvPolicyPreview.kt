package dev.doona.android.prototype.rv.policy

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.doona.android.designsystem.rv.LocalRvTesting
import dev.doona.android.designsystem.rv.LocalRvUpdating
import dev.doona.android.designsystem.rv.RV_NAV_POLICY
import dev.doona.android.designsystem.rv.RvListEdit
import dev.doona.android.feature.model.RvGroupKind
import dev.doona.android.feature.model.RvNode
import dev.doona.android.feature.model.RvNodeSort
import dev.doona.android.feature.model.RvPolicyGroup
import dev.doona.android.feature.model.RvPolicyRule
import dev.doona.android.feature.model.RvPolicyState
import dev.doona.android.feature.model.RvRuleState
import dev.doona.android.feature.model.RvSettingsState
import dev.doona.android.feature.model.RvSubscription
import dev.doona.android.feature.nodes.RvNodePicker
import dev.doona.android.feature.nodes.RvNodePickerPage
import dev.doona.android.feature.nodes.ui.LocalRvRowActions
import dev.doona.android.feature.nodes.ui.RvApplyTo
import dev.doona.android.feature.policies.RvApplyChoice
import dev.doona.android.feature.policies.RvGroupActions
import dev.doona.android.feature.policies.RvGroupContent
import dev.doona.android.feature.policies.RvGroupPage
import dev.doona.android.feature.policies.RvPolicyProfile
import dev.doona.android.feature.policies.RvPolicyRoutes
import dev.doona.android.feature.policies.RvRuleDraft
import dev.doona.android.feature.policies.RvRuleEditPage
import dev.doona.android.feature.policies.RvRulesPage
import dev.doona.android.feature.policies.RvRulesRoutes
import dev.doona.android.feature.policies.RvTemplateImpactPage
import dev.doona.android.honk.HonkGroupConfig
import dev.doona.android.prototype.rv.NODE
import dev.doona.android.prototype.rv.SEARCH
import dev.doona.android.prototype.rv.config.RvConfigPreviewRoutes
import dev.doona.android.prototype.rv.data.RvData
import dev.doona.android.prototype.rv.nodes.RvNodePickerPageSample
import dev.doona.android.prototype.rv.nodes.RvNodePickerSample
import dev.doona.android.prototype.rv.subs.RvSubsRoutes

/** The preview's 策略 state across its pages: the tab's own state, the template picked, held rules, the group editor's draft. */
@Stable
internal class RvPolicyPreviewState(pending: List<RvPolicyRule> = emptyList()) {
    var policy by mutableStateOf(RvPolicyState())
    val choices = mutableStateMapOf<String, RvApplyChoice>()
    var template by mutableStateOf(RvTemplateData.cnDirect)
    var editing by mutableStateOf(false)
    var pending by mutableStateOf(pending)
    var rules by mutableStateOf(RvPolicyData.allRules)
    var draft: RvRuleDraft? by mutableStateOf(null)

    // The services ticked on the 新增服務規則 sample.
    var services by mutableStateOf(RV_SERVICE_SAMPLE)

    // The main node's picker keeps its own order, apart from 全域's (in the policy state), as each screen remembers its last.
    var pickerSort by mutableStateOf(RvNodeSort.Latency)

    // The group editor's draft under the editor's route, which its pickers change; and the groups removed on 策略.
    var groupDraft by mutableStateOf<Pair<String, HonkGroupConfig>?>(null)
    var removedGroups by mutableStateOf(emptySet<String>())

    /** Turns rule [i] off, or on again; a skipped rule stays skipped. */
    fun toggle(i: Int) {
        val r = rules[i]
        val state = when (r.state) {
            RvRuleState.On -> RvRuleState.Off
            RvRuleState.Off -> RvRuleState.On
            RvRuleState.Skipped -> RvRuleState.Skipped
        }
        rules = rules.toMutableList().also { it[i] = RvPolicyRule(r.match, r.group, r.bytes, state) }
    }

    fun delete(i: Int) {
        rules = rules.filterIndexed { j, _ -> j != i }
    }

    /** The edit mode's drag: rule [from] to [to]'s place; the page keeps the fallback out of reach. */
    fun move(from: Int, to: Int) {
        rules = rules.toMutableList().apply { add(to, removeAt(from)) }
    }

    fun tick(service: String) {
        services = if (service in services) services - service else services + service
    }
}

/** The preview routes the 策略 tab owns; a group's route carries its id after a colon. */
internal object RvPolicyPreviewRoutes {
    const val POLICY = "policy"
    const val GROUP = "group"
    const val RULE = "rule"
    const val RULES = "rules"
    const val TEMPLATE = "template"
    const val IMPACT = "impact"
    const val EFFECTIVE = "effective"
    const val EDIT = "edit"
    const val PICKER = "picker"

    /** The search page over the main node's picker: a picked node becomes the main group's choice. */
    const val PICKER_SEARCH = "picker-search"

    /** The 新增服務規則 sample (owner-fix2 item 14), reached by its route only. */
    const val SERVICES = "services"
    val all = setOf(POLICY, GROUP, RULE, RULES, TEMPLATE, IMPACT, EFFECTIVE, EDIT, PICKER, PICKER_SEARCH, SERVICES) + RvPolicyEditRoutes.all
}

/**
 * The 策略 tab's pages in the preview: the tab pushes a group's page, the main node's picker, all rules, the template
 * picker, 新增規則 and 設定檔; a group's page opens its editor ([RvPolicyEditPreview]);
 * the picker pushes the impact review, whose 套用 returns to the tab; all rules opens 新增規則 ([RvNewRulePreview]) and
 * the effective config, which 設定 → 進階 also opens.
 */
@Composable
internal fun RvPolicyPreview(
    route: String,
    state: RvPolicyPreviewState,
    settings: RvSettingsState,
    push: (String) -> Unit,
    pop: () -> Unit,
    onTab: (Int) -> Unit,
    nodes: List<RvNode> = RvData.nodes,
    subscriptions: List<RvSubscription> = RvData.subscriptions,
    testAll: () -> Unit = {},
    update: () -> Unit = {},
) {
    val r = RvPolicyPreviewRoutes
    val choices = state.choices.toMap()
    val groups = remember(nodes, choices) {
        val current = nodes.associateBy { it.id }
        rvSampleTargets.map { RvPolicyData.group(it.id, current, choices[it.id]?.tcpId) }
    }
    val group = if (route.startsWith("${r.GROUP}:")) groups.first { it.id == route.substringAfter(':') } else groups.first()
    val saved = choices[group.id]
    val choice = RvApplyChoice(group.selectedId, saved?.udpId?.takeIf { group.nodeOf(it) != null } ?: group.selectedId, saved?.apart == true)
    val pickBoth: (String) -> Unit = { state.choices[group.id] = choice.tapped(it, RvApplyTo.Both) }
    when (route.substringBefore(':')) {
        r.GROUP -> GroupPage(group, choice, subscriptions, state, push, pop)

        r.PICKER -> {
            RvNodePickerPageSample(
                nodes,
                subscriptions,
                choice.tcpId,
                state.pickerSort,
                onSort = { state.pickerSort = it },
                onPick = pickBoth,
                onBack = pop,
                onTest = testAll,
                onSearch = { push(r.PICKER_SEARCH) },
                onAdd = { push(RvSubsRoutes.ADD) },
            )
        }

        r.PICKER_SEARCH -> {
            RvNodePickerSample(
                nodes,
                subscriptions,
                choice.tcpId,
                onPick = {
                    pickBoth(it)
                    pop()
                },
                onDetail = { push("$NODE:$it") },
                onClose = pop,
                searchPage = true,
                onAdd = { push(RvSubsRoutes.ADD) },
            )
        }

        r.RULE -> RvNewRulePreview(route, pop)

        r.RULES -> {
            val routes = RvRulesRoutes(
                // The last rule routes the rest to the main node, so it opens the main node's group.
                open = { i -> { if (i == state.rules.lastIndex) push("${r.GROUP}:${RvPolicyData.main.id}") else push("${r.EDIT}:$i") } },
                toggle = state::toggle,
                delete = state::delete,
                edit = { state.editing = it },
                move = state::move,
                newRule = { push(RvPolicyEditRoutes.RULE_HOLD) },
                service = { push(r.SERVICES) },
                apply = { state.pending = emptyList() },
                discard = { state.pending = emptyList() },
                effective = { push(r.EFFECTIVE) },
            )
            RvRulesPage(state.rules, state.pending, state.editing, onBack = pop, routes = routes)
        }

        r.EDIT -> {
            val i = route.substringAfter(':').toInt()
            val draft = state.draft ?: sampleRuleDraft(state.rules[i])
            val leave = {
                state.draft = null
                pop()
            }
            RvRuleEditPage(draft, { state.draft = it }, onBack = leave, onApply = leave, onDelete = {
                state.delete(i)
                leave()
            }, targets = rvSampleTargets)
        }

        r.TEMPLATE -> RvTemplatePageSample(RvTemplateData.cnDirect, state.template, { state.template = it }, onBack = pop, onReview = { push(r.IMPACT) })

        r.EFFECTIVE -> RvEffectiveConfigPageSample(state.policy.copy(choices = groups.associate { it.id to it.selectedId }), settings, onBack = pop, onRules = { push(r.RULES) }, onTrace = { push(RvPolicyEditRoutes.TRACE) })

        r.IMPACT -> RvTemplateImpactPage(RvTemplateData.impact, onBack = pop, onApply = { onTab(RV_NAV_POLICY) })

        r.SERVICES -> RvServiceRulesPage(onBack = pop, selected = state.services, onToggle = state::tick)

        in RvPolicyEditRoutes.all -> RvPolicyEditPreview(route, state, push, pop, nodes)

        else -> PolicyHome(state, groups, nodes, subscriptions, push, onTab, testAll, update) { next -> next.choices[group.id]?.let(pickBoth) }
    }
}

/** A group's page: a tap picks for the network shown, 測試群組 tests its members, 編輯 opens its editor. */
@Composable
private fun GroupPage(group: RvPolicyGroup, choice: RvApplyChoice, subscriptions: List<RvSubscription>, state: RvPolicyPreviewState, push: (String) -> Unit, pop: () -> Unit) {
    var apply by remember(group.id) { mutableStateOf(RvApplyTo.Tcp) }
    val testNode = LocalRvRowActions.current.testNode
    RvGroupPage(
        RvGroupContent(group, subscriptions, choice, apply, false, RvData.nowEpochMs),
        RvGroupActions(
            back = pop,
            tap = if (group.kind == RvGroupKind.Select) ({ state.choices[group.id] = choice.tapped(it, apply) }) else null,
            detail = { push("$NODE:$it") },
            apart = { state.choices[group.id] = choice.apart(it) },
            apply = { apply = it },
            test = { group.members.forEach { testNode?.invoke(it.id) } },
            edit = { push("${RvPolicyEditRoutes.GROUP_EDIT}:${group.id}") },
        ),
    )
}

/**
 * The 策略 tab on [groups] (the main group first): its rows push their pages; [onChoice] takes a choice made in 全域;
 * 測試延遲 runs [testAll] and 更新 [update]. As the app's 策略 does, the main card shows its busy bar while the test runs and
 * 全域's subscription rows theirs while the update runs (the sample's [LocalRvTesting] and [LocalRvUpdating]).
 */
@Composable
private fun PolicyHome(
    state: RvPolicyPreviewState,
    groups: List<RvPolicyGroup>,
    nodes: List<RvNode>,
    subscriptions: List<RvSubscription>,
    push: (String) -> Unit,
    onTab: (Int) -> Unit,
    testAll: () -> Unit,
    update: () -> Unit,
    onChoice: (RvPolicyState) -> Unit,
) {
    val r = RvPolicyPreviewRoutes
    val routes = RvPolicyRoutes(
        group = { push("${r.GROUP}:$it") },
        mainNode = { push(r.PICKER) },
        rules = { push(r.RULES) },
        template = { push(r.TEMPLATE) },
        newRule = { push(r.RULE) },
        tab = onTab,
        testAll = testAll,
        update = update,
        search = { push(SEARCH) },
        config = { push(RvConfigPreviewRoutes.OVERVIEW) },
    )
    val sample = rvSamplePolicyProfile
    val profile = RvPolicyProfile(groups.first(), groups.drop(1).filterNot { it.id in state.removedGroups }, sample.rules, sample.ruleCount, nodes, subscriptions, sample.nowEpochMs, sample.source)
    RvPolicyScreenSample(state.policy, { next ->
        onChoice(next)
        state.policy = next.copy(choices = emptyMap())
    }, routes, profile = profile, groupsEdit = RvListEdit({ push(RvPolicyEditRoutes.GROUP_NEW) }, { state.removedGroups += it }))
}
