package dev.doona.android.vpn

import android.content.Context
import dev.doona.android.R
import dev.doona.android.honk.nativeJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The public projection of a start failure. No rendering path reads a diagnostic message or summary. */
internal class StartProblem private constructor(val kind: String, val revision: Long?, private val file: String?, private val line: Long?, private val setting: String?) {
    val configuration: Boolean get() = kind == "config_invalid" || kind == "unsupported_feature" || kind == "resource_budget"

    fun text(context: Context, restore: Boolean): String {
        val detail = when (kind) {
            "config_invalid" -> if (file != null && line != null) context.getString(R.string.vpn_config_unusable_at, file, line) else null
            "unsupported_feature" -> setting?.let { context.getString(R.string.vpn_config_unsupported_at, it) } ?: context.getString(R.string.vpn_config_unsupported)
            "resource_budget" -> context.getString(R.string.vpn_config_over_memory)
            "tunnel_io" -> context.getString(R.string.vpn_failure_tunnel_io)
            else -> context.getString(R.string.vpn_failure_internal)
        }
        if (!restore || !configuration) return detail ?: context.getString(R.string.vpn_config_unusable)
        val hint = context.getString(R.string.vpn_config_unusable_restore)
        return if (detail == null) hint else context.getString(R.string.vpn_config_with_restore, detail, hint)
    }

    companion object {
        fun from(error: String): StartProblem {
            // Session.startErrorJson has already crossed safeStartError's allowlist.
            val row = nativeJson.parseToJsonElement(error) as JsonObject
            val first = (row["diagnostics"] as? JsonArray)?.firstOrNull() as? JsonObject
            return StartProblem(row.text("kind") ?: "internal", row.text("revision")?.toLongOrNull(), first.text("file"), first.text("line")?.toLongOrNull(), row.text("setting"))
        }

        private fun JsonObject?.text(key: String) = (this?.get(key) as? JsonPrimitive)?.contentOrNull
    }
}
