package dev.doona.android.honk

import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** honk's JSON as the app reads it: fields it has no use for are skipped. */
internal val nativeJson = Json { ignoreUnknownKeys = true }

/**
 * [method] [path] decoded with [serializer]; a status outside 2xx is an [EngineException], with [conflict] for a 409 or
 * 412 (a conflict with honk's state, which only the call can name). Blocking: run it on `Dispatchers.IO`.
 */
internal fun <T> NativeApi.read(
    method: String,
    path: String,
    serializer: DeserializationStrategy<T>,
    body: String? = null,
    conflict: ErrorCode = ErrorCode.Busy,
): T = nativeJson.decodeFromString(serializer, expect(method, path, body, conflict))

/** The body of a 2xx reply to [method] [path]; see [read]. */
internal fun NativeApi.expect(
    method: String,
    path: String,
    body: String? = null,
    conflict: ErrorCode = ErrorCode.Busy,
    headers: Map<String, String> = emptyMap(),
): String {
    val response = call(method, path, body, headers)
    if (response.status in 200..299) return response.body
    throw EngineException(nativeErrorCode(response, conflict))
}

/**
 * The status of honk's error envelope decides the code, unless its details say the write may have [landed]
 * ([ErrorCode.Unconfirmed]). 409 and 412 (a file changed since it was read) are the caller's [conflict]. A flow honk no
 * longer keeps (410 `flow_expired`) is [ErrorCode.NotFound]; an expired cursor (other 410s) and 503 (honk cannot take the
 * request now) can be retried, so they are [ErrorCode.Busy].
 */
private fun nativeErrorCode(response: NativeResponse, conflict: ErrorCode): ErrorCode {
    val error = runCatching { nativeJson.parseToJsonElement(response.body).jsonObject["error"]?.jsonObject }.getOrNull()
    if (landed(error?.get("details") as? JsonObject)) return ErrorCode.Unconfirmed
    return when (response.status) {
        400, 422 -> ErrorCode.InvalidArgument

        404 -> when (error?.get("code")?.jsonPrimitive?.content) {
            "resource_not_found" -> ErrorCode.NotFound
            "capability_not_supported" -> ErrorCode.Unsupported
            else -> ErrorCode.Internal
        }

        409, 412 -> conflict

        410 -> if (error?.get("code")?.jsonPrimitive?.content == "flow_expired") ErrorCode.NotFound else ErrorCode.Busy

        429, 503 -> ErrorCode.Busy

        413 -> ErrorCode.RequestTooLarge

        else -> ErrorCode.Internal
    }
}
