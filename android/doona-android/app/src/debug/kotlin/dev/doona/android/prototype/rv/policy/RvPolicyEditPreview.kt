package dev.doona.android.prototype.rv.policy

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import dev.doona.android.R
import dev.doona.android.feature.config.RvConfigData
import dev.doona.android.feature.model.RvGroupKind
import dev.doona.android.feature.model.RvNode
import dev.doona.android.feature.model.RvPolicyGroup
import dev.doona.android.feature.model.text
import dev.doona.android.feature.policies.RvGroupMember
import dev.doona.android.feature.policies.RvGroupMembersPage
import dev.doona.android.feature.policies.RvGroupOption
import dev.doona.android.feature.policies.RvGroupOptionPage
import dev.doona.android.feature.policies.RvGroupPolicyKind
import dev.doona.android.feature.policies.RvRouteTracePage
import dev.doona.android.feature.policies.RvTraceQuery
import dev.doona.android.feature.policies.RvTraceResult
import dev.doona.android.honk.GroupCapabilities
import dev.doona.android.honk.HonkGroupConfig
import dev.doona.android.honk.HonkGroupOptions
import dev.doona.android.honk.HonkGroupPolicy
import dev.doona.android.prototype.rv.config.RvConfigPreviewRoutes
import dev.doona.android.feature.policies.RvGroupEditPage as RvAppGroupEditPage

/**
 * More of 策略's pages, as the app opens them: the group editor, which 編輯 on a group's page opens on that group
 * (`group-edit:<id>`) and 策略's 新增群組 on an empty one (`group-new`), with its 新增成員 (`group-members`) and 預設,
 * 全部不可用時 and 出口節點 (`group-option:<option>`); 新增規則 to a diagnostic's destination (`rule-to:<destination>`) and
 * from 全部規則 (`rule-hold`); and 路由追蹤 from 生效設定 (`trace`).
 */
internal object RvPolicyEditRoutes {
    const val GROUP_EDIT = "group-edit"
    const val GROUP_NEW = "group-new"
    const val GROUP_MEMBERS = "group-members"
    const val GROUP_OPTION = "group-option"
    const val RULE_TO = "rule-to"
    const val RULE_HOLD = "rule-hold"
    const val TRACE = "trace"
    val all = setOf(GROUP_EDIT, GROUP_NEW, GROUP_MEMBERS, GROUP_OPTION, RULE_TO, RULE_HOLD, TRACE)
}

/** The page at [route] ([RvPolicyEditRoutes]) on the sample's groups and [nodes]; [push] opens a page over it and [pop] goes back. */
@Composable
internal fun RvPolicyEditPreview(route: String, state: RvPolicyPreviewState, push: (String) -> Unit, pop: () -> Unit, nodes: List<RvNode>) {
    when (route.substringBefore(':')) {
        RvPolicyEditRoutes.RULE_TO, RvPolicyEditRoutes.RULE_HOLD -> RvNewRulePreview(route, pop)
        RvPolicyEditRoutes.TRACE -> RouteTracePage(push, pop)
        else -> GroupEditPreview(route, state, push, pop, nodes)
    }
}

/**
 * The group editor and its pages, as the app draws them ([RvAppGroupEditPage], [RvGroupMembersPage],
 * [RvGroupOptionPage]). The editor's draft lives in [RvPolicyPreviewState.groupDraft] under its route, so the pages it
 * opens change the draft it shows; 套用 and the back disc drop it.
 */
@Composable
private fun GroupEditPreview(route: String, state: RvPolicyPreviewState, push: (String) -> Unit, pop: () -> Unit, nodes: List<RvNode>) {
    // A group cannot hold itself: the editor's own group (its route's id, none for 新增群組) is no candidate. A picker
    // over the editor knows it by the route its draft is held under.
    val editor = if (route.substringBefore(':') in setOf(RvPolicyEditRoutes.GROUP_EDIT, RvPolicyEditRoutes.GROUP_NEW)) route else state.groupDraft?.first
    val editing = editor?.takeIf { it.startsWith("${RvPolicyEditRoutes.GROUP_EDIT}:") }?.substringAfter(':')
    val available = rvGroupMembers(nodes).filterNot { it.id == editing }
    val draft = state.groupDraft?.second
    val change: (HonkGroupConfig) -> Unit = { next -> state.groupDraft = state.groupDraft?.copy(second = next) }
    val members = draft?.config?.memberIds.orEmpty().mapNotNull { id -> available.firstOrNull { it.id == id } }
    when (route.substringBefore(':')) {
        RvPolicyEditRoutes.GROUP_MEMBERS -> RvGroupMembersPage(available, members, { ids -> draft?.let { change(it.withMembers(ids)) } }, pop)

        RvPolicyEditRoutes.GROUP_OPTION -> {
            val option = RvGroupOption.valueOf(route.substringAfter(':'))
            val exits = available.filterNot { it.group }.takeIf { option == RvGroupOption.Exit }
            RvGroupOptionPage(option, exits ?: members, draft, change, pop, (exits ?: available).map { it.name })
        }

        else -> GroupEditor(route, state, available, push, pop)
    }
}

