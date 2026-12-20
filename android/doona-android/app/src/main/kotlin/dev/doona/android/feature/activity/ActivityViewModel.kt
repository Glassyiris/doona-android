package dev.doona.android.feature.activity

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.doona.android.engine.Engine
import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import dev.doona.android.engine.Mode
import dev.doona.android.engine.Status
import dev.doona.android.feature.attempt
import dev.doona.android.feature.connections.AfterSwitch
import dev.doona.android.feature.connections.RouteSwitch
import dev.doona.android.feature.errorCode
import dev.doona.android.feature.localnetwork.LocalNetworkAccess
import dev.doona.android.feature.localnetwork.retested
import dev.doona.android.feature.model.CoreNodePlaces
import dev.doona.android.feature.model.NodePlaces
import dev.doona.android.feature.model.RvDay
import dev.doona.android.feature.model.RvRouteMode
import dev.doona.android.feature.model.rvUsageDays
import dev.doona.android.feature.model.rvUsageToday
import dev.doona.android.honk.HonkRule
import dev.doona.android.honk.HonkRuntimeMode
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeCatalog
import dev.doona.android.honk.NativeProbes
import dev.doona.android.honk.NativeRouting
import dev.doona.android.honk.NativeRuntime
import dev.doona.android.honk.epochMs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId

/**
 * 活動's state holder. [ui] maps honk to the RV page: its profile (subscriptions, nodes, groups, rules) and its mode read
 * by [load], the rules' bytes and today's usage read every [USAGE_MS] and the traffic every [tickMs] while someone
 * collects [ui], and not otherwise; the lists are mapped on [work]. The mode is honk's, none while honk publishes none, and switches
 * only while honk says it is writable ([modeWritable]); the tunnel's status and disconnecting stay with [engine]. It never
 * connects: that needs the activity for the VPN consent, so the page's connect goes to the route. A latency test probes
 * every node through honk and reads the profile again, then tells [onTested], since 節點 keeps its own read. A failed mode switch or test stays as [RvActivityUi.failure]
 * until it is retried or the next attempt succeeds; a failed read keeps what was shown.
 */
