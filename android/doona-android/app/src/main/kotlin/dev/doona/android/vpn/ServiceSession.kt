package dev.doona.android.vpn

import dev.doona.android.engine.Status
import dev.doona.android.engine.trafficHeld
import kotlinx.coroutines.flow.collectLatest

/** A session that can be disconnected. */
internal val Status.active: Boolean get() = this is Status.Starting || this is Status.Running || trafficHeld

/**
 * A status and the generation that set it: a later session that repeats a status is still a new value. [startError] is
 * honk's `EmbedStartError` JSON when honk refused the start. [request] names the last session requested, or 0 after
 * a stop.
 */
internal data class Session(
    val generation: Long,
    val status: Status,
    val startBlock: VpnStartBlock? = null,
    val recovering: Boolean = false,
    val startError: String? = null,
    val request: Long = 0,
)

/**
 * The session one [DoonaVpnService] instance started, followed until it ends. The status alone cannot tell: a start
 * that fails at once can replace [Status.Starting] before the service looks, and a failure that repeats the one before
 * is an equal value. The generation of the start the service took can. Confined to the main thread.
 */
internal class ServiceSession(private val controller: TunnelController) {
    private var generation = NONE

    /** True while a session this instance started has not ended. */
    val open: Boolean get() = generation != NONE

    /** Takes the start the engine requested as [requested]; ignored when a stop or a newer command replaced it. */
    fun start(host: TunHost, requested: Long, startBlock: VpnStartBlock? = null): Boolean {
        if (!controller.start(host, requested, startBlock)) return false.also { VpnLog.warn("service start ignored requested=$requested") }
        generation = requested
        return true
    }

    fun startSystem(host: TunHost, foreground: (Long) -> VpnStartBlock? = { null }): Boolean {
        generation = controller.startSystem(host, foreground) ?: return false
        return true
    }

    /** Reports held captures separately; [end] runs once when a session this instance started ends. */
    suspend fun follow(held: suspend (Session?) -> Unit = {}, end: (Session) -> Unit) {
        var wasHeld = false
        controller.session.collectLatest { session ->
            if (!open || session.generation < generation) return@collectLatest
            if (session.status.trafficHeld) {
                wasHeld = true
                held(session)
            } else {
                if (wasHeld) {
                    wasHeld = false
                    held(null)
                }
                if (session.status.ended && !session.recovering) {
                    generation = NONE
                    end(session)
                }
            }
        }
    }

    private companion object {
        const val NONE = 0L
    }
}