/** 編輯群組 on the group the route names, or 新增群組 on an empty group; its pickers open over it on its draft. */
@Composable
private fun GroupEditor(route: String, state: RvPolicyPreviewState, available: List<RvGroupMember>, push: (String) -> Unit, pop: () -> Unit) {
    val creating = route == RvPolicyEditRoutes.GROUP_NEW
    val group = if (creating) null else RvPolicyData.group(route.substringAfter(':'))
    val read = group?.let { rvGroupRead(it, it.name.text()) } ?: RV_NEW_GROUP
    val draft = state.groupDraft?.takeIf { it.first == route }?.second ?: read
    val change: (HonkGroupConfig) -> Unit = { state.groupDraft = route to it }
    val open = { next: String ->
        change(draft)
        push(next)
    }
    val leave = {
        state.groupDraft = null
        pop()
    }
    val name = draft.name.trim()
    val taken = name != read.name && available.any { it.group && it.name == name }
    RvAppGroupEditPage(
        draft.name,
        draft.config.memberIds.mapNotNull { id -> available.firstOrNull { it.id == id } },
        if (creating) draft else read,
        draft,
        change,
        onBack = leave,
        onApply = leave,
        // The app opens the file that writes the group, or 設定檔 from 新增群組.
        onOpenSource = { push(if (creating) RvConfigPreviewRoutes.OVERVIEW else "${RvConfigPreviewRoutes.FILE}:${RvConfigData.ENTRY}") },
        onPick = { open("${RvPolicyEditRoutes.GROUP_OPTION}:${it.name}") },
        onName = { change(draft.copy(name = it)) },
        nameError = if (taken) stringResource(R.string.rv_group_name_taken) else null,
        available = available,
        onMembers = { change(draft.withMembers(it)) },
        onAddMember = { open(RvPolicyEditRoutes.GROUP_MEMBERS) },
        creating = creating,
        canCreate = true,
    )
}

/** 路由追蹤: 追蹤 answers with the sample's trace for the host typed, else the routing's fallback; a line opens its file. */
@Composable
private fun RouteTracePage(push: (String) -> Unit, pop: () -> Unit) {
    var query by remember { mutableStateOf(RvNativeSample.traceEmpty) }
    var result by remember { mutableStateOf<RvTraceResult?>(null) }
    val onQuery = { next: RvTraceQuery ->
        query = next
        result = null
    }
    RvRouteTracePage(query, onQuery, pop, listOfNotNull(result), onTrace = { result = rvTrace(query) }, onOpenSource = { file, line -> push("${RvConfigPreviewRoutes.FILE}:$file#$line") })
}

private fun rvTrace(query: RvTraceQuery): RvTraceResult = with(RvNativeSample) {
    val known = listOf(traceRuleQuery to traceRule, traceBlockQuery to traceBlock, traceSkippedQuery to traceSkipped)
    known.firstOrNull { it.first.host == query.host.trim() }?.second ?: traceFallback
}

/** What a group can hold, as the app's editor lists it: the main group and the other groups, then the [nodes]. */
@Composable
private fun rvGroupMembers(nodes: List<RvNode>): List<RvGroupMember> =
    (listOf(RvPolicyData.main) + RvPolicyData.groups).map { RvGroupMember(it.id, it.name.text(), true) } +
        nodes.map { RvGroupMember(it.id, it.name, false, it.place.flag) }

/** [group] as honk would read it for the editor: its policy and members, its choice as 預設, and every field writable. */
private fun rvGroupRead(group: RvPolicyGroup, name: String): HonkGroupConfig {
    val kind = when (group.kind) {
        RvGroupKind.Select -> RvGroupPolicyKind.Selector
        RvGroupKind.Auto -> RvGroupPolicyKind.UrlTest
        RvGroupKind.LoadBalance -> RvGroupPolicyKind.LoadBalance
        RvGroupKind.Fallback -> RvGroupPolicyKind.Fallback
        RvGroupKind.Score -> RvGroupPolicyKind.Score
    }.kind
    val options = HonkGroupOptions(group.selectedId.takeIf { group.kind == RvGroupKind.Select }, null, group.members.map { it.id })
    return HonkGroupConfig(HonkGroupPolicy(kind, kind), options, RvConfigData.REV.toString(), name, GroupCapabilities(true, true, RV_GROUP_WRITES))
}

/** The draft with the members [ids], 預設 cleared if its member left, as the app's editor does. */
private fun HonkGroupConfig.withMembers(ids: List<String>) = copy(config = config.copy(memberIds = ids, defaultMemberId = config.defaultMemberId?.takeIf { it in ids }))

private val RV_GROUP_WRITES = listOf("name", "member_ids", "exit")

/** 新增群組's draft before anything is typed: a selector with no members, not yet written, its exit honk's to take. */
internal val RV_NEW_GROUP = HonkGroupConfig(
    HonkGroupPolicy(RvGroupPolicyKind.Selector.kind, RvGroupPolicyKind.Selector.kind),
    HonkGroupOptions(null, null),
    capabilities = GroupCapabilities(false, false, listOf("exit")),
)
