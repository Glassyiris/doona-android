package dev.doona.android.feature.policies

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.diagnostics.dnsQuery
import dev.doona.android.feature.errorCode
import dev.doona.android.honk.HonkRuleEvaluation
import dev.doona.android.honk.HonkTraceInput
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeCatalog
import dev.doona.android.honk.NativeConfig
import dev.doona.android.honk.NativeRouting
import dev.doona.android.honk.Transport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/**
 * What 路由測試 shows: the destination as typed, honk's answer for each address it traced ([results], one for an
 * address typed or a domain with none), why the last trace failed ([failure], which a later address can cause while
 * [results] keep the earlier ones), how many addresses went untraced ([untraced], for the cap or for a failure), and for a domain
 * that gave no address [noAddress] with the DNS error, null when DNS answered with nothing.
 */
@Immutable
internal data class RouteTraceUiState(
    val query: RvTraceQuery = RvTraceQuery("", DEFAULT_PORT),
    val results: List<RvTraceResult> = emptyList(),
    val noAddress: RvNoAddress? = null,
    val failure: ErrorCode? = null,
    val untraced: Int = 0,
    val running: Boolean = false,
) {
    val result: RvTraceResult? get() = results.firstOrNull()
}

/**
 * A domain traced without a destination IP; [cause] is why DNS gave none, null when it answered with no address.
 * [timedOut]: the DNS query timed out, which [cause] ([ErrorCode.DnsFailed]) alone does not say.
 */
@Immutable
internal data class RvNoAddress(val cause: ErrorCode?, val timedOut: Boolean = false)

/**
 * 路由測試 on honk's native API: 測試 asks `POST /routing/trace` how the running generation routes the destination, a domain with the address honk's DNS gives it, then
 * names the deciding rule by its file and line from `GET /rules` and `GET /config` of that same generation, and the node
 * the target group uses from the catalog. The trace simulates the configured rules: it does not apply honk's live mode.
 * [carries] tells whether the tun carries a host, null when it is no address.
 */