class ActivityViewModel internal constructor(
    private val engine: Engine,
    api: NativeApi,
    crashOffered: StateFlow<Boolean>,
    work: CoroutineDispatcher,
    private val clock: () -> Long,
    private val zone: () -> ZoneId,
    online: Flow<Boolean> = flowOf(true),
    refusals: ConnectRefusals = ConnectRefusals(),
    places: NodePlaces = CoreNodePlaces,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    tickMs: Long = TICK_MS,
    private val after: AfterSwitch = AfterSwitch { _, change -> change() },
    private val reachable: suspend () -> Boolean = { online.first() },
    private val onTested: () -> Unit = {},
    private val onMode: (HonkRuntimeMode) -> Unit = {},
    private val localNetwork: LocalNetworkAccess = LocalNetworkAccess { true },
) : ViewModel() {
    private val catalog = NativeCatalog(api)
    private val routing = NativeRouting(api)
    private val runtime = NativeRuntime(api)
    private val probes = NativeProbes(api)
    private val failure = MutableStateFlow<RvActivityFailure?>(null)
    private val running = MutableStateFlow(emptySet<RvActivityAttempt>())
    private val profile = MutableStateFlow<Result<HonkProfile>?>(null)
    private val native = MutableStateFlow<HonkRuntimeMode?>(null)
    private val exit = MutableStateFlow<ExitAnswer?>(null)
    private var reading: Job? = null

    /** Each profile with its nodes, mapped once per read, not on each outbound read. */
    private val profileNodes = profile.map { it to honkActivityNodes(it?.getOrNull(), places) }

    /**
     * The rules with their bytes and today's bytes by the local hour, read now and every [USAGE_MS] while collected; a
     * failed read keeps the last one. honk adds to its usage each second while the app is seen.
     */
    private val usage: Flow<Pair<List<HonkRule>?, RvDay?>> = flow {
        var rules: List<HonkRule>? = null
        var today: RvDay? = null
        while (true) {
            today = runCatching { rvUsageToday(rvUsageDays(runtime.usage(days = TODAY_USAGE_DAYS), zone()), Instant.ofEpochMilli(clock()).atZone(zone())) }.getOrNull() ?: today
            emit(rules to today)
            delay(USAGE_MS)
            rules = runCatching { routing.rules().rules }.getOrNull() ?: rules
        }
    }.flowOn(io).distinctUntilChanged()

    /** The hero's traffic, read now and every [tickMs] while collected. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val traffic = engine.status.transformLatest { status ->
        emit(status to ActivityTraffic())
        if (status is Status.Running) {
            emitAll(
                flow {
                    while (true) {
                        emit(status to activityTraffic(runCatching { runtime.traffic() }.getOrNull(), runCatching { runtime.history(HERO_SECONDS) }.getOrNull()))
                        delay(tickMs)
                    }
                }.flowOn(io),
            )
        }
    }

    /** honk's mode and 全域's pin while it publishes them; none until then, as the engine's own mode may not be what honk runs. */
    private val pendingMode = MutableStateFlow<Mode?>(null)
    internal val switchingTo: StateFlow<Mode?> = pendingMode
    private val mode = combine(native, pendingMode) { confirmed, pending -> (pending ?: confirmed?.engineMode) to confirmed?.target }

    /** Whether the mode action can switch honk's mode now. */
    internal val modeWritable: StateFlow<Boolean> = native.map { it?.writable == true }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    private val lists =
        combine(profileNodes, mode, usage) { (result, nodes), (mode, pin), (rules, today) ->
            val now = clock()
            val profile = result?.getOrNull()
            activityCatalog(ActivityData(profile, mode, rules ?: profile?.rules, now, hourOf(now, zone()), pin, today), nodes) to result?.exceptionOrNull()?.errorCode()
        }.flowOn(work)

    /** The steadied network as the notices last saw it, to tell when it came back. */
    @Volatile
    private var networkUp = true

    private val signals = combine(online.onEach(::networkChanged), refusals.vpn, refusals.notifications, refusals.systemStopped, ::ActivitySignals)

    private val flags = combine(engine.ready, crashOffered, failure, signals, running) { ready, crash, failed, signals, running ->
        Flags(ready, crash, failed, signals, RvActivityAttempt.TestLatency in running)
    }

    internal val status = engine.status
    internal val ui: StateFlow<RvActivityUi> =
        combine(lists, traffic, flags, exit) { (lists, error), (status, traffic), flags, exit ->
            activityModel(lists, status, traffic, flags.crash, flags.ready, flags.failure, flags.signals, error, flags.testing, exit)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initial(crashOffered.value))

    init {
        // A read made before honk opened, or while it was in recovery, failed: read again once it answers.
        viewModelScope.launch { engine.ready.drop(1).filter { it }.collect { load() } }
    }

    /** A network that came back clears a failed latency test; the next test is the user's to start. */
    private fun networkChanged(up: Boolean) {
        if (up && !networkUp) failure.update { it?.takeUnless { failed -> failed.attempt == RvActivityAttempt.TestLatency } }
        networkUp = up
    }

    /** Reads honk's profile, a failed read keeping the last one, and its mode, which an applied configuration resets. */
    fun load() {
        reading?.cancel()
        if (profile.value?.isFailure == true) profile.value = null
        reading = viewModelScope.launch {
            launch { readMode() }
            val result = withContext(io) { runCatching { readHonkProfile(catalog, routing) } }
            if (result.isSuccess || profile.value?.isSuccess != true) profile.value = result
        }
    }

    /**
     * Asks honk for the public address of each way out 活動 shows while connected, once and not again until the way out or
     * the connection changes. The page runs this while it is on screen: the query goes through the node, for up to 8
     * seconds, and honk takes 30 a minute. A failed one leaves 「—」, and is asked again when the page is next shown.
     */
    internal suspend fun watchExit() = ui.map { it.exitQuery }.distinctUntilChanged().collectLatest { query ->
        if (query == null || query == exit.value?.query) return@collectLatest
        withContext(io) { runCatching { exitOf(query.way) }.getOrNull() }?.let { exit.value = ExitAnswer(query, it) }
    }

    /**
     * Reads the profile again at once, when the tunnel gets to Running and every [PROFILE_MS], as honk's selections, and so the node
     * and its exit, move without the page. Local calls only; the page runs this while it is on screen.
     */
    internal suspend fun watchProfile() = coroutineScope {
        launch {
            while (true) {
                // A failure keeps its page, which has its own retry, instead of blinking to the skeleton.
                if (profile.value?.isSuccess == true) load()
                delay(PROFILE_MS)
            }
        }
        engine.status.map { it is Status.Running }.distinctUntilChanged().drop(1).filter { it }.collect { load() }
    }

    private fun exitOf(way: WayOut): RvExit? {
        val answer = way.groupId?.let(probes::groupExitIp) ?: probes.nodeExitIp(way.nodeId)
        return (answer.ipv4?.ip ?: answer.ipv6?.ip)?.let { RvExit(it, epochMs(answer.observedAt)) }
    }

    private suspend fun readMode() {
        native.value = withContext(io) { runCatching { runtime.mode() }.getOrNull() }
    }

    internal fun retryHeld(expected: Status.Failed) = engine.retryHeld(expected)

    fun onAction(action: ActivityAction) {
        when (action) {
            ActivityAction.Disconnect -> engine.disconnect()

            is ActivityAction.SetMode -> attempt(RvActivityAttempt.SwitchMode, action) {
                pendingMode.value = action.mode
                try {
                    switchMode(action.mode)
                } finally {
                    pendingMode.value = null
                }
            }

            ActivityAction.TestLatency -> attempt(RvActivityAttempt.TestLatency, action) { testAll() }

            ActivityAction.Retry -> failure.value?.let { onAction(it.retry) }
        }
    }

    /** Publishes [mode] in honk, keeping Global's pin, and shows what honk then runs; after a failure, reads it again. */
    private suspend fun switchMode(mode: Mode): Result<Unit> = withContext(io) {
        attempt {
            after.switch(RouteSwitch.Mode) { native.value = runtime.setMode(mode).also(onMode) }
        }
    }.onFailure { readMode() }

    /** Probes every group's nodes and every node in no group, then reads the profile again for their results. Nodes Android's local network refusal failed are tested again once access is allowed ([retested]). With no network ([reachable]), fails at once: probes would record every node as failed. */
    private suspend fun testAll(): Result<Unit> = withContext(io) {
        if (!reachable()) return@withContext Result.failure(EngineException(ErrorCode.Offline))
        val snapshot = profile.value?.getOrNull()
        runCatching<Unit> {
            val results = probes.groups(snapshot?.groups ?: catalog.groups(), snapshot?.nodes ?: catalog.nodes())
            if (localNetwork.retested(results, catalog, probes, io).refused) throw EngineException(ErrorCode.LocalNetwork)
        }
    }.also {
        load()
        onTested()
    }

    /**
     * Runs [call] unless one of its [kind] is still running: a second test would race the first, the last to end deciding
     * the banner, and a second mode switch would start from the mode shown before honk answered the first. Its failure is
     * shown until the next attempt, its success clears what was shown.
     */
    private fun attempt(kind: RvActivityAttempt, action: ActivityAction, call: suspend () -> Result<Unit>) {
        if (kind in running.value) return
        running.update { it + kind }
        viewModelScope.launch {
            try {
                val code = call().exceptionOrNull()?.errorCode()
                failure.value = code?.let { RvActivityFailure(kind, it, action) }
            } finally {
                running.update { it - kind }
            }
        }
    }

    /** Before the first mapping: the live status and mode over empty lists, shown as loading. */
    private fun initial(crashOffered: Boolean): RvActivityUi {
        val now = clock()
        val data = ActivityData(null, native.value?.engineMode, null, now, hourOf(now, zone()))
        val empty = activityCatalog(data, ActivityNodes(emptyList(), allFailed = false))
        return activityModel(empty, engine.status.value, ActivityTraffic(), crashOffered, engine.ready.value, null)
    }

    private class Flags(val ready: Boolean, val crash: Boolean, val failure: RvActivityFailure?, val signals: ActivitySignals, val testing: Boolean)

    companion object {
        /** Two UTC days cover any local day across UTC-12..+14 and DST transitions. */
        const val TODAY_USAGE_DAYS = 2

        /** How often 活動 reads the rules' bytes and today's usage while it is shown. */
        const val USAGE_MS = 5_000L
        const val PROFILE_MS = 30_000L

        /** honk samples its traffic once a second. */
        const val TICK_MS = 1_000L

        /** The hero draws the last minute. */
        const val HERO_SECONDS = 60

        /**
         * 活動 over honk ([api]) with the crash offer it shows ([crashOffered]: `CrashOffer.offered`), whether a network is
         * up ([online], already steadied by [steadyOnline]; [reachable] reads it unsteadied, for the latency test) and what the user refused on the way to connecting ([refusals]).
         */
        internal fun factory(engine: Engine, api: NativeApi, crashOffered: StateFlow<Boolean>, online: Flow<Boolean>, refusals: ConnectRefusals, after: AfterSwitch, onMode: (HonkRuntimeMode) -> Unit, localNetwork: LocalNetworkAccess, onTested: () -> Unit, reachable: suspend () -> Boolean): ViewModelProvider.Factory = viewModelFactory {
            initializer { ActivityViewModel(engine, api, crashOffered, Dispatchers.Default, System::currentTimeMillis, ZoneId::systemDefault, online, refusals, after = after, reachable = reachable, onTested = onTested, onMode = onMode, localNetwork = localNetwork) }
        }
    }
}

