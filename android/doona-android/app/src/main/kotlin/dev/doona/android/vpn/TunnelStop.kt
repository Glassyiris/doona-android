package dev.doona.android.vpn

import android.system.OsConstants
import dev.doona.android.engine.ErrorCode
import dev.doona.android.report.TUNNEL_EXIT
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal suspend inline fun HonkCore.stopTunnelWithWatchdog(
    scope: CoroutineScope,
    deadlineMs: Long,
    crossinline killProcess: () -> Unit,
    afterStop: suspend () -> Unit,
) {
    // A native call cannot be cancelled: if stop hangs, only ending the process frees the tun.
    val watchdog = scope.launch {
        delay(deadlineMs)
        VpnLog.action("stop", "deadline", "failed", ErrorCode.Internal.name, deadlineMs)
        killProcess()
    }
    val state = try {
        stopTunnel().also { afterStop() }
    } catch (e: Exception) {
        null
    } catch (e: LinkageError) {
        null
    } finally {
        watchdog.cancel()
    }
    // A failed cleanup or unexpected state leaves teardown unconfirmed.
    if (state != HonkState.STANDBY) {
        VpnLog.action("stop", "complete", "failed", ErrorCode.Internal.name)
        // honk may still hold the duplicate fd: nothing may report the tunnel stopped until the process is gone.
        killProcess()
        awaitCancellation()
    }
}

/** Says in the report why the capture just stopped had failed; `running` when honk's side of it had not. */
internal fun HonkCore.logTunnelExit() = try {
    VpnLog.warn("$TUNNEL_EXIT${tunnelExit()?.let(::errnoNamed) ?: "running"}")
} catch (_: LinkageError) {
    // The core is unusable, which the session's failure says.
}

/** [exit] with its error as Android names it: `write_error os=ENOBUFS` for `write_error os=105`. */
private fun errnoNamed(exit: String): String {
    val idx = exit.indexOf(" os=")
    if (idx < 0) return exit
    val code = exit.substring(idx + 4).toIntOrNull() ?: return exit
    val name = OsConstants.errnoName(code) ?: return exit
    return "${exit.substring(0, idx + 4)}$name"
}
