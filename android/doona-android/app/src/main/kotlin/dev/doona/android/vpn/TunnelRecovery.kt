package dev.doona.android.vpn

import dev.doona.android.data.network.BootstrapDns
import dev.doona.android.engine.ErrorCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Bounded exponential recovery backoff and timer ownership for one tunnel session (guarded by `TunnelController.lock`). */
internal class RecoveryBackoff {
    private var delayMs = FIRST_RECOVERY_DELAY_MS
    private var attempts = 0
    private var job: Job? = null

    fun reset() {
        delayMs = FIRST_RECOVERY_DELAY_MS
        attempts = 0
    }

    fun cancel() {
        job?.cancel()
        job = null
    }

    fun resetIfStable(runningSinceMs: Long?, nowMs: Long) {
        if (runningSinceMs != null && nowMs - runningSinceMs >= STABLE_SESSION_MS) reset()
    }

    /** Returns the next retry delay in ms, or null once [MAX_RECOVERY_ATTEMPTS] retries have been spent. */
    fun nextDelayMs(): Long? {
        if (attempts >= MAX_RECOVERY_ATTEMPTS) return null
        attempts++
        return delayMs.also { delayMs = (it * 2).coerceAtMost(MAX_RECOVERY_DELAY_MS) }
    }

    /** Schedules [onFire] after the next delay; returns false once [MAX_RECOVERY_ATTEMPTS] are exhausted. */
    fun schedule(scope: CoroutineScope, lock: Any, onFire: () -> Unit): Boolean {
        val wait = nextDelayMs() ?: return false
        job = scope.launch {
            delay(wait)
            synchronized(lock) { onFire() }
        }
        return true
    }

    companion object {
        const val FIRST_RECOVERY_DELAY_MS = 1_000L
        const val MAX_RECOVERY_DELAY_MS = 60_000L
        const val STABLE_SESSION_MS = 60_000L
        const val MAX_RECOVERY_ATTEMPTS = 10
    }
}

/** Underlying network, NAT64 coverage and bootstrap DNS reconciliation for [TunnelController]. */
internal class BootstrapNetworkTracker {
    private var tunRoutes6 = emptyList<Ipv6Prefix>()
    private var network: BootstrapDns? = null
    private var lastLive: BootstrapDns? = null
    private var awaitingLink = false
    private var dns: BootstrapDns? = null
    var userIpv6Off = false

    fun recordReport(next: BootstrapDns): Boolean {
        if (awaitingLink) {
            awaitingLink = false
            if (next == network) return false
        }
        network = next
        return true
    }

    fun snapshotForStart(live: BootstrapDns): Pair<BootstrapDns, Boolean> {
        var bumpEpoch = false
        if (live.network != null) {
            val read = live.takeUnless { it == lastLive } ?: network?.takeIf { it.network != null } ?: live
            lastLive = live
            bumpEpoch = true
            awaitingLink = true
            network = read
        }
        return (network ?: live) to bumpEpoch
    }

    fun updateRoutes6(noIpv6: Boolean, nat64: Ipv6Prefix?) {
        tunRoutes6 = if (noIpv6) emptyList() else TunRoutes.IPV6 + listOfNotNull(nat64)
    }

    fun coversNat64(): Boolean =
        tunRoutes6.isEmpty() || TunRoutes.nat64Route(network?.nat64)?.let { prefix -> tunRoutes6.any { prefix in it } } != false

    fun needsRebuild(laneSetup: TunSetup, next: BootstrapDns): Boolean =
        !coversNat64() || laneSetup.ipv6Differs(userIpv6Off, network ?: next)

    fun pushDns(next: BootstrapDns, core: HonkCore, opener: CoreOpener, onIncompatible: () -> Unit) {
        val last = dns
        val effective = if (last != null && next.network == last.network && next.servers.isEmpty()) next.copy(servers = last.servers) else next
        if (effective == last || (last != null && !effective.validated && effective == last.copy(validated = false))) return
        try {
            core.networkChanged(effective.servers.joinToString(","))
            dns = effective
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            VpnLog.warn("networkChanged failed: ${e.javaClass.simpleName}")
        } catch (_: LinkageError) {
            opener.disable()
            onIncompatible()
        }
    }

    fun appliedDns(applied: BootstrapDns) {
        dns = applied
    }
}

/** Launches the stop deadline watchdog once any unbounded `opener.open()` finishes. */
internal fun CoroutineScope.launchStopWatchdog(opening: StateFlow<Boolean>, boundMs: Long, lock: Any, stillPending: () -> Boolean, killProcess: () -> Unit) {
    launch {
        opening.first { !it }
        delay(boundMs)
        synchronized(lock) {
            if (stillPending()) {
                VpnLog.action("stop", "deadline", "failed", ErrorCode.Internal.name, boundMs)
                killProcess()
            }
        }
    }
}

/** Cancellable revoke takeover classification run after `stopCapture()` has already freed honk and the TUN fd. */
internal class TakeoverProbe(private val scope: CoroutineScope, private val lock: Any) {
    private var job: Deferred<Boolean>? = null
    val active: Boolean get() = job != null

    fun cancel() {
        job?.cancel()
        job = null
    }

    suspend fun await(waitMs: Long, isCurrent: () -> Boolean, awaitTakeover: suspend () -> Boolean): Boolean? {
        val probe = scope.async { withTimeoutOrNull(waitMs) { awaitTakeover() } == true }
        if (!synchronized(lock) { isCurrent().also { if (it) job = probe } }) {
            probe.cancel()
            return null
        }
        return try {
            probe.await()
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
            null
        } finally {
            synchronized(lock) { if (job === probe) job = null }
        }
    }
}

/** Watches honk's failure epoch and reports real deaths or watcher errors via [onFailure]. */
internal fun CoroutineScope.watchCapture(
    core: HonkCore,
    opener: CoreOpener,
    since: Long,
    onFailure: (Long?) -> Unit,
    onIncompatible: () -> Unit,
): Job = launch {
    val epoch = try {
        core.awaitFailure(since).takeIf { it.isNotEmpty() }?.let(::failureEpoch) ?: return@launch
    } catch (e: CancellationException) {
        throw e
    } catch (_: LinkageError) {
        opener.disable()
        return@launch onIncompatible()
    } catch (_: Exception) {
        return@launch onFailure(null)
    }
    onFailure(epoch)
}

/** Fences spurious EOF during TUN replacement and propagates real deaths if replacement fails (guarded by [lock]). */
internal class ReplaceFence(private val lock: Any) {
    private var replacing = false
    private var pendingFailure = false

    /** Caller holds [lock]. */
    fun clear() {
        replacing = false
        pendingFailure = false
    }

    /** Caller holds [lock]. Records a failure while replacing; returns true when it was fenced. */
    fun fenceFailure(): Boolean {
        if (!replacing) return false
        pendingFailure = true
        return true
    }

    /** Runs [establish] while fencing spurious EOF; clears and calls [onFencedFailure] under [lock] if replacement fails. */
    fun establish(onFencedFailure: () -> Unit, establish: () -> Tun?): Tun? {
        synchronized(lock) {
            replacing = true
            pendingFailure = false
        }
        var ok = false
        return try {
            establish().also { ok = it != null }
        } finally {
            if (!ok) {
                synchronized(lock) {
                    replacing = false
                    if (pendingFailure) {
                        pendingFailure = false
                        onFencedFailure()
                    }
                }
            }
        }
    }
}
