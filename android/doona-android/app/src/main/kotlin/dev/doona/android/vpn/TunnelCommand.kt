package dev.doona.android.vpn

import dev.doona.android.data.network.BootstrapDns
import dev.doona.android.engine.Status
import dev.doona.android.report.VpnStopCause

/** What [TunnelController]'s lane runs, in the order it was sent. */
internal sealed interface TunnelCommand {
    data class Open(val generation: Long, val host: TunHost, val startBlock: VpnStartBlock? = null) : TunnelCommand

    data class Close(val generation: Long, val terminal: Status, val awaitTakeover: (suspend () -> Boolean)?, val cause: VpnStopCause?) : TunnelCommand

    data class RefreshDns(val epoch: Long, val dns: BootstrapDns) : TunnelCommand
}
