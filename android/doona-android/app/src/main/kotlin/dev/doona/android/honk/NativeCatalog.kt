package dev.doona.android.honk

import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import dev.doona.android.engine.SubscriptionFetchDetails
import dev.doona.android.engine.SubscriptionFetchStage
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.net.URLEncoder

private val refreshes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

/** One item per subscription the app has fetched anew, for what follows a subscription's figures. */
internal val providerRefreshes: SharedFlow<Unit> = refreshes

/**
 * honk's providers, nodes, groups and selections through its native API. honk refreshes each provider on its own
 * interval, keeps selections and probes health; this class only reads and writes. Every call blocks in [NativeApi]: run
 * them on `Dispatchers.IO`.
 */
internal class NativeCatalog(private val api: NativeApi) {
    fun providers(): List<Provider> = pages { cursor ->
        api.read("GET", page("/api/v1/providers", cursor), ProviderList.serializer()).let { it.providers to it.nextCursor }
    }

    fun provider(id: String): Provider = api.read("GET", "/api/v1/providers/$id", Provider.serializer())

    /** The interval in seconds honk gives a new subscription (`create_options`), null when its create takes none. */
    fun createInterval(): Int? = api.capabilities().number("providers", "create_options", "update_interval")

    /**
     * A [userAgent] of null leaves honk's default, as an [interval] (seconds, 0: none) of null does, or one honk's create
     * does not list. A name already in use fails with [ErrorCode.DuplicateProviderName], a link already added with
     * [ErrorCode.DuplicateProviderUrl].
     */
    suspend fun addProvider(name: String, url: String, userAgent: String?, interval: Int? = null): Provider {
        val offered = interval?.takeIf { runCatching { createInterval() }.getOrNull() != null }
        val body = buildJsonObject {
            put("name", name)
            put("kind", "subscription")
            put("url", url)
            userAgent?.let { put("user_agent", it) }
            offered?.let { put("update_interval", it) }
        }
        val response = try {
            api.expect("POST", "/api/v1/providers", body.toString(), conflict = ErrorCode.Conflict)
        } catch (error: EngineException) {
            throw duplicateOf(error, name, url) ?: error
        }
        return resource(response, Provider.serializer()).also { val _ = refreshes.tryEmit(Unit) }
    }

    /**
     * honk answers 409 for a name in use and for a concurrent change alike, and refuses a link already added as an invalid
     * value; only the listed subscriptions tell them apart. Null when [error] is neither.
     */
    private fun duplicateOf(error: EngineException, name: String, url: String): EngineException? {
        if (error.code != ErrorCode.Conflict && error.code != ErrorCode.InvalidArgument) return null
        val listed = runCatching { providers().filter { it.kind == ProviderKind.Subscription } }.getOrDefault(emptyList())
        val code = when {
            listed.any { it.urlRedacted == url } -> ErrorCode.DuplicateProviderUrl
            error.code == ErrorCode.Conflict && listed.any { it.name == name } -> ErrorCode.DuplicateProviderName
            else -> return null
        }
        return EngineException(code, nativeCode = error.nativeCode)
    }

    /** Whether honk edits a subscription declared in its main file through [editProvider] (`x-honk.provider_edit`). */
    fun canEditProviders(): Boolean = api.capabilities().flag("x-honk", "provider_edit", "available")

    /**
     * Changes only the [fields] given of subscription [id]: `name`, `user_agent` (JSON null for honk's default),
     * `route` (`direct`, `routing` or a group's name) or `update_interval` in seconds (0: no periodic refresh). A new
     * User-Agent can give it a new id. A name in use fails
     * with [ErrorCode.DuplicateProviderName], a subscription not declared in honk's main file with [ErrorCode.Unsupported].
     */
    fun editProvider(id: String, fields: JsonObject): ProviderEdit = api.read(
        "PATCH",
        "/api/v1/x-honk/providers/$id",
        ProviderEdit.serializer(),
        fields.toString(),
        conflict = if ("name" in fields) ErrorCode.DuplicateProviderName else ErrorCode.Conflict,
    )

    suspend fun removeProvider(id: String) = removed("/api/v1/providers/$id")

    /** Fetches [id] now and waits for honk to publish its nodes; another refresh of it in flight fails with [ErrorCode.Busy]. */
    suspend fun refreshProvider(id: String): Provider {
        return resource(api.expect("POST", "/api/v1/providers/$id/refresh"), Provider.serializer(), fetchId = id)
            .also { val _ = refreshes.tryEmit(Unit) }
    }