internal class RouteTraceViewModel(
    private val api: NativeApi,
    private val carries: (String) -> Boolean?,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val state = MutableStateFlow(RouteTraceUiState())
    private var running: Job? = null

    /** The number of the latest request; an older one, cancelled or not, writes nothing. */
    @Volatile private var latest = 0

    val uiState: StateFlow<RouteTraceUiState> = state.asStateFlow()

    /** A changed destination drops the answer, which belonged to the one before. */
    fun query(query: RvTraceQuery) {
        if (state.value.query == query) return
        latest++
        running?.cancel()
        state.value = RouteTraceUiState(query)
    }

    fun trace() {
        val query = state.value.query
        val mine = ++latest
        running?.cancel()
        state.update { it.copy(running = true) }
        running = viewModelScope.launch {
            val outcome = try {
                withContext(io) {
                    val job = coroutineContext.job
                    read(query) {
                        job.ensureActive()
                        if (mine != latest) throw CancellationException("superseded")
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Traced(emptyList(), null, 0, error.errorCode())
            }
            if (mine == latest) state.update { it.copy(results = outcome.results, noAddress = outcome.noAddress, failure = outcome.failure, untraced = outcome.untraced, running = false) }
        }
    }

    /** [checkActive] throws once this request is no longer the live one; it runs before every call to honk. */
    private fun read(query: RvTraceQuery, checkActive: () -> Unit): Traced {
        val typed = traceInput(query, carries)
        val domain = typed.domain ?: return Traced(listOf(read(typed, null)), null, 0, null)
        val (addresses, missing) = addresses(domain)
        checkActive()
        if (addresses.isEmpty()) return Traced(listOf(read(typed, null)), missing, 0, null)
        val picked = pick(addresses)
        val results = mutableListOf<RvTraceResult>()
        for (address in picked) {
            checkActive()
            try {
                results += read(HonkTraceInput(typed.network, typed.dstPort, domain, address), address)
            } catch (error: EngineException) {
                if (results.isEmpty()) throw error
                return Traced(results, null, addresses.size - results.size, error.code)
            }
        }
        return Traced(results, null, addresses.size - picked.size, null)
    }

    /** One trace of [input]; [address] labels its answer, null when the destination is not a domain with an address. */
    private fun read(input: HonkTraceInput, address: String?): RvTraceResult {
        val routing = NativeRouting(api)
        val trace = routing.trace(input)
        val evaluation = trace.evaluations.first()
        val captured = input.dstIp?.let(carries)
        val uncertain = evaluation.rules.firstOrNull { it.undecided(input) }
        val matched = evaluation.rules.firstOrNull { it.result == MATCHED }
        val rules = routing.rules()
        if (uncertain != null || matched == null) {
            val at = rules.takeIf { it.generationId == trace.generationId }?.rules?.firstOrNull { it.id == uncertain?.ruleId }?.source
            return RvTraceResult(
                "",
                0,
                "",
                evaluation.outbound,
                node(evaluation.outbound, input),
                captured = captured,
                address = address,
                skipped = at?.let { it.file to it.line },
                missingInputs = evaluation.missingInputs,
            )
        }
        if (rules.generationId != trace.generationId) throw EngineException(ErrorCode.Busy)
        val winner = rules.rules.firstOrNull { it.id == matched.ruleId } ?: throw EngineException(ErrorCode.Internal)
        val at = winner.source
        val source = at?.let {
            val config = NativeConfig(api).config()
            if (config.generationId != trace.generationId) throw EngineException(ErrorCode.Busy)
            config.sources.firstOrNull { file -> file.id == it.sourceId }
        }
        val line = at?.line ?: 0
        val target = evaluation.outbound ?: winner.outbound
        return RvTraceResult(
            source?.path.orEmpty(),
            line,
            source?.content?.lineSequence()?.elementAtOrNull(line - 1)?.trim() ?: winner.expression,
            target,
            node(target, input),
            winner.isFallback,
            captured,
            address = address,
        )
    }

    /**
     * The distinct addresses honk's DNS gives [domain], in answer order, and why it gave none: the error of a failed call
     * or [ErrorCode.DnsFailed] for an address query honk answered with a failure status (TIMEOUT, REFUSED, SERVFAIL, and
     * so on inside HTTP 200), marked [RvNoAddress.timedOut] for TIMEOUT, and no cause when it answered with nothing (NODATA, NXDOMAIN).
     */
    private fun addresses(domain: String): Pair<List<String>, RvNoAddress?> = try {
        val results = api.dnsQuery(domain, bypass = false).filter { it.type in ADDRESSES }
        val found = results.flatMap { it.answers }.filter { it.type in ADDRESSES }.map { it.data }.distinct()
        val failed = results.filter { it.status !in DNS_ANSWERED }
        found to when {
            found.isNotEmpty() -> null
            failed.isEmpty() -> RvNoAddress(null)
            else -> RvNoAddress(ErrorCode.DnsFailed, timedOut = failed.any { it.status == DNS_TIMEOUT })
        }
    } catch (error: EngineException) {
        emptyList<String>() to RvNoAddress(error.errorCode())
    }

    /** The node the group [target] uses for [input], null when it is no group. */
    private fun node(target: String?, input: HonkTraceInput): String? {
        val catalog = NativeCatalog(api)
        val group = target?.let { catalog.summaries().firstOrNull { it.name == target } } ?: return null
        val pick = catalog.group(group.id).runtime.selection.let { if (input.network == Transport.Udp) it.udp else it.tcp }
        return pick?.let { catalog.nodes().firstOrNull { node -> node.id == (it.resolvedLeafNodeId ?: it.memberId) }?.name }
    }

    companion object {
        fun factory(api: NativeApi, carries: (String) -> Boolean?): ViewModelProvider.Factory = viewModelFactory {
            initializer { RouteTraceViewModel(api, carries) }
        }
    }
}

/** What one request found: [untraced] addresses were left out or came after a failure, which [failure] names. */
private class Traced(val results: List<RvTraceResult>, val noAddress: RvNoAddress?, val untraced: Int, val failure: ErrorCode?)

/** At most [MAX_ADDRESSES] of [addresses], up to two of each family first, the rest filling from either, in answer order. */
internal fun pick(addresses: List<String>): List<String> {
    val v4 = addresses.filter { ':' !in it }
    val v6 = addresses.filter { ':' in it }
    val first = v4.take(PER_FAMILY) + v6.take(PER_FAMILY)
    val chosen = first + (v4.drop(PER_FAMILY) + v6.drop(PER_FAMILY)).take(MAX_ADDRESSES - first.size)
    return addresses.filter { it in chosen }
}

/** An address typed as the host goes as `dst_ip` (IPv6 with or without brackets), anything else as `domain`. */
internal fun traceInput(query: RvTraceQuery, carries: (String) -> Boolean?): HonkTraceInput {
    val host = query.host.trim().removePrefix("[").removeSuffix("]")
    val network = if (query.proto == RvTraceProto.Udp) Transport.Udp else Transport.Tcp
    val port = query.port.toInt()
    return if (carries(host) != null) HonkTraceInput(network, port, dstIp = host) else HonkTraceInput(network, port, domain = host)
}

/** Whether honk could not tell if the rule matches [input]; a rule on domains does not match an address typed alone. */
private fun HonkRuleEvaluation.undecided(input: HonkTraceInput): Boolean =
    result == INDETERMINATE && !(input.domain == null && missingInputs == listOf("domain"))

private const val MAX_ADDRESSES = 4
private const val PER_FAMILY = 2
private val DNS_ANSWERED = setOf("NOERROR", "NXDOMAIN", "NODATA")
private const val DNS_TIMEOUT = "TIMEOUT"
private val ADDRESSES = setOf("A", "AAAA")
private const val MATCHED = "matched"
private const val INDETERMINATE = "indeterminate"
private const val DEFAULT_PORT = "443"
