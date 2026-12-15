package dev.doona.android.vpn

import android.os.SystemClock
import dev.doona.android.data.network.BootstrapDns
import dev.doona.android.engine.ErrorCode
import dev.doona.android.engine.FailureReason
import dev.doona.android.engine.PerApp
import dev.doona.android.engine.Status
import dev.doona.android.engine.trafficHeld
import dev.doona.android.report.VpnStopCause
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Serializes capture changes; accepting a command invalidates any older command before it can publish. */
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
    /** 設定's 關閉 IPv6, read at each start as [perApp] is. */
    private val ipv6Off: suspend () -> Boolean = { false },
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
    private var systemOwned = false // Guarded by lock: Android started it, so a start that fails is retried too.
    private var recovery: Job? = null // Guarded by lock; set only while waiting to retry.
    private var recoveryDelayMs = FIRST_RECOVERY_DELAY_MS // Guarded by lock.
    private var runningSinceMs: Long? = null // Guarded by lock; null until the session first reaches Running.
    private var revoking = false // Guarded by lock; a pending revoke owns teardown.
    private val commands = Channel<TunnelCommand>(Channel.UNLIMITED)

    private var watcherJob: Job? = null // Owned by the command lane; stop joins it before restarting.
    private var lastEpoch = 0L // Guarded by lock.
    private var coreRunning = false // Touched only by run().
    private var laneTun: Tun? = null // Keep the original fd open so honk losing its duplicate cannot remove the VPN.
    private var laneSetup: TunSetup? = null // Owned by run(): what laneTun was built from.
    private var reinstalls = 0 // Guarded by lock; see TunSetup.reinstalls.
    private var heldStartError: String? = null // Owned by run(): the error from the start on laneTun, if any.
    private var capturedAtMs: Long? = null // Touched only by run(): when the capture honk runs started.
    private var captureFailed = false // Guarded by lock: honk reported that capture dead.
    private var tunRoutes6 = emptyList<Ipv6Prefix>() // Guarded by lock; empty when IPv6 is blocked.
    private var network: BootstrapDns? = null // Guarded by lock: latest underlying network observed by callback or start.
    private var lastLive: BootstrapDns? = null // Guarded by lock: the live read the last start took.
    private var awaitingLink = false // Guarded by lock: the first report after a live read may just echo it.
    private val _networkEpoch = MutableStateFlow(0L)
    val networkEpoch = _networkEpoch.asStateFlow()
    private val opening = MutableStateFlow(false) // Set by run() while a start waits in opener.open(), which nothing bounds.
    private var dns: BootstrapDns? = null // Touched only by run(), like coreRunning: what the running tunnel has.
    private var userIpv6Off = false // Touched only by run(): the setting the last start read.

    private var handled = 0L // Guarded by lock; written only by run(): the generation of the last command it finished.

    /** Executes commands in order until cancelled. The owner launches it once, off the main thread. */
    suspend fun run() = try {
        runCommands()
    } finally {
        // If cancellation arrived in JNI, the lane still owns the capture it just started.
        withContext(NonCancellable) { stopCapture() }
    }

    private suspend fun runCommands() {
        for (command in commands) {
            when (command) {
                is TunnelCommand.RefreshDns -> if (command.epoch == networkEpoch.value) applyNetworkReport(command.dns)

                is TunnelCommand.Open -> {
                    if (isCurrent(command.generation)) open(command)
                    synchronized(lock) { handled = command.generation }
                }

                is TunnelCommand.Close -> runClose(command)
            }
        }
    }

    /**
     * Shows [Status.Starting] before the service exists. The service's [start] must carry the returned generation.
     * A held tunnel or recovery wait retries on the existing service without returning a new start request.
     */
    fun requestStart(): Long? = synchronized(lock) {
        if (_status.value is Status.Failed && _session.value.recovering) {
            if (rebuild { true } == null) VpnLog.refused("connect", _status.value, generation)
            return null
        }
        if ((_status.value as? Status.Running)?.rebuildFailure != null || _status.value.trafficHeld) {
            if (rebuild() == null) VpnLog.refused("connect", _status.value, generation)
            return null
        }
        if (!_status.value.ended) return null.also { VpnLog.refused("connect", _status.value, generation) }
        generation++
        host = null
        request = generation
        show(generation, Status.Starting)
        generation
    }

    fun retryHeld(expected: Status.Failed) = rebuild {
        expected.captureRequest != 0L && expected.captureRequest == request &&
            if (expected.trafficHeld) it.trafficHeld else (it as? Status.Running)?.rebuildFailure == expected
    }

    /** Unlike the last published Session, this also reflects a disconnect after a failed start. */
    val currentRequest: Long get() = synchronized(lock) { request }

    fun sessionAction(action: (Status) -> Unit): Runnable = synchronized(lock) {
        val observed = _session.value
        val requested = request
        Runnable { synchronized(lock) { if (_session.value === observed && request == requested) action(observed.status) } }
    }

    /** Retries the failed start [requested] after a restore, unless a stop or a newer start replaced it. */
    fun restartAfterRestore(requested: Long): Long? = synchronized(lock) {
        val status = _status.value
        if (requested == 0L || requested != request || _session.value.recovering || !(status.ended || status.trafficHeld)) return null
        requestStart()
    }

    /** Takes a system start without an app request. Only a system-owned session retries a first start that failed. */
    fun startSystem(host: TunHost, foreground: (Long) -> VpnStartBlock? = { null }): Long? = synchronized(lock) {
        val canStart = _status.value.ended && !_session.value.recovering
        val block = foreground(if (canStart) generation + 1 else request)
        systemOwned = systemOwned || canStart || _status.value.active
        if (!canStart) return null
        request = ++generation
        enqueueStart(generation, host, block)
        generation
    }

    /** Builds the tunnel [requested]; false when a stop or another command replaced the request before it arrived. */
    fun start(host: TunHost, requested: Long, startBlock: VpnStartBlock? = null): Boolean = synchronized(lock) {
        if (requested != generation || _status.value != Status.Starting || this.host != null) return false
        enqueueStart(requested, host, startBlock)
        true
    }

    private fun enqueueStart(g: Long, host: TunHost, startBlock: VpnStartBlock? = null) {
        runningSinceMs = null
        recoveryDelayMs = FIRST_RECOVERY_DELAY_MS
        this.host = host
        show(g, Status.Starting)
        commands.trySend(TunnelCommand.Open(g, host, startBlock))
    }

    /** Updates capture coverage immediately; the lane installs missing NAT64 routes and updates honk's resolvers. */
    fun refreshBootstrapDns(epoch: Long, network: Long?, servers: List<String>, nat64: String? = null, validated: Boolean = false, ipv6Route: Boolean = true) {
        synchronized(lock) {
            if (epoch != _networkEpoch.value) return
            val next = BootstrapDns(network, servers, nat64, validated, ipv6Route)
            if (awaitingLink) {
                awaitingLink = false
                if (next == this.network) return
            }
            this.network = next
            val held = _status.value as? Status.Failed
            if (held?.trafficHeld == true) {
                val covered = coversNat64()
                val session = _session.value
                if (held.routesCovered != covered) show(generation, held.copy(routesCovered = covered), recovering = session.recovering, startError = session.startError)
            }
            commands.trySend(TunnelCommand.RefreshDns(epoch, next))
        }
    }

    /** Also invalidates an unfinished restore after a failed start. A revoke already in progress owns teardown. */
    fun stop(cause: VpnStopCause = VpnStopCause.InApp, expectedRequest: Long? = null) {
        close(accept = {
            if (expectedRequest != null && expectedRequest != request) return@close VpnLog.refused("disconnect", it, generation, cause)
            val stopping = canStop(it)
            request = 0
            if (!stopping) return@close VpnLog.refused("disconnect", it, generation, cause)
            host?.cancelRestart()
            true
        }, terminal = Status.Stopped, cause = cause)
    }

    fun revoke(host: TunHost, cause: VpnStopCause = VpnStopCause.SystemRevoked, awaitTakeover: (suspend () -> Boolean)? = null) {
        synchronized(lock) {
            if (this.host !== host || revoking) return
            revoking = true
            request = 0
            // Supersede even an in-flight close: only this probe can classify a takeover.
            close({ true }, Status.Failed(FailureReason.Revoked), cause, awaitTakeover = awaitTakeover)
        }
    }

    /** Ends only the session this service took, including one it can no longer resume after a restore. */
    fun release(host: TunHost, cause: VpnStopCause = VpnStopCause.ServiceDestroyed): Boolean = close({ ownsSession(host, it) }, Status.Stopped, cause)

    private fun ownsSession(host: TunHost, status: Status): Boolean {
        if (this.host !== host || !canStop(status)) return false
        request = 0
        return true
    }

    private fun canStop(status: Status) = status.active || _session.value.recovering || (status == Status.Stopping && host != null && request != 0L)

    /** The start [requested] never reached the service: ends it, unless the service took it or a newer command replaced it. */
    fun abandon(requested: Long) {
        close({ requested == generation && host == null }, Status.Stopped, cause = null)
    }

    /**
     * Shows an open failure before any session, so the UI does not wait for the core; a start retries. Once
     * a command took a generation, that session's own terminal status stands.
     */
    fun unavailable(failure: CoreState.Failed) = synchronized(lock) {
        if (generation == 0L) show(generation, Status.Failed(failure.reason), startError = failure.error)
    }

    /** Rebuilds with the current per-app policy and IPv6 choice, keeping a usable capture until replacement. */
    fun rebuild() = rebuild { it.active }

    /** Rebuilds on a new tun, now or at the next start: a listed app installed again has a new uid, which the old tun does not capture. */
    fun rebuildForReinstall() = synchronized(lock) {
        reinstalls++
        rebuild()
    }

    private fun rebuild(accept: (Status) -> Boolean) = submit(Status.Starting, accept = { host != null && accept(it) }) { g ->
        recovery?.cancel()
        recovery = null
        TunnelCommand.Open(g, checkNotNull(host))
    }

    /** Only the observed generation may fail; two generations may have the same running timestamp. */
    fun coreStopped(observed: Session, reason: FailureReason = FailureReason.CoreStopped, cause: VpnStopCause = VpnStopCause.EngineFailure) {
        close({ it is Status.Running && _session.value == observed }, Status.Failed(reason, trafficHeld = true), cause)
    }

    private fun close(accept: (Status) -> Boolean, terminal: Status, cause: VpnStopCause?, awaitTakeover: (suspend () -> Boolean)? = null): Boolean {
        val g = submit(Status.Stopping, accept) { g ->
            if (!terminal.trafficHeld) {
                systemOwned = false
                recovery?.cancel()
                recovery = null
            } else if (runningSinceMs?.let { clock() - it >= STABLE_SESSION_MS } == true) {
                recoveryDelayMs = FIRST_RECOVERY_DELAY_MS
            }
            if (awaitTakeover == null && cause != null) VpnLog.stop(cause)
            TunnelCommand.Close(g, terminal, awaitTakeover, cause)
        } ?: return false
        // A blocked native start can keep the lane from reaching stop. Opening honk holds no tun and is unbounded.
        val bound = startBoundMs + stopDeadlineMs + if (awaitTakeover == null) 0 else TAKEOVER_WAIT_MS
        scope.launch {
            opening.first { !it }
            delay(bound)
            // Under the lock, so the stop cannot publish its status between this check and the kill.
            synchronized(lock) {
                if (generation == g && handled < g) {
                    VpnLog.action("stop", "deadline", "failed", ErrorCode.Internal.name, bound)
                    killProcess()
                }
            }
        }
        return true
    }

    private suspend fun runClose(command: TunnelCommand.Close) {
        if (!isCurrent(command.generation)) return
        // Keep the capture until takeover is decided. Disconnect is already fenced by Stopping.
        val taken = command.awaitTakeover?.let { withTimeoutOrNull(TAKEOVER_WAIT_MS) { it() } == true }
        val begun = System.nanoTime()
        if (taken != null && isCurrent(command.generation)) VpnLog.stop(if (taken) VpnStopCause.OtherVpn else checkNotNull(command.cause))
        val failure = (command.terminal as? Status.Failed)?.takeIf { it.trafficHeld }
        if (failure == null) stopCapture() else stopCore().also { core.logTunnelExit() }
        synchronized(lock) {
            if (command.generation == generation) {
                if (command.cause != null) VpnLog.action("stop", "complete", "ok", "ok", (System.nanoTime() - begun) / 1_000_000)
                val terminal = failure?.copy(routesCovered = coversNat64(), captureRequest = request)
                    ?: if (taken == false) Status.Stopped else command.terminal
                if (failure != null && failure.reason != FailureReason.IncompatibleCore) {
                    scheduleRecovery(command.generation, terminal)
                } else {
                    if (terminal.ended) host = null
                    revoking = false
                    show(command.generation, terminal)
                }
            }
            handled = command.generation
        }
    }

    /** A failed retry and a new core death both consume the next delay for this session. */
    private fun scheduleRecovery(g: Long, failure: Status, startError: String? = null) {
        val wait = recoveryDelayMs
        recoveryDelayMs = (wait * 2).coerceAtMost(MAX_RECOVERY_DELAY_MS)
        recovery = scope.launch {
            delay(wait)
            synchronized(lock) {
                if (generation == g) rebuild { true }
            }
        }
        show(g, failure, recovering = true, startError = startError)
    }

    /** The new generation, or null when [accept] refused the current status. */
    private inline fun submit(next: Status, accept: (Status) -> Boolean, command: (Long) -> TunnelCommand): Long? = synchronized(lock) {
        if (!accept(_status.value)) return null
        generation++
        show(generation, next, recovering = next == Status.Starting && _session.value.recovering)
        // Queued under the lock, so the queue order is the generation order.
        commands.trySend(command(generation))
        generation
    }

    private fun isCurrent(g: Long) = synchronized(lock) { g == generation }

    /** Publishes [status] only if [g] is still the latest generation. A start honk refused for its configuration is not retried. */
    private fun publish(g: Long, status: Status, startBlock: VpnStartBlock? = null, startError: String? = null): Boolean = synchronized(lock) {
        (g == generation).also { current ->
            if (current) {
                if (status is Status.Failed && (_session.value.recovering || (systemOwned && !status.trafficHeld)) && startBlock == null &&
                    status.reason !in NO_RECOVERY && startError?.let(::isConfigError) != true
                ) {
                    scheduleRecovery(g, status, startError.takeIf { status.trafficHeld })
                } else {
                    if (status.ended) {
                        host = null
                        systemOwned = false
                    }
                    if (status is Status.Running) runningSinceMs = clock()
                    show(g, status, startBlock, startError = startError)
                }
            }
        }
    }

    /**
     * The rebuild [g] failed for [reason] before the capture it was to replace ended: the session goes on with that one
     * and says why. False when there is none to keep: no tunnel ran, honk failed meanwhile, or the core is unusable.
     */
    private fun keepCapture(g: Long, reason: FailureReason): Boolean = synchronized(lock) {
        val since = capturedAtMs ?: return false
        if (runningSinceMs == null || captureFailed || reason == FailureReason.IncompatibleCore) return false
        // A superseded rebuild leaves the capture to the command that replaced it.
        if (g == generation) {
            show(g, Status.Running(since, Status.Failed(reason, captureRequest = request)))
            if (watcherJob == null) watch()
        }
        true
    }

    /** The caller holds [lock]. */
    private fun show(
        g: Long,
        status: Status,
        startBlock: VpnStartBlock? = null,
        recovering: Boolean = false,
        startError: String? = null,
    ) {
        // A flow collector may miss a short-lived session or its terminal status before the next start.
        if (status.ended && !_status.value.ended) endDebugCapture()
        // Publish the session first: a status collector can read session.value as soon as it wakes.
        _session.value = Session(g, status, startBlock, recovering, startError, request)
        _status.value = status
    }

    private suspend fun open(command: TunnelCommand.Open) {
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
                if (!keepCapture(g, failure.reason)) finishFailedStart(g, failure)
            }

            publish(g, Status.Running(capturedAtMs ?: System.currentTimeMillis())) -> {
                watch()
                VpnLog.action("start", "complete", "ok", "ok", ms)
            }

            else -> VpnLog.action("start", "complete", "superseded", "ok", ms)
        }
    }

    private suspend fun finishFailedStart(g: Long, failure: StartFailure) {
        stopCore()
        synchronized(lock) {
            if (g != generation) return
            if (laneTun != null && runningSinceMs != null) {
                if (failure.error != null) heldStartError = failure.error
                val status = Status.Failed(failure.reason, trafficHeld = true, routesCovered = coversNat64(), captureRequest = request)
                publish(g, status, startError = heldStartError)
            } else {
                closeTun()
                if (runningSinceMs != null) VpnLog.stop(VpnStopCause.EngineFailure)
                publish(g, Status.Failed(failure.reason), startError = failure.error)
            }
        }
    }

    /** Null once honk runs the tunnel, or when a newer command superseded [g] before the tun was built. */
    private suspend fun startCore(g: Long, host: TunHost): StartFailure? {
        opening.value = true
        val opened = try {
            // Checked once the close deadline can see the flag: a close before this waits for no open.
            if (!isCurrent(g)) return null
            opener.open()
        } finally {
            opening.value = false
        }
        if (opened is CoreState.Failed) return StartFailure(opened.reason, opened.error)
        val routing = AppRouting.resolve(perApp(), host.selfPackage, host::installed) ?: return StartFailure(FailureReason.NoAllowedApps)
        val mtu = host.mtu
        userIpv6Off = ipv6Off()
        expireDebugCapture()?.join()
        if (!isCurrent(g)) return null
        // The active network can be the VPN itself. Only then fall back to the last underlying network.
        val snapshot = synchronized(lock) {
            val live = host.bootstrapDns()
            if (live.network != null) {
                // The live read is doona's default network, the callback's the best-matching one. Unchanged since the last
                // start, the live read is nothing newer, and the callback's network stands: a start and its report agree.
                val read = live.takeUnless { it == lastLive } ?: network?.takeIf { it.network != null } ?: live
                lastLive = live
                // Android timestamps neither link nor loss callbacks. Re-register to get a fresh ordered stream;
                // even callbacks still queued on the main looper belong to the old registration.
                _networkEpoch.value++
                awaitingLink = true
                network = read
            }
            network ?: live
        }
        return startWithTun(g, host, routing, userIpv6Off || snapshot.lacksIpv6(), mtu, snapshot)
    }

    private suspend fun startWithTun(g: Long, host: TunHost, routing: AppRouting, noIpv6: Boolean, mtu: Int, snapshot: BootstrapDns): StartFailure? {
        if (!isCurrent(g)) return null
        val nat64 = if (noIpv6) null else TunRoutes.nat64Route(snapshot.nat64)
        val setup = TunSetup(routing, noIpv6, mtu, nat64, synchronized(lock) { reinstalls })
        val previous = laneTun
        // While Android replaces a tun, traffic goes around both for some 40 ms, so one with the same setup stays.
        val kept = previous?.takeIf { setup == laneSetup }
        val tun = kept ?: host.establish(routing, noIpv6, mtu, nat64) ?: return StartFailure(FailureReason.VpnNotEstablished)
        laneTun = tun
        laneSetup = setup
        heldStartError = null
        synchronized(lock) { tunRoutes6 = if (noIpv6) emptyList() else TunRoutes.IPV6 + listOfNotNull(nat64) }
        try {
            if (previous !== tun) previous?.close()
        } finally {
            stopCore()
        }
        if (!isCurrent(g)) return null
        coreRunning = true // If JNI throws, stop must confirm it reclaimed its duplicate.
        val error = core.startTunnel(tun.fd, mtu, snapshot.servers.joinToString(","), noIpv6, host.protector, host.owners)
        if (error != null) {
            coreRunning = false
            return StartFailure(FailureReason.StartFailed, coreStartError(error))
        }
        capturedAtMs = System.currentTimeMillis()
        // Reports queued during the start come next and are compared with the network the start read.
        dns = snapshot.forDns()
        return null
    }

    private fun applyNetworkReport(next: BootstrapDns) {
        // Without a tunnel honk still downloads subscriptions, and Android has no resolv.conf for it to fall back on.
        if (coreRunning || opener.state.value.let { it != null && it !is CoreState.Failed }) updateDns(next.forDns())
        // A network that gained or lost IPv6 rebuilds as a changed setting does: decided now, from the latest report; one a later one undid asks for nothing.
        if (coreRunning || laneTun != null) synchronized(lock) { if (!coversNat64() || checkNotNull(laneSetup).ipv6Differs(userIpv6Off, network ?: next)) rebuild() }
    }

    private fun updateDns(next: BootstrapDns) {
        val last = dns
        val effective = if (last != null && next.network == last.network && next.servers.isEmpty()) next.copy(servers = last.servers) else next
        if (effective == last) return
        // Keep the first successful validation for this link. Losing validation does not invalidate honk's connections.
        if (last != null && !effective.validated && effective == last.copy(validated = false)) return
        try {
            core.networkChanged(effective.servers.joinToString(","))
            dns = effective
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            VpnLog.warn("networkChanged failed: ${e.javaClass.simpleName}")
        } catch (e: LinkageError) {
            opener.disable()
            coreStopped(_session.value, FailureReason.IncompatibleCore, VpnStopCause.NetworkUpdateFailed)
        }
    }

    private fun coversNat64() = tunRoutes6.isEmpty() || TunRoutes.nat64Route(network?.nat64)?.let { prefix -> tunRoutes6.any { prefix in it } } != false

    /** Follows the running capture until it ends. A rebuild that keeps it hands it to a later session. */
    private fun watch() {
        val since = synchronized(lock) { lastEpoch }
        watcherJob = scope.launch {
            val epoch = try {
                val event = core.awaitFailure(since)
                if (event.isEmpty()) return@launch
                failureEpoch(event)
            } catch (e: CancellationException) {
                throw e
            } catch (_: LinkageError) {
                opener.disable()
                captureDied(FailureReason.IncompatibleCore)
                return@launch
            } catch (_: Exception) {
                captureDied()
                return@launch
            }
            synchronized(lock) {
                if (epoch > lastEpoch) {
                    lastEpoch = epoch
                    captureDied()
                }
            }
        }
    }

    /** Fails the running session; during a rebuild there is none, and [keepCapture] reads the flag instead. */
    private fun captureDied(reason: FailureReason = FailureReason.CoreStopped) = synchronized(lock) {
        captureFailed = true
        coreStopped(_session.value, reason)
    }

    private fun closeTun() {
        val tun = laneTun
        laneTun = null
        heldStartError = null
        tun?.close()
    }

    private suspend fun stopCapture() = try {
        closeTun()
    } finally {
        stopCore()
    }

    private suspend fun stopCore() {
        if (!coreRunning) return
        coreRunning = false
        capturedAtMs = null
        core.stopTunnelWithWatchdog(scope, stopDeadlineMs, killProcess) {
            withContext(NonCancellable) { watcherJob?.join() }
            watcherJob = null
        }
        synchronized(lock) { captureFailed = false }
    }

    companion object {
        const val START_BOUND_MS = 10_000L
        const val STOP_DEADLINE_MS = 5_000L
        private const val TAKEOVER_WAIT_MS = 3_000L
        private const val FIRST_RECOVERY_DELAY_MS = 1_000L
        private const val MAX_RECOVERY_DELAY_MS = 60_000L
        private const val STABLE_SESSION_MS = 60_000L
    }
}
