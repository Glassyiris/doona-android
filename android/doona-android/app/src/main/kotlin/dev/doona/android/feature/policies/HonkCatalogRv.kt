package dev.doona.android.feature.policies

import dev.doona.android.feature.model.RvGroupKind
import dev.doona.android.feature.model.RvLabel
import dev.doona.android.feature.model.RvMemberGroup
import dev.doona.android.feature.model.RvMemberState
import dev.doona.android.feature.model.RvNode
import dev.doona.android.feature.model.RvPolicyGroup
import dev.doona.android.honk.ColdSamples
import dev.doona.android.honk.Group
import dev.doona.android.honk.HealthState
import dev.doona.android.honk.MemberKind
import dev.doona.android.honk.PolicyKind
import dev.doona.android.honk.Transport
import dev.doona.android.honk.epochMs
import dev.doona.android.honk.timed
import kotlin.math.roundToInt

internal fun rvGroupKind(kind: PolicyKind): RvGroupKind = when (kind) {
    PolicyKind.Selector, PolicyKind.Fixed -> RvGroupKind.Select
    PolicyKind.UrlTest, PolicyKind.Random -> RvGroupKind.Auto
    PolicyKind.LoadBalance -> RvGroupKind.LoadBalance
    PolicyKind.Fallback -> RvGroupKind.Fallback
    PolicyKind.Score -> RvGroupKind.Score
}

/**
 * A honk group as the pages draw it: its node members, then its member groups, each with the node honk resolves its TCP
 * selection to and the latency honk's own check measured for that node ([tcpLatencyMs]). Without a TCP selection it has
 * no current member. [groups] is every group by id and [nodes] every node by id.
 */
internal fun rvPolicyGroup(group: Group, groups: Map<String, Group>, nodes: Map<String, RvNode>): RvPolicyGroup {
    val members = group.members.filter { it.kind == MemberKind.Node }.mapNotNull { nodes[it.id] }.distinctBy { it.id }
    val nested = group.members.filter { it.kind == MemberKind.Group }.distinctBy { it.id }.mapNotNull { member ->
        groups[member.id]?.let { RvMemberGroup(it.id, RvLabel.Text(it.name), rvGroupKind(it.policy.kind), it.leafNodeId()?.let(nodes::get), it.tcpLatencyMs(), it.leavesDiffer(), !it.usable(groups)) }
    }
    val ids = members.map { it.id } + nested.map { it.id }
    val selected = group.runtime.selection.tcp?.memberId?.takeIf { it in ids }.orEmpty()
    val selection = group.runtime.selection
    return RvPolicyGroup(
        group.id,
        RvLabel.Text(group.name),
        rvGroupKind(group.policy.kind),
        members,
        selected,
        nested,
        selection.udp?.memberId?.takeIf { it in ids }.orEmpty(),
        nodes[selection.tcp?.resolvedLeafNodeId],
        nodes[selection.udp?.resolvedLeafNodeId],
        group.tcpLatencyMs(),
        compared = group.runtime.score?.coverage?.let { "${it.evaluated}/${it.candidates}" },
        states = group.members.mapNotNull { member -> member.coverage?.let { rvMemberState(it.state) }?.let { member.id to it } }.toMap(),
    )
}

/** honk's member coverage `state`; null for one the app does not know. */
private fun rvMemberState(state: String): RvMemberState? = when (state) {
    "evaluated" -> RvMemberState.Compared
    "pending" -> RvMemberState.Pending
    "unevaluated" -> RvMemberState.Uncompared
    "excluded" -> RvMemberState.Excluded
    else -> null
}

/**
 * The latency of this group's cold end-to-end health observation over TCP of the node its TCP selection ends on
 * ([timed]), the measure a node's row shows; null without one, as a node's own probe or another network's says nothing
 * of this group's path. The last test doona ran of that node, for this group or not ([ColdSamples]), comes first:
 * honk's rows do not keep it.
 */
internal fun Group.tcpLatencyMs(): Int? {
    val leaf = leafNodeId() ?: return null
    val tested = listOfNotNull(
        ColdSamples.group(id, leaf),
        if (config?.checkUrl == null) ColdSamples.node(leaf) else null,
    ).maxByOrNull { epochMs(it.observedAt) }
    if (tested != null) return tested.latencyMs?.takeIf { tested.state == HealthState.Healthy }?.roundToInt()
    return runtime.health
        .filter { it.transport == Transport.Tcp && it.leafNodeId == leaf && it.state == HealthState.Healthy && timed(it.measurement, it.warmth) }
        .mapNotNull { it.latencyMs }
        .minOrNull()
        ?.roundToInt()
}

/** The node this group's TCP selection ends on, through any nested groups, as honk resolves it; null before it chose one. */
internal fun Group.leafNodeId(): String? = runtime.selection.tcp?.resolvedLeafNodeId

/**
 * Whether this group can send traffic: it lists a node, or a member group that can. [groups] is every group by id; a
 * group met again through a cycle of member groups adds nothing.
 */
internal fun Group.usable(groups: Map<String, Group>, seen: Set<String> = emptySet()): Boolean =
    id !in seen && members.any { it.kind == MemberKind.Node || groups[it.id]?.usable(groups, seen + id) == true }

/**
 * Whether this group's traffic has nowhere to go: its TCP selection leads, through any member groups, to a group that
 * cannot send ([usable]), or with no selection it cannot send itself. [groups] is every group by id.
 */
internal fun Group.stranded(groups: Map<String, Group>, seen: Set<String> = emptySet()): Boolean {
    val picked = runtime.selection.tcp?.memberId?.let { at -> members.firstOrNull { it.id == at } } ?: return !usable(groups)
    if (picked.kind == MemberKind.Node) return false
    val next = groups[picked.id] ?: return true
    return next.id in seen + id || next.stranded(groups, seen + id)
}

/** Whether this group's UDP selection ends on a node other than its TCP selection's. */
internal fun Group.leavesDiffer(): Boolean = runtime.selection.udp?.resolvedLeafNodeId.let { it != null && it != leafNodeId() }

/**
 * The member of [group] to select so that it carries [nodeId]: the node itself when it is a member, else the first member
 * group whose selection ends on it on both networks, as the pages list member groups by their leaf node
 * ([dev.doona.android.feature.model.RvPolicyGroup.carried]).
 */
internal fun memberFor(group: Group, nodeId: String, groups: Map<String, Group>): String =
    group.members.firstOrNull { it.kind == MemberKind.Node && it.id == nodeId }?.id
        ?: group.members.firstOrNull { it.kind == MemberKind.Group && groups[it.id]?.let { g -> g.leafNodeId() == nodeId && !g.leavesDiffer() } == true }?.id
        ?: nodeId
