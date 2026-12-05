package dev.doona.android.feature.activity

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.doona.android.engine.Engine
import dev.doona.android.engine.Mode
import dev.doona.android.engine.Status
import dev.doona.android.feature.errorCode
import dev.doona.android.feature.model.CoreNodePlaces
import dev.doona.android.feature.model.NodePlaces
import dev.doona.android.feature.model.RvDay
import dev.doona.android.feature.model.rvUsageDays
import dev.doona.android.feature.model.rvUsageToday
import dev.doona.android.honk.HonkModeTarget
import dev.doona.android.honk.HonkRule
import dev.doona.android.honk.HonkRuntimeMode
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeCatalog
import dev.doona.android.honk.NativeProbes
import dev.doona.android.honk.NativeRouting
import dev.doona.android.honk.NativeRuntime
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId

/**
 * 活動's state holder. [ui] maps honk to the RV page: its profile (subscriptions, nodes, groups, rules) and its mode read
 * by [load], the rules' bytes read every [USAGE_MS], today's usage once a minute and the traffic every [tickMs] while someone
 * collects [ui], and not otherwise; the lists are mapped on [work]. The mode is honk's, none while honk publishes none, and switches
 * only while honk says it is writable ([modeWritable]); the tunnel's status and disconnecting stay with [engine]. It never
 * connects: that needs the activity for the VPN consent, so the page's connect goes to the route. A latency test probes
 * every node through honk and reads the profile again. A failed mode switch or test stays as [RvActivityUi.failure]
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
) : ViewModel() {
    private val catalog = NativeCatalog(api)
    private val routing = NativeRouting(api)
    private val runtime = NativeRuntime(api)
    private val probes = NativeProbes(api)
    private val failure = MutableStateFlow<RvActivityFailure?>(null)
    private val running = MutableStateFlow(emptySet<RvActivityAttempt>())
    private val profile = MutableStateFlow<Result<HonkProfile>?>(null)
    private val native = MutableStateFlow<HonkRuntimeMode?>(null)
    private var reading: Job? = null

    /** Each profile with its nodes, mapped once per read, not on each outbound read. */
    private val profileNodes = profile.map { it to honkActivityNodes(it?.getOrNull(), places) }

    /**
     * The rules with their bytes, read now and every [USAGE_MS], and today's bytes by the local hour, read now and every
     * [USAGE_EVERY]th time, while collected; a failed read keeps the last one.
     */
    private val usage: Flow<Pair<List<HonkRule>?, RvDay?>> = flow {
        var rules: List<HonkRule>? = null
        var today: RvDay? = null
        var reads = 0
        while (true) {
            rules = runCatching { routing.rules().rules }.getOrNull() ?: rules
            // honk adds to its hourly usage once a minute: reading it each round would only repeat it.
            if (reads++ % USAGE_EVERY == 0) {
                today = runCatching { rvUsageToday(rvUsageDays(runtime.usage(), zone()), Instant.ofEpochMilli(clock()).atZone(zone())) }.getOrNull() ?: today
            }
            emit(rules to today)
            delay(USAGE_MS)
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
    private val mode: Flow<Pair<Mode?, HonkModeTarget?>> = native.map { it?.engineMode to it?.target }

    /** Whether the mode action can switch honk's mode now. */
    internal val modeWritable: StateFlow<Boolean> = native.map { it?.writable == true }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    private val lists =
        combine(profileNodes, mode, usage) { (result, nodes), (mode, pin), (rules, today) ->
            val now = clock()
            activityCatalog(ActivityData(result?.getOrNull(), mode, rules, now, hourOf(now, zone()), pin, today), nodes) to result?.exceptionOrNull()?.errorCode()
        }.flowOn(work)

    private val signals = combine(online, refusals.vpn, refusals.notifications, ::ActivitySignals)

    private val flags = combine(engine.ready, crashOffered, failure, signals, running) { ready, crash, failed, signals, running ->
        Flags(ready, crash, failed, signals, RvActivityAttempt.TestLatency in running)
    }

    internal val status = engine.status
    internal val ui: StateFlow<RvActivityUi> =
        combine(lists, traffic, flags) { (lists, error), (status, traffic), flags ->
            activityModel(lists, status, traffic, flags.crash, flags.ready, flags.failure, flags.signals, error, flags.testing)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initial(crashOffered.value))

    init {
        // A read made before honk opened, or while it was in recovery, failed: read again once it answers.
        viewModelScope.launch { engine.ready.drop(1).filter { it }.collect { load() } }
    }

    /** Reads honk's profile, a failed read keeping the last one, and its mode, which an applied configuration resets. */
    fun load() {
        reading?.cancel()
        if (profile.value?.isFailure == true) profile.value = null
        reading = viewModelScope.launch {
            readMode()
            val result = withContext(io) { runCatching { readHonkProfile(catalog, routing) } }
            if (result.isSuccess || profile.value?.isSuccess != true) profile.value = result
        }
    }

    private suspend fun readMode() {
        native.value = withContext(io) { runCatching { runtime.mode() }.getOrNull() }
    }

    fun onAction(action: ActivityAction) {
        when (action) {
            ActivityAction.Disconnect -> engine.disconnect()
            is ActivityAction.SetMode -> attempt(RvActivityAttempt.SwitchMode, action) { switchMode(action.mode) }
            ActivityAction.TestLatency -> attempt(RvActivityAttempt.TestLatency, action) { testAll() }
            ActivityAction.Retry -> failure.value?.let { onAction(it.retry) }
        }
    }

    /** Publishes [mode] in honk, keeping Global's pin, and shows what honk then runs; after a failure, reads it again. */
    private suspend fun switchMode(mode: Mode): Result<Unit> =
        withContext(io) { runCatching { runtime.setMode(mode) } }
            .onSuccess { native.value = it }
            .onFailure { readMode() }
            .map {}

    /** Probes every group's direct members, then reads the profile again for their results. */
    private suspend fun testAll(): Result<Unit> = withContext(io) {
        val snapshot = profile.value?.getOrNull()
        runCatching<Unit> { probes.groups(snapshot?.groups ?: catalog.groups(), snapshot?.nodes ?: catalog.nodes()) }
    }.also { load() }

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
        /** How often 活動 reads the rules' bytes while it is shown. */
        const val USAGE_MS = 5_000L

        /** Today's usage is read on one round of [USAGE_MS] in this many: once a minute, as often as honk adds to it. */
        const val USAGE_EVERY = 12

        /** honk samples its traffic once a second. */
        const val TICK_MS = 1_000L

        /** The hero draws the last minute. */
        const val HERO_SECONDS = 60

        /**
         * 活動 over honk ([api]) with the crash offer it shows ([crashOffered]: `CrashOffer.offered`), whether a network is
         * up ([online], already steadied by [steadyOnline]) and what the user refused on the way to connecting ([refusals]).
         */
        fun factory(engine: Engine, api: NativeApi, crashOffered: StateFlow<Boolean>, online: Flow<Boolean>, refusals: ConnectRefusals): ViewModelProvider.Factory = viewModelFactory {
            initializer { ActivityViewModel(engine, api, crashOffered, Dispatchers.Default, System::currentTimeMillis, ZoneId::systemDefault, online, refusals) }
        }
    }
}

