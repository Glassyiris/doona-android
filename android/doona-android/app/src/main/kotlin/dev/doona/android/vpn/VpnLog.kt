package dev.doona.android.vpn

import android.util.Log
import dev.doona.android.engine.Status
import dev.doona.android.report.AppEventLevel
import dev.doona.android.report.AppEvents
import dev.doona.android.report.VpnStopCause

/**
 * The VPN lane's log. Messages carry command names, error codes, counts and durations only: never URLs, node addresses,
 * credentials or DNS names, and never an exception message, which may quote any of them (`plans/v1/core-api.md`).
 * Each message is also an app event of the diagnostic report ([AppEvents]), which relies on that.
 */
internal object VpnLog {
    private const val TAG = "doona.vpn"

    fun info(message: String) {
        Log.i(TAG, message)
        AppEvents.record(AppEventLevel.Info, message)
    }

    /** [atEpochMs] dates the event when it happened before it was learnt, as a previous process's end. */
    fun warn(message: String, atEpochMs: Long = System.currentTimeMillis()) {
        Log.w(TAG, message)
        AppEvents.record(AppEventLevel.Warn, message, atEpochMs)
    }

    fun stop(cause: VpnStopCause) = when (cause.level) {
        AppEventLevel.Info -> info(cause.eventText)
        AppEventLevel.Warn -> warn(cause.eventText)
    }

    fun action(command: String, phase: String, outcome: String, code: String, elapsedMs: Long? = null) {
        val event = AppEvents.action(command, phase, outcome, code, elapsedMs)
        when (event.level) {
            AppEventLevel.Info -> Log.i(TAG, event.text)
            AppEventLevel.Warn -> Log.w(TAG, event.text)
        }
    }

    /** A user's [request] the controller dropped: [status] and [generation] are what it saw. Always false, for an `accept` lambda. */
    fun refused(request: String, status: Status, generation: Long, cause: VpnStopCause? = null): Boolean {
        warn("$request refused${cause?.let { " cause=${it.name}" }.orEmpty()} status=${status.logName()} generation=$generation")
        return false
    }
}

/** The status by a fixed name: release builds shrink class names, and the report keeps only these. */
private fun Status.logName(): String = when (this) {
    Status.Stopped -> "Stopped"
    Status.Starting -> "Starting"
    is Status.Running -> "Running"
    Status.Stopping -> "Stopping"
    is Status.Failed -> "Failed"
}