    fun nodes(): List<Node> = pages { cursor ->
        api.read("GET", page("/api/v1/nodes", cursor), NodeList.serializer()).let { it.nodes to it.nextCursor }
    }

    /** One node with each health row's [HealthObservation.history]; one honk does not have fails with [ErrorCode.NotFound]. */
    fun node(id: String): Node = api.read("GET", "/api/v1/nodes/$id", Node.serializer())

    /** How honk reads [text], share links one per line, without importing any: [text] holds credentials, never log or keep it. */
    fun previewLinks(text: String): HonkNodeLinkPreview =
        api.read("POST", "/api/v1/x-honk/nodes/preview", HonkNodeLinkPreview.serializer(), buildJsonObject { put("text", text) }.toString())

    /** Adds a static node from a share link; a link honk cannot use or a name in use fails with [ErrorCode.InvalidArgument]. */
    suspend fun addNode(name: String, link: String): Node {
        val body = buildJsonObject {
            put("name", name)
            put("link", link)
        }
        return created("POST", "/api/v1/nodes", body.toString(), Node.serializer())
    }

    /** Adds a chain of two to four [hops], node names from entry to exit; a hop honk cannot bind fails with [ErrorCode.InvalidArgument]. */
    suspend fun addChain(name: String, hops: List<String>): Node {
        val body = buildJsonObject {
            put("name", name)
            put("hops", JsonArray(hops.map(::JsonPrimitive)))
        }
        return created("POST", "/api/v1/nodes", body.toString(), Node.serializer())
    }

    suspend fun removeNode(id: String) = removed("/api/v1/nodes/$id")

    /** Whether honk lets POST /nodes and DELETE /nodes/{id} change its configuration (`resources.nodes.can_manage`). */
    fun canManageNodes(): Boolean = api.capabilities().flag("nodes", "can_manage")

    /**
     * Node [id] as a share link, credentials included: never log, keep or show it. A node honk cannot write as one fails with
     * [ErrorCode.InvalidArgument], one whose link would hold honk's listener secret with [ErrorCode.SecretInContent].
     */
    fun shareLink(id: String): String = api.read("GET", "/api/v1/x-honk/nodes/$id/share-link", NodeShareLink.serializer()).link

    /** Whether honk takes a new group (`resources.groups.can_create`). */
    fun canCreateGroups(): Boolean = api.capabilities().flag("groups", "can_create")

    fun summaries(): List<GroupSummary> = api.read("GET", "/api/v1/groups", ListSerializer(GroupSummary.serializer()))

    fun groups(): List<Group> = summaries().map { group(it.id) }

    data class Snapshot(val groups: List<Group>, val nodes: List<Node>, val providers: List<Provider>)

    /** Reads independent lists together; bound the number of group documents being built in honk. */
    suspend fun snapshot(): Snapshot = coroutineScope {
        val nodes = async { nodes() }
        val providers = async { providers() }
        val groups = summaries().chunked(4).flatMap { batch -> batch.map { async { group(it.id) } }.awaitAll() }
        val loadedNodes = nodes.await()
        ColdSamples.prune(loadedNodes.mapTo(mutableSetOf()) { it.id }, groups.mapTo(mutableSetOf()) { it.id })
        Snapshot(groups, loadedNodes, providers.await())
    }

    /** One group in full; one honk does not have fails with [ErrorCode.NotFound]. */
    fun group(id: String): Group = api.read("GET", "/api/v1/groups/$id", Group.serializer())

    /** Selects [memberId] in [groupId] on [network]: a Selector's choice, or a pin on an automatic group. */
    fun select(groupId: String, memberId: String, network: SelectionNetwork) {
        val body = buildJsonObject {
            put("member_id", memberId)
            put("network", wire(network))
        }
        api.expect("PUT", "/api/v1/groups/$groupId/selection", body.toString())
    }

    /** Clears the pins on an automatic group; a Selector has none and fails with [ErrorCode.InvalidArgument]. */
    fun clearSelection(groupId: String, network: SelectionNetwork) {
        api.expect("DELETE", "/api/v1/groups/$groupId/selection?network=${wire(network)}", conflict = ErrorCode.InvalidArgument)
    }

