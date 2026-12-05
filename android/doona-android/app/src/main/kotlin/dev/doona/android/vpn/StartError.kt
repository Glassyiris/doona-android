package dev.doona.android.vpn

import dev.doona.android.honk.nativeJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

internal const val INTERNAL_FAILURE = "{\"kind\":\"internal\"}"
private val identifier = Regex("[A-Za-z0-9_.-]{1,128}")
private val filename = Regex("[A-Za-z0-9_.-]{1,64}")

/** Never retain Throwable.message, unknown keys, summary, hints or diagnostic prose in a session. */
internal fun safeStartError(message: String?): String {
    val row = message?.let { runCatching { nativeJson.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: return INTERNAL_FAILURE
    val kind = row.token("kind") ?: return INTERNAL_FAILURE
    return buildJsonObject {
        put("kind", kind)
        when (kind) {
            "config_invalid" -> {
                row.number("revision")?.let { put("revision", it) }
                val items = (row["diagnostics"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().map(::diagnostic)
                put("diagnostics", JsonArray(items))
            }

            "unsupported_feature" -> row.token("setting")?.let { put("setting", it) }

            "resource_budget" -> listOf("requested_bytes", "limit_bytes").forEach { key -> row.number(key)?.let { put(key, it) } }

            "tunnel_io" -> row.number("os_errno")?.let { put("os_errno", it) }

            else -> return INTERNAL_FAILURE
        }
    }.toString()
}

private fun diagnostic(row: JsonObject) = buildJsonObject {
    for (key in listOf("code", "category")) row.token(key)?.let { put(key, it) }
    (row["file"] as? JsonPrimitive)?.contentOrNull?.let(::safeDiagnosticFile)?.let { put("file", it) }
    for (key in listOf("line", "column")) row.number(key)?.let { put(key, it) }
}

private fun JsonObject.token(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull?.takeIf(identifier::matches)
private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.longOrNull

internal fun startErrorCode(error: String): String = nativeJson.parseToJsonElement(error).jsonObject.getValue("kind").jsonPrimitive.content

internal fun safeDiagnosticFile(value: String): String? = value.substringAfterLast('/').substringAfterLast('\\').takeIf(filename::matches)
