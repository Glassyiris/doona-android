package dev.doona.android.feature.policies

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.doona.android.R
import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import dev.doona.android.engine.Mode
import dev.doona.android.feature.errorCode
import dev.doona.android.feature.localnetwork.LocalNetworkAccess
import dev.doona.android.feature.model.CoreNodePlaces
import dev.doona.android.feature.model.NodePlaces
import dev.doona.android.feature.model.RvPolicyState
import dev.doona.android.feature.model.RvRuleMatch
import dev.doona.android.feature.subscriptions.refreshAsking
import dev.doona.android.honk.HonkConfig
import dev.doona.android.honk.HonkDnsRules
import dev.doona.android.honk.HonkModePin
import dev.doona.android.honk.HonkRuntimeMode
import dev.doona.android.honk.HonkSource
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeCatalog
import dev.doona.android.honk.NativeConfig
import dev.doona.android.honk.NativeProbes
import dev.doona.android.honk.NativeRouting
import dev.doona.android.honk.NativeRuntime
import dev.doona.android.honk.SelectionNetwork
import dev.doona.android.honk.daeCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 策略 on honk's native API: its groups, nodes, subscriptions, rules, the file its routing is in and its DNS rules, read
 * into a profile on [io] at start, after each change made here, and on 重試, with honk's mode (an applied configuration
 * resets it to 規則). The changes go to honk; the mode switches only while honk says it is writable, and the mode shown is
 * the one honk answers with, none while honk publishes none. A read that fails keeps the profile shown and shows
 * its failure with 重試. [places] places the nodes by name; [clock] is now, for the subscriptions' end dates.
 */
