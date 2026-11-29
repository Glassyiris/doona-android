package dev.doona.android.feature.subscriptions

import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.model.RvSubFormat
import dev.doona.android.feature.model.RvSubscription
import dev.doona.android.honk.Provider
import dev.doona.android.honk.errorCode
import java.time.OffsetDateTime

/**
 * Used is known only when honk received both upload and download in the `subscription-userinfo` header. The format is
 * that of the last body honk accepted, and [RvSubscription.userAgent] the one honk fetches with, its default included.
 * The link is reduced to its host: `url_redacted` masks only honk's listener secrets, and the rest of a link carries its token.
 */
internal fun rvSubscription(provider: Provider): RvSubscription = RvSubscription(
    id = provider.id,
    name = provider.name,
    nodes = provider.nodeCount,
    updatedAtEpochMs = provider.updatedAt?.let(::epochMs),
    usedBytes = provider.traffic?.run { if (uploadBytes != null && downloadBytes != null) uploadBytes.byteCount() + downloadBytes.byteCount() else null },
    totalBytes = provider.traffic?.totalBytes?.byteCount(),
    expiresAtEpochMs = provider.expiresAt?.let(::epochMs),
    host = provider.urlRedacted?.let(::subscriptionHost).orEmpty(),
    format = rvSubFormat(provider.format),
    userAgent = provider.userAgent,
    lastFetchError = provider.lastError?.errorCode(),
)

/** honk's `format`: null for a subscription never fetched, and for a format this build does not know. */
internal fun rvSubFormat(format: String?): RvSubFormat? = when (format) {
    "clash" -> RvSubFormat.Clash
    "sing_box" -> RvSubFormat.SingBox
    "sip008" -> RvSubFormat.Sip008
    "uri" -> RvSubFormat.Links
    "records" -> RvSubFormat.Records
    null -> null
    else -> null
}

/** honk sends byte counts as unsigned 64-bit decimals; two of them added need more than 64 bits. */
private fun String.byteCount() = toULong().toString().toBigInteger()

private fun epochMs(timestamp: String): Long = OffsetDateTime.parse(timestamp).toInstant().toEpochMilli()

/** Use the import-specific explanations for content and network failures, and the engine's reason for other refusals. */
internal fun rvAddFailure(code: ErrorCode): RvAddFailure = when (code) {
    ErrorCode.TooLarge -> RvAddFailure.TooLarge
    ErrorCode.ParseFailed, ErrorCode.NoNodes -> RvAddFailure.NotSubscription
    ErrorCode.FetchFailed, ErrorCode.DnsFailed -> RvAddFailure.Unreachable
    else -> RvAddFailure.NotSaved(code)
}

/**
 * A protocol's name as a share link's reader knows it, from the core's lower-case scheme (`vless`, `hysteria2`); one
 * this build does not know keeps the core's spelling.
 */
internal fun rvProtocolLabel(protocol: String): String = PROTOCOL_LABELS[protocol.lowercase()] ?: protocol

/** How many of [protocols] speak each protocol, most first; equal counts keep the order they first appear in. */
internal fun rvProtocolCounts(protocols: List<String>): List<RvProtocolCount> =
    protocols.map(::rvProtocolLabel).groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { RvProtocolCount(it.key, it.value) }

/**
 * The host of a subscription's link as written, without user info or port, cut from the authority as written and not
 * parsed: [urlProblem] accepts an internationalized name such as `bücher.example`, and honk's `url_redacted` can hold
 * a literal `<redacted>`, which `java.net.URI` refuses.
 */
internal fun subscriptionHost(url: String): String {
    val link = url.trim()
    val start = link.indexOf("://").takeIf { it >= 0 }?.plus(3) ?: return ""
    val authority = link.substring(start).substringBefore('/').substringBefore('?').substringBefore('#')
    val host = authority.substringAfterLast('@')
    return if (host.startsWith('[')) host.substringBefore(']') + "]" else host.substringBefore(':')
}

private val PROTOCOL_LABELS = mapOf(
    "trojan" to "Trojan",
    "vless" to "VLESS",
    "vmess" to "VMess",
    "ss" to "Shadowsocks",
    "shadowsocks" to "Shadowsocks",
    "hysteria2" to "Hysteria2",
    "hy2" to "Hysteria2",
    "tuic" to "TUIC",
    "socks5" to "SOCKS5",
    "http" to "HTTP",
)
