package dev.doona.android.honk

import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * honk's configuration files through its native API: the accepted sources with their text, and a source replaced, which
 * honk validates and reloads. Blocking: run on `Dispatchers.IO`.
 */
internal class NativeConfig(private val api: NativeApi) {
    fun config(): HonkConfig = api.read("GET", "/api/v1/config", HonkConfig.serializer())

    /** What honk lets the app change in its files (`GET /capabilities`). */
    fun capabilities(): HonkConfigCapabilities {
        val caps = api.capabilities()
        return HonkConfigCapabilities(caps.flag("config", "writable") && caps.flag("config", "create"), caps.flag("x-honk", "config_revision", "can_rename"))
    }

    /**
     * The accepted files inlined into one `.dae` document (`GET /x-honk/config/export`), node credentials and subscription
     * URLs kept; an [archive] keeps the listener secrets too, which honk refuses to a caller that has not signed in:
     * [ErrorCode.SecretInContent].
     */
    fun export(archive: Boolean = false): String {
        val path = "/api/v1/x-honk/config/export" + if (archive) "?kind=archive" else ""
        val response = api.call("GET", path, null)
        if (archive && response.status == 403) throw EngineException(ErrorCode.SecretInContent)
        return response.expectOk("GET", path)
    }

    /**
     * Adds the file at [path], relative to the entry's directory, with [content] and waits for honk's reload. honk takes it
     * only where an include of the files already loads that path ([ErrorCode.InvalidArgument] otherwise), and never over a
     * file that exists ([ErrorCode.Busy]).
     */
    suspend fun create(path: String, content: String) {
        val body = buildJsonObject {
            put("path", path)
            put("content", content)
        }.toString()
        val accepted = api.expect("POST", "/api/v1/config/sources", body)
        api.changed(nativeJson.decodeFromString(OperationAccepted.serializer(), accepted).href)
    }

    /**
     * Replaces [source] with [content] and waits for honk's reload. A source changed since it was read fails with
     * [ErrorCode.Busy], so the caller reads again; text honk does not accept fails with [ErrorCode.InvalidArgument]; a
     * change that may have landed anyway with [ErrorCode.Unconfirmed].
     */
    suspend fun replace(source: HonkSource, content: String) {
        replace(source.id, source.sha256, content)
    }

    /** [replace] by the source's [id] and the [sha256] of the bytes the edit started from. */
    suspend fun replace(id: String, sha256: String, content: String) {
        val body = buildJsonObject { put("content", content) }.toString()
        val accepted = api.expect("PUT", "/api/v1/config/sources/$id", body, headers = mapOf("If-Match" to "\"$sha256\""))
        api.changed(nativeJson.decodeFromString(OperationAccepted.serializer(), accepted).href)
    }

    /**
     * honk's full check of a candidate, nothing written: [candidates] are (path, text) pairs, the first the entry file,
     * each laid over the accepted file at its path (`POST /config/validate`, mode `full`).
     */
    fun validate(candidates: List<Pair<String, String>>): HonkValidation {
        val body = buildJsonObject {
            put("mode", "full")
            putJsonArray("sources") {
                candidates.forEachIndexed { index, (path, content) ->
                    addJsonObject {
                        put("id", "candidate-$index")
                        put("path", path)
                        put("content", content)
                    }
                }
            }
        }.toString()
        return api.read("POST", "/api/v1/config/validate", HonkValidation.serializer(), body)
    }
}

/** The accepted configuration; [store] is honk's configuration db, whose revision the history lists. */
@Serializable
internal class HonkConfig(val sources: List<HonkSource>, @SerialName("generation_id") val generationId: String, @SerialName("x-honk") val honk: HonkConfigExtensions? = null, val diagnostics: List<HonkDiagnostic> = emptyList()) {
    /** The entry file. */
    val main: HonkSource get() = sources.first { it.kind == MAIN }

    /** The files honk reads as written, entry first: the ones the configuration pages list and edit. */
    val files: List<HonkSource> get() = sources.filter { it.kind == MAIN || it.kind == INCLUDE }

    val revision: Long? get() = honk?.store?.revision
}

private const val MAIN = "main"
private const val INCLUDE = "include"

@Serializable
internal class HonkConfigExtensions(val store: HonkStore? = null)

@Serializable
internal class HonkStore(val kind: String, val revision: Long? = null)

/**
 * [kind] is `main`, `include`, `subscription` or `generated`; only a [writable] source can be replaced. [parentId] is the
 * source that includes it, null for the entry.
 */
@Serializable
internal class HonkSource(
    val id: String,
    val path: String,
    val kind: String,
    @SerialName("content_sha256") val sha256: String,
    val content: String,
    val writable: Boolean,
    @SerialName("line_count") val lineCount: Int,
    @SerialName("loaded_at") val loadedAt: String,
    @SerialName("parent_source_id") val parentId: String? = null,
)

/** [create]: a new include can be added; [rename]: a revision can be named. */
internal data class HonkConfigCapabilities(val create: Boolean, val rename: Boolean)

/** `GET /capabilities`: honk's observability [profiles] and, by resource, what it lets the app do. */
@Serializable
internal class HonkCapabilities(val profiles: List<String> = emptyList(), val resources: JsonObject = JsonObject(emptyMap())) {
    /** Whether the value at [keys] under [resources] is true. */
    fun flag(vararg keys: String): Boolean = keys.fold<String, JsonElement?>(resources) { at, key -> (at as? JsonObject)?.get(key) }?.jsonPrimitive?.booleanOrNull == true
}

internal fun NativeApi.capabilities(): HonkCapabilities = read("GET", "/api/v1/capabilities", HonkCapabilities.serializer())

/** A full check's verdict: [valid] false with at least one error among the [diagnostics]. */
@Serializable
internal class HonkValidation(val valid: Boolean, val diagnostics: List<HonkDiagnostic>)

/** Where a diagnostic lies: one-based lines and byte columns, the end column one past the last byte. */
@Serializable
internal class HonkSpan(
    @SerialName("start_line") val startLine: Int,
    @SerialName("start_column") val startColumn: Int,
    @SerialName("end_line") val endLine: Int,
    @SerialName("end_column") val endColumn: Int,
) {
    /** The UTF-8 byte offsets `[start, end)` of this span in [text]. */
    fun bytes(text: String): Pair<Int, Int> {
        val lines = text.encodeToByteArray().let { bytes -> listOf(0) + bytes.indices.filter { bytes[it] == NEWLINE }.map { it + 1 } }
        return lines[startLine - 1] + startColumn - 1 to lines[endLine - 1] + endColumn - 1
    }
}

private const val NEWLINE = '\n'.code.toByte()