/** honk's profile as 活動 reads it, through [catalog] and [routing]. Blocks. */
internal suspend fun readHonkProfile(catalog: NativeCatalog, routing: NativeRouting): HonkProfile {
    val rules = routing.rules()
    val snapshot = catalog.snapshot()
    val groups = snapshot.groups
    return HonkProfile(
        providers = snapshot.providers,
        nodes = snapshot.nodes,
        groups = groups,
        mainGroup = rules.fallback.outbound.takeIf { name -> groups.any { it.name == name } },
        ruleCount = rules.rules.size,
        rules = rules.rules,
    )
}

/** The outbound mode 活動 shows and the node its outbound card names; each null when honk names none. */
internal data class MainOutbound(val mode: RvRouteMode?, val node: String?)

/** [MainOutbound] read from honk, with no node in Direct. Blocks. */
internal fun readMainOutbound(api: NativeApi): MainOutbound {
    val runtime = NativeRuntime(api).mode()
    val mode = runtime.engineMode?.routeMode()
    if (mode == null || mode == RvRouteMode.Direct) return MainOutbound(mode, null)
    val catalog = NativeCatalog(api)
    val leaf = outboundLeaf(runtime.target.takeIf { mode == RvRouteMode.Global }, { id -> ifPresent { catalog.group(id) } }) {
        val name = NativeRouting(api).fallbackOutbound()
        if (name == "direct" || name == "block") null else catalog.summaries().firstOrNull { it.name == name }?.let { ifPresent { catalog.group(it.id) } }
    }
    return MainOutbound(mode, leaf?.let { id -> ifPresent { catalog.node(id).name } })
}

private inline fun <T> ifPresent(read: () -> T): T? = try {
    read()
} catch (e: EngineException) {
    if (e.code != ErrorCode.NotFound) throw e
    null
}

/** Where [epochMs] falls in its local day in [zone], in hours from midnight. */
internal fun hourOf(epochMs: Long, zone: ZoneId): Float {
    val time = Instant.ofEpochMilli(epochMs).atZone(zone).toLocalTime()
    return time.toSecondOfDay() / SECONDS_PER_HOUR
}

private const val SECONDS_PER_HOUR = 3_600f
