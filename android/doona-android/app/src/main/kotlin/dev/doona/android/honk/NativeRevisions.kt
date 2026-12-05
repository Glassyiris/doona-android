package dev.doona.android.honk

import android.content.Context
import dev.doona.android.R
import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import dev.doona.android.vpn.safeDiagnosticFile
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull

/**
 * honk's configuration db (`--store db`): every activated configuration is a revision, and a configuration honk rejects
 * adds none, so the revision before the active one is the last configuration that worked. Blocking reads: run on
 * `Dispatchers.IO`.
 */
internal class NativeRevisions(private val api: NativeApi) {
    /** Newest first, without content (`GET /x-honk/config/revisions`). */
    fun revisions(): HonkRevisions = api.read("GET", "/api/v1/x-honk/config/revisions", HonkRevisions.serializer())

    /** One revision with its stored [HonkRevision.files], listener secrets masked (`GET /x-honk/config/revisions/{number}`). */
    fun revision(number: Long): HonkRevision = api.read("GET", "/api/v1/x-honk/config/revisions/$number", HonkRevision.serializer())

    /** Names [revision] [name], or takes its name away for null; the head stays where it is. */
    fun rename(revision: Long, name: String?) {
        val body = buildJsonObject { put("name", name?.let(::JsonPrimitive) ?: JsonNull) }.toString()
        api.expect("PATCH", "/api/v1/x-honk/config/revisions/$revision", body)
    }

    /**
     * Activates [revision] and waits for honk's reload; honk records it as a new revision. A revision honk no longer
     * holds fails with [ErrorCode.NotFound], one it does not accept with [ErrorCode.InvalidArgument].
     */
    suspend fun activate(revision: Long) {
        val accepted = api.expect("POST", "/api/v1/x-honk/config/revisions/$revision/activate", "{}")
        api.changed(nativeJson.decodeFromString(OperationAccepted.serializer(), accepted).href)
    }

    /** What 還原上一版 offers now: from the active revision to the newest one older than it; null when there is none. */
    fun restoreOffer(): RestoreOffer? {
        val list = revisions()
        val previous = list.previous ?: return null
        return RestoreOffer(checkNotNull(list.active), previous.revision)
    }

    /**
     * 還原上一版 as [offer] made it: nothing once the active revision is not its head any more. Otherwise activates its
     * target, or after honk refuses one the next older revision, until honk accepts one or none is left.
     */
    suspend fun restore(offer: RestoreOffer): RestoreOutcome {
        val list = revisions()
        if (list.active != offer.head) return RestoreOutcome.Moved
        for (candidate in list.revisions.map { it.revision }.filter { it <= offer.target }.sortedDescending()) {
            try {
                activate(candidate)
                return RestoreOutcome.Restored
            } catch (e: EngineException) {
                if (e.code != ErrorCode.InvalidArgument) throw e
                if (revisions().active != offer.head) return RestoreOutcome.Moved
            }
        }
        return RestoreOutcome.Refused
    }

    /**
     * Where honk's last reload failed, read from `GET /runtime`, with the path of the source it names; null when the last
     * reload did not fail. The diagnostics name the accepted sources, which `GET /config` lists.
     */
    fun lastFailure(): ConfigFailure? {
        val reload = api.read("GET", "/api/v1/runtime", HonkRuntimeReload.serializer()).lastReload ?: return null
        if (reload.status != "failed") return null
        return configFailure(reload.error?.details?.diagnostics.orEmpty(), NativeConfig(api).config().sources)
    }
}

/** 還原上一版 from the active revision [head] to [target], as the notification offered it. */
internal data class RestoreOffer(val head: Long, val target: Long)

/** Restored: honk accepted a revision. Moved: the active revision changed since the offer. Refused: honk took none. */
internal enum class RestoreOutcome { Restored, Moved, Refused }

@Serializable
internal class HonkRevisions(
    val active: Long?,
    @SerialName("max_revisions") val maxRevisions: Int,
    val revisions: List<HonkRevision>,
) {
    /** The newest revision older than [active]. */
    val previous: HonkRevision? get() = active?.let { active -> revisions.firstOrNull { it.revision < active } }
}

