package dev.doona.android.feature.policies

import dev.doona.android.honk.HonkConfig
import dev.doona.android.honk.HonkDnsRules
import dev.doona.android.honk.HonkSource
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeConfig
import dev.doona.android.honk.NativeRouting
import dev.doona.android.honk.daeBlock
import dev.doona.android.honk.daeCode
import java.net.URI

internal fun readDns(api: NativeApi, config: HonkConfig = NativeConfig(api).config()): HonkUpstream? {
    val dns = NativeRouting(api).dnsRules()
    return if (config.generationId == dns.generationId) fallbackUpstream(honkUpstreams(config), dns) else null
}

/**
 * A DNS server a honk file declares in `dns { upstream { name: 'address' [-> via] } }`; with no [via] it goes direct.
 * It is written on [line] (0-based) of [source].
 */
internal class HonkUpstream(val name: String, val address: String, val via: String?, val source: HonkSource, val line: Int)

/** The DNS servers [config]'s main and included files declare, in file order. */
internal fun honkUpstreams(config: HonkConfig): List<HonkUpstream> = upstreamFiles(config).flatMap { source ->
    val lines = source.content.lines()
    daeBlock(source.content, "dns", "upstream")?.mapNotNull { index ->
        UPSTREAM.matchEntire(daeCode(lines[index]))?.let { HonkUpstream(it.groupValues[1], it.groupValues[3], it.groupValues[4].ifEmpty { null }, source, index) }
    }.orEmpty()
}

/** The server most queries go to: the one the running request fallback names. */
internal fun fallbackUpstream(upstreams: List<HonkUpstream>, dns: HonkDnsRules): HonkUpstream? =
    dns.request.lastOrNull { it.isFallback }?.upstream?.let { name -> upstreams.firstOrNull { it.name == name } }

/** A server's address as the pages show it: its URI's host and port, else the address as written. */
internal fun dnsShown(address: String): String = runCatching { URI(address).authority }.getOrNull() ?: address

/** How many of the running DNS rules, fallbacks included, send to the server named [name]. */
internal fun dnsRulesNaming(dns: HonkDnsRules, name: String): Int = (dns.request + dns.response).count { it.upstream == name }

/** [upstream]'s file with the server at [address] instead, its name, route and indentation kept. */
internal fun upstreamReaddressed(upstream: HonkUpstream, address: String): String = upstream.source.content.lines().toMutableList().apply {
    val line = this[upstream.line]
    val indent = line.takeWhile(Char::isWhitespace)
    this[upstream.line] = indent + upstreamLine(upstream.name, address, upstream.via)
}.joinToString("\n")

/** [upstream]'s file without the line that declares it. */
internal fun upstreamRemoved(upstream: HonkUpstream): String =
    upstream.source.content.lines().filterIndexed { index, _ -> index != upstream.line }.joinToString("\n")

/**
 * The file and its new text with a server [name] at [address], going direct, added last to the last `dns.upstream`
 * block of [config]'s files (the block made when none has one). The first block keeps honk's built-in server too.
 */
internal fun upstreamAdded(config: HonkConfig, name: String, address: String): Pair<HonkSource, String> {
    val kept = builtInUpstream(config)?.takeIf { it.first != name }?.let { upstreamLine(it.first, it.second, null) }
    return insertStatements(config, null, listOfNotNull(kept, upstreamLine(name, address, null)), "dns", "upstream")
}

/** honk's built-in server (name, address), which it asks while no file has a `dns.upstream` block, else null. */
internal fun builtInUpstream(config: HonkConfig): Pair<String, String>? =
    ("default" to "udp://223.5.5.5:53").takeIf { upstreamFiles(config).none { daeBlock(it.content, "dns", "upstream") != null } }

private fun upstreamFiles(config: HonkConfig) = config.sources.filter { it.kind == "main" || it.kind == "include" }

private fun upstreamLine(name: String, address: String, via: String?) = "$name: '$address'" + (via?.let { " -> $it" } ?: "")

private val UPSTREAM = Regex("""^([^:\s]+)\s*:\s*(['"])(.*)\2\s*(?:->\s*(\S+))?$""")
