package dev.doona.android.honk

import dev.doona.android.engine.ErrorCode
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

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

    /** Goes back to the newest revision older than the active one; false when there is none. */
    suspend fun restorePrevious(): Boolean {
        val previous = revisions().previous ?: return false
        activate(previous.revision)
        return true
    }
}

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