internal class PoliciesViewModel(
    private val api: NativeApi,
    private val clock: () -> Long = System::currentTimeMillis,
    private val places: NodePlaces = CoreNodePlaces,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val localNetwork: LocalNetworkAccess = LocalNetworkAccess { true },
) : ViewModel() {
    /** The node order, which honk does not have. */
    private val local = MutableStateFlow(RvPolicyState())
    private val read = MutableStateFlow<PolicyRead?>(null)
    private val failure = MutableStateFlow<PolicyFailure?>(null)
    private val native = MutableStateFlow<HonkRuntimeMode?>(null)
    private val running = MutableStateFlow(emptySet<PolicyAction>())

    /** The call that failed last, for the banner's 重試; null once an attempt succeeds. */
    private var retry: (() -> Unit)? = null
    private var reading: Job? = null

    val uiState: StateFlow<PoliciesUiState> =
        combine(native, read, local, failure, running, ::policiesUiState)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), current())

    /** Reads honk again; a read still running gives way to it. */
    fun load() {
        reading?.cancel()
        reading = viewModelScope.launch {
            native.value = withContext(io) { runCatching { NativeRuntime(api).mode() }.getOrNull() }
            try {
                read.value = withContext(io) { readPolicies() }
                failure.update { it?.takeIf { failed -> failed.action != PolicyAction.Read } }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                retry = ::load
                failure.value = PolicyFailure(PolicyAction.Read, error.errorCode())
            }
        }
    }

    /**
     * The page changed its state to [next]. What differs from the state shown goes to honk: the mode with 全域's pin when
     * one was picked (no group's selection changes), the two switches and the main group's node. A tap on the mode
     * already shown changes nothing (16c22b3). The order stays here.
     */
    fun onChange(next: RvPolicyState) {
        val shown = uiState.value
        // honk-gap:node-order
        local.update { it.copy(nodeSort = next.nodeSort) }
        val read = read.value ?: return
        val pinned = next.globalTarget.takeIf { it != shown.state.globalTarget }
        val mode = next.mode
        if (shown.state.modeWritable && mode != null && (mode != shown.state.mode || pinned != null)) {
            val kind = if (read.policies.groups.any { it.id == pinned }) "group" else "node"
            perform(PolicyAction.Mode, reread = false) { switchMode(engineMode(mode), pinned?.let { HonkModePin(kind, it) }) }
        }
        if (next.blockAds != shown.state.blockAds) {
            perform(PolicyAction.Ads) { adsEdit(read.config, read.dns, next.blockAds)?.let { (source, text) -> NativeConfig(api).replace(source, text) } }
        }
        val routing = read.routing
        if (next.blockQuic != shown.state.blockQuic && routing?.template != null) {
            perform(PolicyAction.Quic) { NativeConfig(api).replace(routing.source, routing.withBlockQuic(next.blockQuic)) }
        }
        val main = shown.profile?.main ?: return
        val picked = next.choices[main.id]
        if (picked != null && picked != main.selectedId) {
            val groups = read.policies.groups.associateBy { it.id }
            val member = groups[main.id]?.let { memberFor(it, picked, groups) } ?: picked
            perform(PolicyAction.MainNode) { NativeCatalog(api).select(main.id, member, SelectionNetwork.Both) }
        }
    }

    /** Publishes [mode] and [pin] in honk and shows what honk then runs; after a failure, reads the mode again. */
    private fun switchMode(mode: Mode, pin: HonkModePin?) {
        val runtime = NativeRuntime(api)
        try {
            native.value = runtime.setMode(mode, pin)
        } catch (error: Exception) {
            native.value = runCatching { runtime.mode() }.getOrNull()
            throw error
        }
    }

    /** Probes the members of every group. */
    fun testAll() {
        val groups = read.value?.policies?.groups ?: return
        // honk-gap:local-network: probes do not distinguish local-network denial.
        perform(PolicyAction.TestAll) { NativeProbes(api).groups(groups) }
    }

    /** Refreshes every subscription, one after another in honk's order; the first failure is the one shown. */
    fun updateSubscriptions() {
        val ids = read.value?.policies?.subscriptions?.map { it.id } ?: return
        perform(PolicyAction.Update) {
            val catalog = NativeCatalog(api)
            var first: Exception? = null
            for (id in ids) {
                currentCoroutineContext().ensureActive()
                try {
                    catalog.refreshAsking(id, localNetwork)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (first == null) first = error
                }
            }
            first?.let { throw it }
        }
    }

    /**
     * Runs [call] on [io] at once, in tap order, and shows its failure when it ends, or clears the banner when it
     * succeeds; honk's changes are read back after it ([reread]). While it runs, [action] is in [PoliciesUiState.running].
     */
    private fun perform(action: PolicyAction, reread: Boolean = true, call: suspend () -> Unit) {
        running.update { it + action }
        viewModelScope.launch {
            val error = try {
                withContext(io) { call() }
                null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                error
            } finally {
                running.update { it - action }
            }
            retry = error?.let { { perform(action, reread, call) } }
            failure.value = error?.let { PolicyFailure(action, it.errorCode(), (it as? GroupRefused)?.reason) }
            if (reread) load()
        }
    }

    /**
     * The groups card's remove control: deletes the group's block from the file that writes it. honk checks the file
     * before it takes it, so a group a rule or another group still names is refused, with the banner; so is a group
     * that shares a line with other code ([groupAlone]).
     */
    fun removeGroup(id: String) {
        val name = groupName(id) ?: return
        perform(PolicyAction.RemoveGroup) {
            val native = NativeConfig(api)
            val (source, block) = groupLines(native.config(), name)
            native.replace(source, source.content.lines().filterIndexed { i, _ -> i !in block }.joinToString("\n"))
        }
    }

    /**
     * The groups card's drag: group [id] was dropped next to group [past], the last one it passed. Its block moves in its
     * file to just after [past]'s block when that is below it, or just before it when above, through the same replace as
     * [removeGroup]. Groups in different files, or sharing a line with other code, are refused with the banner, and the
     * card shows honk's order again once it reads.
     */
    fun moveGroup(id: String, past: String) {
        val name = groupName(id) ?: return
        val anchor = groupName(past) ?: return
        perform(PolicyAction.MoveGroup) {
            val native = NativeConfig(api)
            val config = native.config()
            val (source, block) = groupLines(config, name)
            val (other, at) = groupLines(config, anchor)
            if (other.id != source.id) throw GroupRefused(R.string.rv_group_other_file)
            val all = source.content.lines()
            val rest = all.filterIndexed { i, _ -> i !in block }
            val insert = if (at.first > block.last) at.last + 1 - block.count() else at.first
            native.replace(source, (rest.take(insert) + all.slice(block) + rest.drop(insert)).joinToString("\n"))
        }
    }

    private fun groupName(id: String): String? = read.value?.policies?.groups?.firstOrNull { it.id == id }?.name

    /**
     * Group [name]'s file and lines in [config]: its block and the comment lines directly above it, which move and go with
     * it (a blank line ends them). Refused when the block shares a line with other code (as3-01).
     */
    private fun groupLines(config: HonkConfig, name: String): Pair<HonkSource, IntRange> {
        val (source, block) = groupBlock(config, name) ?: throw EngineException(ErrorCode.NotFound)
        if (!groupAlone(source, block)) throw GroupRefused(R.string.rv_group_shared_line)
        val lines = source.content.lines()
        var first = block.first
        while (first > 0 && lines[first - 1].isNotBlank() && daeCode(lines[first - 1]).isEmpty()) first--
        return source to (first..block.last)
    }

    /** The banner's 重試: makes the failed call again, as it was first made. */
    fun retry() {
        retry?.invoke()
    }

    private fun readPolicies(): PolicyRead {
        val policies = HonkPolicyRead.read(api)
        val config = NativeConfig(api).config()
        val dns = NativeRouting(api).dnsRules()
        val routing = HonkRouting.of(config)
        return PolicyRead(policies, config, dns, routing, policies.profile(places, clock(), routing, pausedRules(config)))
    }

    private fun current() = policiesUiState(native.value, read.value, local.value, failure.value, running.value)

    companion object {
        fun factory(api: NativeApi, localNetwork: LocalNetworkAccess): ViewModelProvider.Factory = viewModelFactory {
            initializer { PoliciesViewModel(api, localNetwork = localNetwork) }
        }
    }
}