    /** A create answers 201 with the resource, or 202 with an operation when honk runs it in the background. */
    private suspend fun <T> created(method: String, path: String, body: String, serializer: KSerializer<T>): T =
        resource(api.expect(method, path, body, conflict = ErrorCode.InvalidArgument), serializer)

    private suspend fun removed(path: String) {
        resource(api.expect("DELETE", path), DeleteCount.serializer())
    }

    /**
     * [body] is the resource itself, or the [OperationAccepted] that yields it: only the latter has an `operation_id`.
     * A poll lost after honk took the operation is [ErrorCode.Unconfirmed]: the caller reads before it sends again.
     */
    private suspend fun <T> resource(body: String, serializer: KSerializer<T>, fetchId: String? = null): T {
        val json = nativeJson.parseToJsonElement(body).jsonObject
        val result = if ("operation_id" !in json) {
            nativeJson.decodeFromJsonElement(serializer, json)
        } else {
            val href = nativeJson.decodeFromJsonElement(OperationAccepted.serializer(), json).href
            val operation = unconfirmed { api.finished(href) }
            if (operation.status == OperationStatus.Failed) throw failure(operation, fetchId)
            nativeJson.decodeFromJsonElement(serializer, checkNotNull(operation.result))
        }
        api.reloaded()
        return result
    }

    /** A refresh operation may leave its fetch details only on the provider. */
    fun failure(operation: Operation<*>, fetchId: String?): EngineException {
        val failure = checkNotNull(operation.error)
        if (fetchId == null || failure.code != "fetch_failed" || failure.fetchDetails() != null) return failure.catalogException()
        val reported = try {
            provider(fetchId).lastError?.takeIf { it.code == failure.code }
        } catch (_: EngineException) {
            null
        }
        return (reported ?: failure).catalogException()
    }
}

/**
 * A failed fetch names its stage; one that fetched text honk could not read is [ErrorCode.ParseFailed]. An operation
 * whose change honk could not record in its configuration store (`store_unavailable`) is [ErrorCode.WriteFailed]; a
 * refresh whose new nodes honk published while it runs degraded is [ErrorCode.PublicationDegraded], one whose new nodes
 * honk refused to publish, keeping the active ones, [ErrorCode.PublicationRejected].
 */
internal fun SafeError.errorCode(): ErrorCode = when {
    code == "fetch_failed" -> when (fetchStage()) {
        SubscriptionFetchStage.ParseFailed -> ErrorCode.ParseFailed
        SubscriptionFetchStage.AssetTooLarge -> ErrorCode.TooLarge
        SubscriptionFetchStage.ResolutionFailed -> ErrorCode.DnsFailed
        else -> ErrorCode.FetchFailed
    }

    code == "route_unavailable" -> ErrorCode.FetchFailed

    code == "store_unavailable" -> ErrorCode.WriteFailed

    code == "publication_degraded" -> ErrorCode.PublicationDegraded

    code == "publication_rejected" -> ErrorCode.PublicationRejected

    else -> ErrorCode.Internal
}

internal fun SafeError.catalogException() = EngineException(errorCode(), nativeCode = code, subscriptionFetch = fetchDetails())

internal fun SafeError.fetchDetails(): SubscriptionFetchDetails? {
    val stage = fetchStage()
    val status = (details?.get("http_status") as? JsonPrimitive)?.intOrNull?.takeIf { it in 100..599 }
        ?: 404.takeIf { stage == SubscriptionFetchStage.HttpNotFound }
    return if (stage != null || status != null) SubscriptionFetchDetails(stage, status) else null
}

private fun SafeError.fetchStage(): SubscriptionFetchStage? =
    (details?.get("stage") as? JsonPrimitive)?.contentOrNull?.let(SubscriptionFetchStage::fromWire)

private fun <T> pages(read: (cursor: String?) -> Pair<List<T>, String?>): List<T> {
    val items = mutableListOf<T>()
    var cursor: String? = null
    do {
        val (page, next) = read(cursor)
        items += page
        cursor = next
    } while (cursor != null)
    return items
}

private fun page(path: String, cursor: String?) = cursor?.let { "$path?cursor=${URLEncoder.encode(it, "UTF-8")}" } ?: path

private fun wire(network: SelectionNetwork) = when (network) {
    SelectionNetwork.Tcp -> "tcp"
    SelectionNetwork.Udp -> "udp"
    SelectionNetwork.Both -> "both"
}