/**
 * [origin] is `import` (startup imports revision 1), `write` or `activate`; [principal] is who made it; [name] the name
 * given to it, null for none. Only `GET /x-honk/config/revisions/{number}` sends [files].
 */
@Serializable
internal class HonkRevision(
    val revision: Long,
    val parent: Long?,
    @SerialName("created_at") val createdAt: String,
    val principal: String,
    val origin: String,
    @SerialName("content_sha256") val sha256: String,
    val bytes: Long,
    val sources: List<HonkRevisionSource>,
    val name: String? = null,
    val files: List<HonkRevisionFile> = emptyList(),
)

/** A name honk takes for a revision: 1 to 128 characters, none of them a control character. */
internal fun revisionNameAccepted(name: String): Boolean = name.codePointCount(0, name.length) in 1..128 && name.none(Char::isISOControl)

@Serializable
internal class HonkRevisionSource(val path: String, val sha256: String)

/** A stored file of a revision, listener secrets masked; [parent] is the index in `files` of the file including it, null for the main file. */
@Serializable
internal class HonkRevisionFile(val path: String, val parent: Int?, val sha256: String, val content: String)

/** honk's safe diagnostic: [line] is one-based, null when honk does not know it. */
@Serializable
internal class HonkDiagnostic(
    val level: String,
    @SerialName("source_id") val sourceId: String,
    val line: Long?,
    val code: String,
    val message: String,
    val span: HonkSpan? = null,
)

/** The first error of a configuration honk rejected: the source's [path] and the [line], each null when unknown. */
internal data class ConfigFailure(val path: String?, val line: Long?)

/** The first error-level diagnostic located in [sources]. */
internal fun configFailure(diagnostics: List<HonkDiagnostic>, sources: List<HonkSource>): ConfigFailure {
    val error = diagnostics.firstOrNull { it.level == "error" } ?: return ConfigFailure(null, null)
    return ConfigFailure(sources.firstOrNull { it.id == error.sourceId }?.path, error.line)
}

/** The notification's title and text for a configuration honk cannot use; its 還原上一版 button goes back to an earlier revision. */
internal fun Context.configUnusableTitle(): String = getString(R.string.vpn_config_unusable_title)

internal fun Context.configUnusableText(failure: ConfigFailure?): String {
    val path = failure?.path
    val line = failure?.line
    return if (path != null && line != null) {
        getString(R.string.vpn_config_unusable_at, path, line)
    } else {
        getString(R.string.vpn_config_unusable_generic)
    }
}

/**
 * The notification text for honk's structured start failure, [error] being the JSON of its `EmbedStartError`. Our own
 * words only: honk's `summary` and `message` are free text that can hold a path or a secret. Restoring the previous
 * revision is offered where the configuration can be the cause; an unknown kind or bad JSON gets the generic text.
 */
internal fun Context.startFailureText(error: String): String {
    val json = runCatching { nativeJson.parseToJsonElement(error) }.getOrNull() as? JsonObject
    fun JsonObject?.text(name: String) = (this?.get(name) as? JsonPrimitive)?.contentOrNull
    return when (json.text("kind")) {
        "config_invalid" -> {
            val first = (json?.get("diagnostics") as? JsonArray)?.firstOrNull() as? JsonObject
            configUnusableText(ConfigFailure(first.text("file")?.let(::safeDiagnosticFile), first.text("line")?.toLongOrNull()))
        }

        "unsupported_feature" ->
            json.text("setting")?.takeIf { it.matches(Regex("[A-Za-z0-9_.-]{1,128}")) }?.let { getString(R.string.vpn_config_unsupported_at, it) } ?: getString(R.string.vpn_config_unsupported)

        "resource_budget" -> getString(R.string.vpn_config_over_memory)

        "tunnel_io" -> getString(R.string.vpn_failure_tunnel_io)

        "internal" -> getString(R.string.vpn_failure_internal)

        else -> configUnusableText(null)
    }
}
