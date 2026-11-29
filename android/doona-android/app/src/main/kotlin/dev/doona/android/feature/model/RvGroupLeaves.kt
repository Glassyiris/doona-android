package dev.doona.android.feature.model

import dev.doona.android.engine.Group
import dev.doona.android.engine.Member
import dev.doona.android.engine.Network

/**
 * The node a member leads to on [network]: the member itself when it is a node, and, for a group, the node its choice on
 * that network ends on, through nested groups. Null when the chain ends in nothing (no choice, a choice that is not a
 * member, a group the catalog lacks). The walk is bounded by the number of groups, so a cycle in a broken template cannot
 * hang a screen. [groups] is every group by id. The one walker for a group's node (活動, the tile, a group's page, 節點).
 */
internal fun leafOf(member: Member, groups: Map<String, Group>, network: Network = Network.Tcp): Member? {
    var current = member
    repeat(groups.size + 1) {
        if (!current.isGroup) return current
        val group = groups[current.id] ?: return null
        current = group.members.firstOrNull { it.id == group.choice(network) } ?: return null
    }
    return null
}

private fun Group.choice(network: Network): String? = if (network == Network.Udp) udp.selectedId else tcp.selectedId
