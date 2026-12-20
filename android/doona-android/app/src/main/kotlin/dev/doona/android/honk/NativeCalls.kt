package dev.doona.android.honk

import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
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
): String = call(method, path, body, headers).expectOk(method, path, conflict)

/** This reply's body when it is 2xx; otherwise the [EngineException] [expect] throws for [method] [path]. */
internal fun NativeResponse.expectOk(method: String, path: String, conflict: ErrorCode = ErrorCode.Busy): String {
    val response = this
    if (response.status in 200..299) return response.body
    val error = runCatching { nativeJson.parseToJsonElement(response.body).jsonObject["error"]?.jsonObject }.getOrNull()
    val details = error?.get("details") as? JsonObject
    val nativeCode = error.str("code")
    if (landed(details)) throw EngineException(ErrorCode.Unconfirmed, nativeCode = nativeCode)
    // A node a group or proxy chain still uses: honk names them, and only removing them there lets it go.
    val users = listOf("groups", "chains").flatMap { key -> (details?.get(key) as? JsonArray).orEmpty().map { it.jsonPrimitive.content } }
    if (response.status == 409 && users.isNotEmpty()) throw EngineException(ErrorCode.InUse, users)
    val reason = details.str("reason")
    if (response.status == 409 && reason == "already_exists") throw EngineException(ErrorCode.FileExists)
    // Text that holds honk's listener secret: sending it again cannot help.
    if (response.status == 403 && reason == "listener_secret_in_content") throw EngineException(ErrorCode.SecretInContent)
    if (response.status == 422) restartSetting(details)?.let { throw EngineException(ErrorCode.InvalidArgument, restartSetting = it, nativeCode = nativeCode) }
    if (response.status == 422 && namesTunSetting(details)) throw EngineException(ErrorCode.TunSetting)
    // A refresh refused for the one already running names it, so the caller can wait for that one.
    val running = if (response.status == 409) details.str("operation_id") else null
    throw EngineException(
        nativeErrorCode(response.status, nativeCode, details, method, path, conflict),
        operationId = running,
        nativeCode = nativeCode,
        nativeMessage = invalidMessage(response.status, error, details),
    )
}

private fun JsonObject?.str(key: String): String? = (this?.get(key) as? JsonPrimitive)?.contentOrNull

private fun JsonObject?.diagnostics(): List<JsonObject> = (this?.get("diagnostics") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

/** What honk says is wrong with a request it refused with 400 or 422; null for any other reply. */
private fun invalidMessage(status: Int, error: JsonObject?, details: JsonObject?): String? {
    if (status != 400 && status != 422) return null
    return details.diagnostics().firstOrNull { it.str("level") == "error" }?.str("message") ?: error.str("message")
}

/** The setting path a `restart-required` diagnostic reports in its structured `field`; null when [details] holds none. */
private fun restartSetting(details: JsonObject?): String? =
    details.diagnostics().firstOrNull { it.str("code") == "restart-required" }?.str("field")

/** Whether a refused configuration's diagnostics name a TUN option honk cannot run embedded. */
private fun namesTunSetting(details: JsonObject?): Boolean =
    details.diagnostics().any { it.str("code") == "unsupported-embedded-tun-setting" }

/** The node and provider reads, which build their whole list before the first page. */
private val LISTS = listOf("/api/v1/nodes", "/api/v1/providers")

private val STATUS_CODES = mapOf(
    400 to ErrorCode.InvalidArgument,
    413 to ErrorCode.RequestTooLarge,
    422 to ErrorCode.InvalidArgument,
    429 to ErrorCode.RateLimited,
)

/**
 * The [status] of honk's error envelope decides the code of a call that cannot have landed. 409 and 412 (a file changed
 * since it was read) are the caller's [conflict]. A flow honk no longer keeps (410 `flow_expired`) is
 * [ErrorCode.NotFound]; an expired cursor (other 410s) and 503 (honk cannot take the request now) can be retried, so
 * they are [ErrorCode.Busy], except a GET honk could not take with no change in progress: [ErrorCode.ReadFailed], or
 * [ErrorCode.ListTooLarge] for one of [LISTS], which no smaller page or retry makes fit.
 */
private fun nativeErrorCode(status: Int, code: String?, details: JsonObject?, method: String, path: String, conflict: ErrorCode): ErrorCode {
    STATUS_CODES[status]?.let { return it }
    return when (status) {
        403 -> if (method == "GET") ErrorCode.Internal else ErrorCode.Refused
        404 -> notFoundCode(code)
        409, 412 -> conflict
        410 -> if (code == "flow_expired") ErrorCode.NotFound else ErrorCode.Busy
        503 -> if (method == "GET") unavailableReadCode(code, details, path) else ErrorCode.Busy
        else -> ErrorCode.Internal
    }
}

private fun notFoundCode(code: String?): ErrorCode = when (code) {
    "resource_not_found" -> ErrorCode.NotFound
    "capability_not_supported" -> ErrorCode.Unsupported
    else -> ErrorCode.Internal
}

/** The code of a GET honk answered with 503. */
private fun unavailableReadCode(code: String?, details: JsonObject?, path: String): ErrorCode = when {
    code == "snapshot_unavailable" -> if (LISTS.any(path::startsWith)) ErrorCode.ListTooLarge else ErrorCode.ReadFailed
    details.str("stage") == "store" -> ErrorCode.ReadFailed
    else -> ErrorCode.Busy
}
