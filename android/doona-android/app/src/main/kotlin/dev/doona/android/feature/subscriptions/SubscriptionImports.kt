package dev.doona.android.feature.subscriptions

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.errorCode
import dev.doona.android.feature.localnetwork.LocalNetworkAccess
import dev.doona.android.feature.model.RvSubscription
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeCatalog
import dev.doona.android.honk.NativeConfig
import dev.doona.android.honk.Provider
import dev.doona.android.honk.ProviderKind
import dev.doona.android.honk.daeSubscription
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetAddress

/** What an import was asked to fetch: the link, and the name and User-Agent typed with it (null for the defaults). */
@Immutable
data class ImportRequest(val url: String, val name: String?, val userAgent: String?) {
    // The link and the User-Agent stay out of logs (D21).
    override fun toString() = "ImportRequest([redacted])"
}

/**
 * The import in flight and how the last one ended. [lastId] names the latest import started, which a page compares
 * with the one it follows; [request] is what that import fetches; [error] is how it failed and [added] the
 * subscription it added, once it ended, [degraded] when honk published its nodes while it runs degraded. [providerId]
 * is the provider the import created; [stale] is one a failed import of another request left in honk, which stays
 * named until honk removed it.
 */
@Immutable
internal data class ImportState(
    val busy: Boolean = false,
    val error: ErrorCode? = null,
    val lastId: Long = 0,
    val request: ImportRequest? = null,
    val added: RvSubscription? = null,
    val providerId: String? = null,
    val stale: String? = null,
    val degraded: Boolean = false,
)

/**
 * The one subscription import in flight, kept above the pages that add one: honk's add cannot be cancelled, so a page
 * that is left during a slow import must neither lose it nor let the page it returns to start a second one that also
 * commits. The import adds a provider to honk on [io] and runs in [scope], which outlives every page. honk requires a
 * name, so a request with none is named by its link's host; a name already in use fails with
 * [ErrorCode.DuplicateProviderName]. Creating the provider commits it; a failed first fetch retries that provider, and an
 * import with a changed request removes it before adding the new one. Before the first fetch the new entry is set to
 * fetch the subscription directly ([direct]). A first fetch honk published while it runs degraded added the
 * subscription. A create whose operation was lost is looked up by its name, not sent again.
 */