/** honk's profile as 活動 reads it, through [catalog] and [routing]. Blocks. */
internal fun readHonkProfile(catalog: NativeCatalog, routing: NativeRouting): HonkProfile {
    val rules = routing.rules()
    val groups = catalog.groups()
    return HonkProfile(
        providers = catalog.providers(),
        nodes = catalog.nodes(),
        groups = groups,
        mainGroup = rules.fallback.outbound.takeIf { name -> groups.any { it.name == name } },
        ruleCount = rules.rules.size,
    )
}

/** The main node 活動's outbound card names, read from honk: none in Direct, nor when honk names none. Blocks. */
internal fun readMainNodeName(api: NativeApi, places: NodePlaces = CoreNodePlaces): String? {
    val mode = NativeRuntime(api).mode()
    val profile = readHonkProfile(NativeCatalog(api), NativeRouting(api))
    val data = ActivityData(profile, mode.engineMode, rules = null, nowEpochMs = 0, nowHour = 0f, pin = mode.target)
    return activityCatalog(data, honkActivityNodes(profile, places)).node?.name
}

/** Where [epochMs] falls in its local day in [zone], in hours from midnight. */
internal fun hourOf(epochMs: Long, zone: ZoneId): Float {
    val time = Instant.ofEpochMilli(epochMs).atZone(zone).toLocalTime()
    return time.toSecondOfDay() / SECONDS_PER_HOUR
}

private const val SECONDS_PER_HOUR = 3_600f
