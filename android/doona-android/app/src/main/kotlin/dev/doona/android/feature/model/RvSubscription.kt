package dev.doona.android.feature.model

import androidx.compose.runtime.Immutable
import dev.doona.android.engine.ErrorCode
import java.math.BigInteger

/**
 * A subscription: its name, the nodes it gave, when it was refreshed, its quota used of total, when it ends, if it does,
 * the host of its link (the page shows only the host: the rest of a link carries its token), how its body is written,
 * and the User-Agent honk fetches it with. The refresh time and the format are both null while it has never been fetched.
 */
@Immutable
internal data class RvSubscription(
    val id: String,
    val name: String,
    val nodes: Int,
    val updatedAtEpochMs: Long?,
    val usedBytes: BigInteger?,
    val totalBytes: BigInteger?,
    val expiresAtEpochMs: Long?,
    val host: String = "",
    val format: RvSubFormat? = RvSubFormat.Links,
    val userAgent: String? = null,
    val lastFetchError: ErrorCode? = null,
) {
    /** What is left, never below nothing when a subscription has gone over its quota. */
    val leftBytes: BigInteger? = if (totalBytes != null && usedBytes != null) (totalBytes - usedBytes).max(BigInteger.ZERO) else null
}

/**
 * How a subscription's body is written: Clash YAML, sing-box JSON, SIP008 JSON (Shadowsocks servers), a list of share
 * links (plain or base64), or the comma-separated lines of Surge, Loon and Quantumult X.
 */
internal enum class RvSubFormat { Clash, SingBox, Sip008, Links, Records }
