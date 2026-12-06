package dev.doona.android.vpn

import android.os.SystemClock
import dev.doona.android.data.network.BootstrapDns
import dev.doona.android.engine.ErrorCode
import dev.doona.android.engine.FailureReason
import dev.doona.android.engine.PerApp
import dev.doona.android.engine.Status
import dev.doona.android.honk.nativeJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/** Starting or running: a session the user has not ended. */
internal val Status.active: Boolean get() = this is Status.Starting || this is Status.Running

/** Stopped or failed: no session, and nothing left to stop. */
internal val Status.ended: Boolean get() = this is Status.Stopped || this is Status.Failed

/**
 * A status and the generation that set it: a later session that repeats a status is still a new value. [startError] is
 * honk's `EmbedStartError` JSON when honk refused the start. [request] is the generation of the start the user asked
 * for last, 0 after a stop.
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
 * Runs start, stop, rebuild and revoke one at a time (ARCH D15). Every accepted command takes a new generation at
 * once, on the caller's thread, so a stop or revoke invalidates a start that is still blocked in the core; that start
 * checks its generation before publishing [Status.Running] and stops a late success instead. Only the latest
 * generation publishes, so each one ends with at most one terminal status.
 */
internal class TunnelController(
    private val core: HonkCore,
    private val opener: CoreOpener,
    private val perApp: suspend () -> PerApp,
    /** Runs the stop watchdogs; must not share a thread with [run]. */
    private val scope: CoroutineScope,
    private val killProcess: () -> Unit,
    private val endDebugCapture: () -> Unit,
    private val expireDebugCapture: () -> Job?,
    private val startBoundMs: Long = START_BOUND_MS,
    private val stopDeadlineMs: Long = STOP_DEADLINE_MS,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private val _status = MutableStateFlow<Status>(Status.Stopped)
    val status: StateFlow<Status> = _status.asStateFlow()
    private val _session = MutableStateFlow(Session(0, Status.Stopped))

    /** [status] with its generation, for following one session to its end. */
    val session: StateFlow<Session> = _session.asStateFlow()

    private val lock = Any()
    private var generation = 0L // Guarded by lock.
    private var request = 0L // Guarded by lock; see Session.request.
    private var host: TunHost? = null // Guarded by lock; set while a session is in progress.
    private var cancelSystemRestart: (() -> Unit)? = null // Guarded by lock; null for app starts.
    private var recovery: Job? = null // Guarded by lock; set only while waiting to retry.
    private var recoveryDelayMs = FIRST_RECOVERY_DELAY_MS // Guarded by lock.
    private var runningSinceMs = 0L // Guarded by lock; elapsed time at the last Running publication.
    private val commands = Channel<Command>(Channel.UNLIMITED)

    private var watcherJob: Job? = null // Owned by the command lane; stop joins it before restarting.
    private var lastEpoch = 0L // Guarded by lock.
    private var coreRunning = false // Touched only by run().
    private var dns: BootstrapDns? = null // Touched only by run(), like coreRunning: what the running tunnel has.
    private var pendingDns: BootstrapDns? = null // Touched only by run(): the latest report, not yet given to honk.

    private var handled = 0L // Guarded by lock; written only by run(): the generation of the last command it finished.

    /** Executes commands in order until cancelled. The owner launches it once, off the main thread. */
    suspend fun run() = try {
        runCommands()
    } finally {
        // If cancellation arrived in JNI, the lane still owns the core it just started.
        withContext(NonCancellable) { stopCore() }
    }

    private suspend fun runCommands() {
        for (command in commands) {
            val commandGeneration = when (command) {
                is Command.RefreshDns -> {
                    pendingDns = command.dns
                    applyPendingDns()
                    continue
                }

                is Command.Open -> command.generation

                is Command.Close -> command.generation
            }
            stopCore()
            if (command is Command.Open && isCurrent(command.generation)) open(command)
            // The terminal status and completion are recorded together for the stop watchdog.
            synchronized(lock) {
                if (command is Command.Close && command.generation == generation) finishClose(command)
                handled = commandGeneration
            }
        }
    }

    /**
     * Shows [Status.Starting] at once, before the service exists, so a second tap or a stop sees the start; null while a
     * session is starting or running. The service's [start] must carry the returned generation.
     * During a recovery wait, Connect queues the retry immediately on the existing service instead.
     */
    fun requestStart(): Long? = synchronized(lock) {
        if (_session.value.recovering) {
            retryNow()
            return null
        }
        if (_status.value.active) return null
        generation++
        host = null
        request = generation
        show(generation, Status.Starting)
        generation
    }

    /**
     * After a restore: starts again the user's start [requested] that failed, while it is still the last one asked for
     * and nothing runs, as [requestStart] does; null otherwise, as after a stop or a newer start.
     */
    fun restartAfterRestore(requested: Long): Long? = synchronized(lock) {
        if (requested == 0L || requested != request || !_status.value.ended || _session.value.recovering) return null
        requestStart()
    }

    /** Takes a system start without an app request. Only the system-owned session can recover after core death. */
    fun startSystem(host: TunHost, startBlock: VpnStartBlock? = null, cancelRestart: () -> Unit): Long? = synchronized(lock) {
        if (!_status.value.ended || _session.value.recovering) return null
        cancelSystemRestart = cancelRestart
        recoveryDelayMs = FIRST_RECOVERY_DELAY_MS
        request = ++generation
        enqueueStart(generation, host, startBlock)
        generation
    }

    /** Builds the tunnel [requested]; false when a stop or another command replaced the request before it arrived. */
    fun start(host: TunHost, requested: Long, startBlock: VpnStartBlock? = null): Boolean = synchronized(lock) {
        if (requested != generation || _status.value != Status.Starting || this.host != null) return false
        enqueueStart(requested, host, startBlock)
        true
    }

    private fun enqueueStart(g: Long, host: TunHost, startBlock: VpnStartBlock? = null) {
        this.host = host
        show(g, Status.Starting)
        commands.trySend(Command.Open(g, host, startBlock))
    }

    /** The default [network] or its [servers] changed; while a tunnel runs honk hears of it even when the list is the same. */
    fun refreshBootstrapDns(network: Long?, servers: List<String>) {
        commands.trySend(Command.RefreshDns(BootstrapDns(network, servers)))
    }

    /** The user's stop: also after a start failed, so a restore started before it does not connect again. */
    fun stop() {
        synchronized(lock) { request = 0 }
        close(accept = { it.active || cancelSystemRestart != null }, Status.Stopped)
    }

    /** Revocation stops only the tunnel owned by this service, and cannot turn a user's stop into a drop. */
    fun revoke(host: TunHost) = close(
        accept = { this.host === host && (it.active || cancelSystemRestart != null) },
        terminal = Status.Failed(FailureReason.Revoked),
    )

    /**
     * The service [host] is going away: stops the session only if [host] took it. A service that took none, such as one
     * a disconnect sent away, leaves alone a start requested since.
     */
    fun release(host: TunHost) = close(accept = { this.host === host && (it.active || cancelSystemRestart != null) }, Status.Stopped)

    /** The start [requested] never reached the service: ends it, unless the service took it or a newer command replaced it. */
    fun abandon(requested: Long) = close(accept = { requested == generation && host == null }, Status.Stopped)

    /**
     * The core cannot be opened: shows [reason] before any session, so the UI does not wait for it; a start retries. Once
     * a command took a generation, that session's own terminal status stands.
     */
    fun unavailable(reason: FailureReason) = synchronized(lock) {
        if (generation == 0L) show(generation, Status.Failed(reason))
    }

    /** Builds the session's tunnel again with the current per-app policy; a start not yet taken reads it anyway. */
    fun rebuild() = submit(Status.Starting, accept = { it.active && host != null }) { g -> Command.Open(g, checkNotNull(host)) }

    /** Only the observed generation may fail; two generations may have the same running timestamp. */
    fun coreStopped(observed: Session, reason: FailureReason = FailureReason.CoreStopped) = close(
        accept = { it is Status.Running && _session.value == observed },
        terminal = Status.Failed(reason),
        recover = reason != FailureReason.IncompatibleCore,
    )

    private fun close(accept: (Status) -> Boolean, terminal: Status, recover: Boolean = false) {
        var cancelRestart: (() -> Unit)? = null
        val g = submit(Status.Stopping, accept) { g ->
            if (!recover) {
                cancelRestart = cancelSystemRestart
                cancelSystemRestart = null
                recovery?.cancel()
                recovery = null
            } else if (cancelSystemRestart != null && clock() - runningSinceMs >= STABLE_SESSION_MS) {
                recoveryDelayMs = FIRST_RECOVERY_DELAY_MS
            }
            Command.Close(g, terminal, recover && cancelSystemRestart != null)
        } ?: return
        cancelRestart?.invoke()
        // A start that never returns holds the runner, so the stop's own watchdog may never be armed. The runner gets
        // the start's bound plus the stop deadline to reach this command; past that only ending the process frees the tun.
        scope.launch {
            delay(startBoundMs + stopDeadlineMs)
            // Under the lock, so the stop cannot publish its status between this check and the kill.
            synchronized(lock) {
                if (handled < g) {
                    VpnLog.action("stop", "deadline", "failed", ErrorCode.Internal.name, startBoundMs + stopDeadlineMs)
                    killProcess()
                }
            }
        }
    }

    private fun finishClose(command: Command.Close) {
        if (command.recover) {
            scheduleRecovery(command.generation, command.terminal)
        } else {
            host = null
            show(command.generation, command.terminal)
        }
    }

    /** A failed retry and a new core death both consume the next delay for this system session. */
    private fun scheduleRecovery(g: Long, failure: Status) {
        val wait = recoveryDelayMs
        recoveryDelayMs = (wait * 2).coerceAtMost(MAX_RECOVERY_DELAY_MS)
        recovery = scope.launch {
            delay(wait)
            synchronized(lock) {
                if (generation == g) retryNow()
            }
        }
        show(g, failure, recovering = true)
    }

    /** Called under lock, either by the timer or a Connect tap during its wait. */
    private fun retryNow() {
        recovery?.cancel()
        recovery = null
        enqueueStart(++generation, checkNotNull(host))
    }

    /** The new generation, or null when [accept] refused the current status. */
    private inline fun submit(next: Status, accept: (Status) -> Boolean, command: (Long) -> Command): Long? = synchronized(lock) {
        if (!accept(_status.value)) return null
        generation++
        show(generation, next)
        // Queued under the lock, so the queue order is the generation order.
        commands.trySend(command(generation))
        generation
    }

    private fun isCurrent(g: Long) = synchronized(lock) { g == generation }

    /** Publishes [status] only if [g] is still the latest generation. A start honk refused is not retried. */
    private fun publish(g: Long, status: Status, startBlock: VpnStartBlock? = null, startError: String? = null): Boolean = synchronized(lock) {
        (g == generation).also { current ->
            if (current) {
                if (status is Status.Failed && startBlock == null && startError == null && cancelSystemRestart != null &&
                    status.reason !in NO_RECOVERY
                ) {
                    scheduleRecovery(g, status)
                } else {
                    if (status.ended) {
                        host = null
                        cancelSystemRestart = null
                    }
                    if (status is Status.Running) runningSinceMs = clock()
                    show(g, status, startBlock, startError = startError)
                }
            }
        }
    }

    /** The caller holds [lock]. */
    private fun show(g: Long, status: Status, startBlock: VpnStartBlock? = null, recovering: Boolean = false, startError: String? = null) {
        // A flow collector may miss a short-lived session or its terminal status before the next start.
        if (status.ended && !_status.value.ended) endDebugCapture()
        // Publish the session first: a status collector can read session.value as soon as it wakes.
        _session.value = Session(g, status, startBlock, recovering, startError, request)
        _status.value = status
    }

    private suspend fun open(command: Command.Open) {
        val (g, host) = command
        val begun = System.nanoTime()
        val failure = try {
            val block = command.startBlock
            if (block != null) {
                VpnLog.action("start", "complete", "failed", block.name)
                publish(g, Status.Failed(FailureReason.StartFailed), block)
                return
            }
            startCore(g, host)
                .also { currentCoroutineContext().ensureActive() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            StartFailure(FailureReason.StartFailed)
        } catch (_: LinkageError) {
            opener.disable()
            StartFailure(FailureReason.IncompatibleCore)
        }
        val ms = (System.nanoTime() - begun) / 1_000_000
        when {
            failure != null -> {
                VpnLog.action("start", "complete", "failed", failure.error?.let(::startErrorCode) ?: failure.reason.name, ms)
                // A start that threw after honk took the fd: honk lets it go before the failure is shown.
                stopCore()
                publish(g, Status.Failed(failure.reason), startError = failure.error)
            }

            publish(g, Status.Running(System.currentTimeMillis())) -> {
                val session = _session.value
                if (session.generation == g && session.status is Status.Running) watch(session)
                VpnLog.action("start", "complete", "ok", "ok", ms)
            }

            else -> {
                VpnLog.action("start", "complete", "superseded", "ok", ms)
                stopCore()
            }
        }
    }

    /** Null once honk runs the tunnel, or when a newer command superseded [g] before the tun was built. */
    private suspend fun startCore(g: Long, host: TunHost): StartFailure? {
        if (host.lockdownEnabled) return StartFailure(FailureReason.LockdownEnabled)
        val opened = opener.open()
        if (opened is CoreState.Failed) return StartFailure(opened.reason)
        val routing = AppRouting.resolve(perApp(), host.selfPackage, host::installed) ?: return StartFailure(FailureReason.NoAllowedApps)
        val mtu = host.mtu
        expireDebugCapture()?.join()
        if (!isCurrent(g)) return null
        // With no resolvers to read now, the last ones reported let honk resolve until the network reports again.
        val snapshot = host.bootstrapDns().takeIf { it.servers.isNotEmpty() } ?: pendingDns ?: dns ?: BootstrapDns(null, emptyList())
        return startWithTun(g, host, routing, mtu, snapshot)
    }

    private fun startWithTun(g: Long, host: TunHost, routing: AppRouting, mtu: Int, snapshot: BootstrapDns): StartFailure? {
        if (!isCurrent(g)) return null
        val tun = host.establish(routing, mtu) ?: return StartFailure(FailureReason.VpnNotEstablished)
        // honk may hold a duplicate of the fd from here: a start that throws is stopped before it is reported failed.
        coreRunning = true
        // The core duplicates the borrowed fd; ours is closed whether start returns or throws.
        val error = tun.use { core.startTunnel(it.fd, mtu, snapshot.servers.joinToString(","), host.protector) }
        if (error != null) {
            coreRunning = false
            return StartFailure(FailureReason.StartFailed, safeStartError(error))
        }
        // Reports queued during the start come next and are compared with the network the start read.
        dns = snapshot
        pendingDns = null
        return null
    }

    /**
     * Hands honk the default network's resolvers while a tunnel runs, for each new network even with the same or no
     * resolvers (honk drops its pooled connections then), and for new resolvers on the same network.
     */
    private fun applyPendingDns() {
        if (!coreRunning) return
        val next = pendingDns ?: return
        pendingDns = null
        val last = dns
        if (next == last) return
        // On the same network an empty list is a passing state, not new resolvers: honk keeps the ones it has.
        if (last != null && next.network == last.network && next.servers.isEmpty()) return
        try {
            core.networkChanged(next.servers.joinToString(","))
            dns = next
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            VpnLog.warn("networkChanged failed: ${e.javaClass.simpleName}")
        } catch (e: LinkageError) {
            opener.disable()
            coreStopped(_session.value, FailureReason.IncompatibleCore)
        }
    }

    private fun watch(session: Session) {
        val since = synchronized(lock) { lastEpoch }
        watcherJob = scope.launch {
            val epoch = try {
                val event = core.awaitFailure(since)
                if (event.isEmpty()) return@launch
                nativeJson.parseToJsonElement(event).jsonObject.getValue("epoch").jsonPrimitive.long
            } catch (e: CancellationException) {
                throw e
            } catch (_: LinkageError) {
                opener.disable()
                coreStopped(session, FailureReason.IncompatibleCore)
                return@launch
            } catch (_: Exception) {
                coreStopped(session)
                return@launch
            }
            synchronized(lock) {
                if (_session.value == session && epoch > lastEpoch) {
                    lastEpoch = epoch
                    coreStopped(session)
                }
            }
        }
    }

    private suspend fun stopCore() {
        if (!coreRunning) return
        coreRunning = false
        val begun = System.nanoTime()
        // A native call cannot be cancelled: if stop hangs, only ending the process frees the tun.
        val watchdog = scope.launch {
            delay(stopDeadlineMs)
            VpnLog.action("stop", "deadline", "failed", ErrorCode.Internal.name, stopDeadlineMs)
            killProcess()
        }
        val state = try {
            try {
                core.sampleTraffic(true)
            } catch (_: Exception) {
                VpnLog.warn("final traffic sample unavailable")
            } catch (_: LinkageError) {
                opener.disable()
            }
            core.stopTunnel().also {
                withContext(NonCancellable) { watcherJob?.join() }
                watcherJob = null
            }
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
        VpnLog.action("stop", "complete", "ok", "ok", (System.nanoTime() - begun) / 1_000_000)
    }

    /** A start that failed for [reason], with honk's `EmbedStartError` JSON when honk refused it. */
    private class StartFailure(val reason: FailureReason, val error: String? = null)

    private sealed interface Command {
        data class Open(val generation: Long, val host: TunHost, val startBlock: VpnStartBlock? = null) : Command

        data class Close(val generation: Long, val terminal: Status, val recover: Boolean) : Command

        data class RefreshDns(val dns: BootstrapDns) : Command
    }

    companion object {
        private val NO_RECOVERY = setOf(FailureReason.IncompatibleCore, FailureReason.NoAllowedApps, FailureReason.LockdownEnabled, FailureReason.VpnNotEstablished)

        /** `startTunnel` returns within this. */
        const val START_BOUND_MS = 10_000L
        const val STOP_DEADLINE_MS = 5_000L
        private const val FIRST_RECOVERY_DELAY_MS = 1_000L
        private const val MAX_RECOVERY_DELAY_MS = 60_000L
        private const val STABLE_SESSION_MS = 60_000L
    }
}