internal class SubscriptionImports(
    private val api: NativeApi,
    private val localNetwork: LocalNetworkAccess,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val current = MutableStateFlow(ImportState())
    val state: StateFlow<ImportState> = current.asStateFlow()

    /** Starts importing [request] and returns its id, or does nothing and returns null while an import is running. */
    fun start(request: ImportRequest): Long? {
        val (id, lostCreate) = claim(request) ?: return null
        scope.launch {
            val result = try {
                Result.success(add(request, lostCreate))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            }
            current.update { state ->
                state.copy(busy = false, error = result.exceptionOrNull()?.errorCode(), added = result.getOrNull()?.let { rvSubscription(it.first) }, degraded = result.getOrNull()?.second == true)
            }
        }
        return id
    }

    /** The provider [request] added, and whether honk published its nodes while it runs degraded. */
    private suspend fun add(request: ImportRequest, lostCreate: Boolean): Pair<Provider, Boolean> {
        if (onLocalNetwork(request.url) && !localNetwork.allowed()) throw EngineException(ErrorCode.LocalNetwork)
        // honk-gap:local-network
        return withContext(io) {
            val catalog = NativeCatalog(api)
            val created = catalog.target(request, lostCreate)
            current.update { it.copy(providerId = created.id) }
            val provider = catalog.direct(created)
            current.update { it.copy(providerId = provider.id) }
            try {
                catalog.refreshProvider(provider.id) to false
            } catch (error: EngineException) {
                when (error.code) {
                    ErrorCode.NotFound -> current.update { it.copy(providerId = null) }

                    // honk published the new nodes: the subscription is added, and only its count is read again.
                    ErrorCode.PublicationDegraded -> return@withContext (runCatching { catalog.provider(provider.id) }.getOrNull() ?: provider) to true

                    else -> Unit
                }
                throw error
            }
        }
    }

    /**
     * The provider [request] fetches, once the stale one is gone: the one kept from a failed first fetch while honk has
     * it, the one a lost create made, found by its name, or a new one.
     */
    private suspend fun NativeCatalog.target(request: ImportRequest, lostCreate: Boolean): Provider {
        current.value.stale?.let { stale ->
            try {
                removeProvider(stale)
            } catch (error: EngineException) {
                if (error.code != ErrorCode.NotFound) throw error
            }
            current.update { it.copy(stale = null) }
        }
        val kept = current.value.providerId?.let { id ->
            try {
                provider(id)
            } catch (error: EngineException) {
                if (error.code != ErrorCode.NotFound) throw error
                current.update { it.copy(providerId = null) }
                null
            }
        }
        val name = request.name ?: subscriptionHost(request.url)
        val listed = { providers().firstOrNull { it.kind == ProviderKind.Subscription && it.name == name } }
        return kept ?: (if (lostCreate) listed() else null) ?: try {
            addProvider(name, request.url, request.userAgent)
        } catch (error: EngineException) {
            // honk took the create; a name honk lists now is the provider it made.
            if (error.code != ErrorCode.Unconfirmed) throw error
            runCatching(listed).getOrNull() ?: throw error
        }
    }

    /**
     * [provider] once its entry sets `route: direct`, written before its first fetch: the starting configuration sends
     * the fetch to `proxy`, which has no node before the first subscription. An entry that sets a route keeps it, and
     * one doona cannot rewrite (in no file honk lets it write, or a rewrite honk refused) stays as honk has it. honk
     * reloads after the rewrite, so the provider is found again by its name.
     */
    private suspend fun NativeCatalog.direct(provider: Provider): Provider {
        val config = NativeConfig(api)
        return try {
            val (source, entry) = config.config().sources.filter { it.writable }.firstNotNullOfOrNull { source -> daeSubscription(source.content, provider.name)?.let { source to it } }
                ?: return provider
            if (entry.route != null) return provider
            config.replace(source, entry.withRoute(ROUTE_DIRECT))
            providers().firstOrNull { it.kind == ProviderKind.Subscription && it.name == provider.name } ?: provider
        } catch (_: EngineException) {
            provider
        }
    }

    /**
     * The new import's id and whether the last try of the same request lost its create's answer, or null while one runs.
     * A provider a failed import with another request left in honk becomes [ImportState.stale].
     */
    private fun claim(request: ImportRequest): Pair<Long, Boolean>? {
        while (true) {
            val seen = current.value
            if (seen.busy) return null
            val id = seen.lastId + 1
            val kept = seen.providerId.takeIf { seen.error != null }
            val same = seen.request == request
            val next = ImportState(busy = true, lastId = id, request = request, providerId = kept.takeIf { same }, stale = if (same) seen.stale else kept ?: seen.stale)
            if (current.compareAndSet(seen, next)) return id to (same && kept == null && seen.error == ErrorCode.Unconfirmed)
        }
    }
}

/**
 * An import holder on [api] that lives as long as the composition: for a host that has no app-wide one, and so no
 * local network prompt; it adds a link on the local network as if access were allowed.
 */
@Composable
internal fun rememberSubscriptionImports(api: NativeApi): SubscriptionImports {
    val scope = rememberCoroutineScope()
    return remember(api, scope) { SubscriptionImports(api, LocalNetworkAccess { true }, scope) }
}

/**
 * Refreshes provider [id]. Unless access is allowed, the provider is read again first for the route honk fetches it by
 * now: fetched straight from an address on the local network, it waits for access, and a refusal fails with
 * [ErrorCode.LocalNetwork] before honk is asked. Blocking: run it on `Dispatchers.IO`.
 */
internal suspend fun NativeCatalog.refreshAsking(id: String, localNetwork: LocalNetworkAccess): Provider {
    if (!localNetwork.isAllowed()) {
        val provider = provider(id)
        // honk-gap:local-network: a name, or a route through a group, is honk's to dial, and honk reports no refusal.
        if (provider.download?.route == "direct" && onLocalNetwork(provider.urlRedacted.orEmpty()) && !localNetwork.allowed()) throw EngineException(ErrorCode.LocalNetwork)
    }
    return refreshProvider(id)
}

/**
 * Whether [url]'s host is an address Android counts as on the local network, as the core judged the addresses it
 * dialled: private, link-local, shared (100.64.0.0/10), multicast or broadcast IPv4; unique local, link-local or
 * multicast IPv6. Only an address literal is judged; a name is honk's to look up.
 */
internal fun onLocalNetwork(url: String): Boolean {
    val host = subscriptionHost(url).removeSurrounding("[", "]")
    if (host.isEmpty() || !(':' in host || host.all { it.isDigit() || it == '.' })) return false
    // A literal: no lookup is made.
    val address = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return false
    val bytes = address.address.map { it.toInt() and 0xff }
    if (address.isLinkLocalAddress || address.isMulticastAddress) return true
    return if (address is Inet4Address) {
        address.isSiteLocalAddress || (bytes[0] == 100 && (bytes[1] and 0xc0) == 64) || bytes.all { it == 0xff }
    } else {
        (bytes[0] and 0xfe) == 0xfc
    }
}