/** A group change the app refuses before honk sees it; the banner says [reason]. */
private class GroupRefused(@StringRes val reason: Int) : Exception()

/** One read of honk for 策略: what the profile was drawn from, kept for the changes made on it. */
private class PolicyRead(
    val policies: HonkPolicyRead,
    val config: HonkConfig,
    val dns: HonkDnsRules,
    val routing: HonkRouting?,
    val profile: RvPolicyProfile,
)

/**
 * The page's state: the mode and 全域's pin as honk ([native]) publishes them, none while it publishes none; the two
 * switches as honk runs them, the order from [local].
 */
private fun policiesUiState(native: HonkRuntimeMode?, read: PolicyRead?, local: RvPolicyState, failure: PolicyFailure?, running: Set<PolicyAction>) = PoliciesUiState(
    loading = read == null && failure?.action != PolicyAction.Read,
    empty = read?.policies?.let {
        it.subscriptions.isEmpty() && it.nodes.none { node -> node.providerId != null } && it.groups.isEmpty() &&
            it.rules.fallback.source == null && read.profile.rules.all { rule -> rule.match == RvRuleMatch.Rest }
    } == true,
    state = RvPolicyState(
        mode = native?.engineMode?.let(::rvRouteMode),
        blockAds = read?.dns?.let(::blocksAds) ?: false,
        blockQuic = read?.routing?.blockQuic ?: false,
        nodeSort = local.nodeSort,
        globalTarget = native?.target?.id,
        modeWritable = native?.writable == true,
    ),
    profile = read?.profile,
    configRev = read?.config?.revision,
    failure = failure,
    running = running,
)
