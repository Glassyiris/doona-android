package dev.doona.android.feature.connections

import dev.doona.android.feature.attempt
import dev.doona.android.honk.HonkConnection
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeConnections
import dev.doona.android.honk.SelectionNetwork
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** A change of route that connections already open do not follow. */
internal sealed interface RouteSwitch {
    /** The outbound mode, or 全域's target, changed: any connection may route differently now. */
    data object Mode : RouteSwitch

    /** Group [groupId] uses [memberId] on [network] now; null once its pin is cleared and the group picks again. */
    data class Member(val groupId: String, val memberId: String?, val network: SelectionNetwork) : RouteSwitch
}

/** Whether [switch] leaves [connection] on the group's old route. */
internal fun leftBehind(switch: RouteSwitch.Member, connection: HonkConnection): Boolean {
    val carried = when (switch.network) {
        SelectionNetwork.Both -> true
        SelectionNetwork.Tcp -> !connection.udp
        SelectionNetwork.Udp -> connection.udp
    }
    val at = connection.chain.indexOf(switch.groupId)
    return carried && at >= 0 && connection.chain.getOrNull(at + 1) != switch.memberId
}

/** Runs the route [change] on the caller's I/O dispatcher and schedules any ensuing cleanup. */
internal fun interface AfterSwitch {
    suspend fun switch(route: RouteSwitch, change: () -> Unit)
}

/**
 * While [enabled], takes a snapshot before changing routes and closes only connections from that snapshot: all for a
 * mode change, or those left behind by a group switch. Cleanup runs in [scope] so leaving the page does not stop it.
 */
internal class CloseSwitched(
    api: NativeApi,
    private val enabled: Flow<Boolean>,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
) : AfterSwitch {
    private val connections = NativeConnections(api)

    /** Each group's latest switch, by group and whether it is UDP's. */
    private val latest = ConcurrentHashMap<Pair<String, Boolean>, RouteSwitch.Member>()

    override suspend fun switch(route: RouteSwitch, change: () -> Unit) {
        val open = attempt { if (enabled.first()) connections.list().rows else emptyList() }.getOrNull()
        change()
        when (route) {
            RouteSwitch.Mode -> latest.clear()

            is RouteSwitch.Member -> {
                if (route.network != SelectionNetwork.Udp) latest[route.groupId to false] = route
                if (route.network != SelectionNetwork.Tcp) latest[route.groupId to true] = route
            }
        }
        if (open.isNullOrEmpty()) return
        scope.launch(io) {
            open.forEach { connection ->
                if (route is RouteSwitch.Member &&
                    (!leftBehind(route, connection) || latest[route.groupId to connection.udp]?.let { !leftBehind(it, connection) } == true)
                ) {
                    return@forEach
                }
                val _ = runCatching { connections.close(connection.id) }
            }
        }
    }
}
