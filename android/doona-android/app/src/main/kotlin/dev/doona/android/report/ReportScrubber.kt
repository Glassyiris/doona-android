package dev.doona.android.report

import dev.doona.android.engine.ErrorCode
import java.net.InetAddress

/** Disclosure choices for values already available to the report. */
data class RedactionOptions(
    val showNodeEndpoints: Boolean = false,
    val showOwnAddresses: Boolean = false,
    val showVisitedDomains: Boolean = false,
    val showAppNames: Boolean = true,
)

/** One disclosure boundary for a report's ZIP and issue link. */
internal class ReportScrubber(val options: RedactionOptions) {
    fun ownAddress(address: InetAddress): String = address.hostAddress!!.substringBefore('%')

    // Require a qualified name: a single label could be an opaque token.
    fun domain(event: AppEvent): String? = if (options.showVisitedDomains) {
        event.visitedDomain?.takeIf { it.indexOf('.') in 1 until it.lastIndex }?.let(::dnsName)
    } else {
        null
    }

    fun appName(event: AppEvent): String? = if (options.showAppNames) {
        event.appPackage?.takeIf { it.length <= 255 && APP_PACKAGE.matches(it) }
    } else {
        null
    }

    fun action(event: AppEvent): String? = event.text.takeIf(actionText::matches)

    fun eventText(event: AppEvent): String = safeAppEventText(event.text)

    fun command(text: String): String = text.takeIf { it in REPORT_COMMANDS } ?: UNKNOWN

    fun version(text: String?): String = text?.takeIf(VERSION_NAME::matches) ?: UNKNOWN

    fun metadata(text: String): String = text.takeIf(METADATA::matches) ?: UNKNOWN
}

internal fun safeAppEventText(text: String): String = text.takeIf {
    it in APP_MESSAGES ||
        vpnStopCause(it) != null ||
        TUNNEL_EXIT_EVENT.matches(it) ||
        actionText.matches(it) ||
        subscriptionEventText.matches(it) ||
        READ_EVENT.matches(it) ||
        REFUSED_EVENT.matches(it) ||
        IGNORED_START_EVENT.matches(it) ||
        FAILURE_EVENT.matches(it)
} ?: REDACTED

private fun dnsName(text: String): String? = text.takeIf { it.length <= 254 && DNS_NAME.matches(it) }

private const val LABEL = "[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?"
private val DNS_NAME = Regex("$LABEL(?:\\.$LABEL)*\\.?")
private val APP_PACKAGE = Regex("[a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z][a-zA-Z0-9_]*)+")
private val METADATA = Regex("""[\p{L}\p{N} ._()+-]{1,64}""")
private const val READ_COMMANDS = "open|state"
internal val REPORT_COMMANDS = (ACTION_COMMANDS + "|" + READ_COMMANDS).split('|').toSet()
private val READ_EVENT = Regex("(?:$READ_COMMANDS|$ACTION_COMMANDS): (?:${ACTION_CODES.joinToString("|")}) after \\d{1,19} ms")
private val REFUSED_EVENT = Regex(
    "(?:connect|disconnect) refused(?: cause=(?:${VpnStopCause.entries.joinToString("|") { it.name }}))? " +
        "status=(?:Stopped|Starting|Running|Stopping|Failed) generation=\\d{1,19}",
)
private val IGNORED_START_EVENT = Regex("service start ignored requested=\\d{1,19}")
private const val EXCEPTION_CLASS = "[A-Z][A-Za-z0-9]*"
private val FAILURE_EVENT = Regex(
    "(?:init failed: |(?:$ACTION_COMMANDS|$READ_COMMANDS|snapshot|setPerApp|startForeground) threw |" +
        "(?:$ACTION_COMMANDS|$READ_COMMANDS) reply unreadable: |(?:per-app policy|snapshot) unreadable: |tile connect refused: )$EXCEPTION_CLASS|" +
        "(?:subscription-refresh: (?:settings read|schedule write)|drop notification: settings read) failed \\($EXCEPTION_CLASS\\)|" +
        "subscription-refresh: update failed \\((?:${ErrorCode.entries.joinToString("|") { it.name }})\\)",
)
private val APP_MESSAGES = setOf(
    "health check: data path down",
    SUBSCRIPTION_READY_TIMEOUT,
    TCP_FLOW_EVENT,
    UDP_FLOW_EVENT,
    ExportTokens.PICK_UNSAVED,
    ExportTokens.TOKENS_UNDECODABLE,
)
