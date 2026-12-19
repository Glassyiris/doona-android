package dev.doona.android.feature.policies

import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import dev.doona.android.honk.HonkConfig
import dev.doona.android.honk.HonkDnsRules
import dev.doona.android.honk.HonkDnsUpstreams
import dev.doona.android.honk.HonkSource
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeConfig
import dev.doona.android.honk.NativeRouting
import dev.doona.android.honk.daeBlock
import dev.doona.android.honk.daeCode
import dev.doona.android.honk.daeQuoted
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.net.URI

internal suspend fun readDns(api: NativeApi, config: HonkConfig = NativeConfig(api).config()): HonkUpstream? = coroutineScope {
    val routing = NativeRouting(api)
    val servers = async { routing.dnsUpstreams() }
    val dns = routing.dnsRules()
    if (config.generationId != dns.generationId) throw EngineException(ErrorCode.Busy)
    val upstreams = servers.await()
    if (config.generationId != upstreams.generationId) throw EngineException(ErrorCode.Busy)
    fallbackUpstream(honkUpstreams(config, upstreams), dns)
}

/**
 * A DNS server a honk file declares as `name: 'address' [-> via]`; with no [via] it goes direct. The declaration is
 * characters [start] to [end] of [source].
 */
internal class HonkUpstream(val name: String, val address: String, val via: String?, val source: HonkSource, val start: Int, val end: Int)

/** The DNS servers honk lists as declared, each with what [config]'s file writes for it ([honkUpstreams]). */
internal fun readUpstreams(api: NativeApi, config: HonkConfig): List<HonkUpstream> = honkUpstreams(config, NativeRouting(api).dnsUpstreams())

/**
 * The declared servers of [read] in file order: honk leaves their addresses out, so each is read from [config] at its
 * span, whose file must be the bytes honk read ([ErrorCode.Busy] else). honk's built-in server, which no file declares,
 * is not one.
 */
internal fun honkUpstreams(config: HonkConfig, read: HonkDnsUpstreams): List<HonkUpstream> = read.upstreams.mapNotNull { upstream ->
    val at = upstream.source ?: return@mapNotNull null
    val source = config.spanned(at.sourceId, at.sha256)
    val (start, end) = at.span.chars(source.content)
    DECLARATION.matchEntire(daeCode(source.content.substring(start, end)))?.let { match ->
        val address = match.groups[2]?.value ?: match.groupValues[3]
        val via = match.groups[5]?.value ?: match.groups[6]?.value
        HonkUpstream(upstream.name, address, via, source, start, end)
    }
}.sortedWith(compareBy<HonkUpstream> { config.sources.indexOf(it.source) }.thenBy { it.start })

/** The server most queries go to: the one the running request fallback names. */
internal fun fallbackUpstream(upstreams: List<HonkUpstream>, dns: HonkDnsRules): HonkUpstream? =
    dns.request.lastOrNull { it.isFallback }?.upstream?.let { name -> upstreams.firstOrNull { it.name == name } }

/** A server's address as the pages show it: its URI's host and port, else the address as written. */
internal fun dnsShown(address: String): String = runCatching { URI(address).authority }.getOrNull() ?: address

/** How many of the running DNS rules, fallbacks included, send to the server named [name]. */
internal fun dnsRulesNaming(dns: HonkDnsRules, name: String): Int = (dns.request + dns.response).count { it.upstream == name }

/** [upstream]'s file with the server at [address] instead, its name, route and comment kept. */
internal fun upstreamReaddressed(upstream: HonkUpstream, address: String): String = redeclared(upstream, upstream.name, address)

private fun redeclared(upstream: HonkUpstream, name: String, address: String) =
    upstream.source.content.replaceRange(upstream.start, upstream.end, upstreamLine(name, address, upstream.via))

/**
 * [upstream]'s file with the server at [address] under [name] (or [name] and a number when another server of [names] has
 * it), and the DNS rules of that file that send to it or test it following; null when another file's DNS rules name it,
 * since one write changes one file.
 */
internal fun upstreamRenamed(config: HonkConfig, names: Set<String>, upstream: HonkUpstream, name: String, address: String): String? {
    val old = upstream.name
    val elsewhere = upstreamFiles(config).filter { it.id != upstream.source.id }
    if (elsewhere.any { file -> dnsRoutingLines(file.content).any { (_, line) -> renamedReference(line, old, "$old-") != line } }) return null
    val taken = names - old
    val unique = generateSequence(1) { it + 1 }.map { if (it == 1) name else "$name$it" }.first { it !in taken }
    val renamed = redeclared(upstream, unique, address)
    val lines = renamed.lines().toMutableList()
    dnsRoutingLines(renamed).forEach { (index, line) -> lines[index] = renamedReference(line, old, unique) }
    return lines.joinToString("\n")
}

/** The lines of [text]'s `dns.routing` block, with their 0-based indices. */
private fun dnsRoutingLines(text: String): List<Pair<Int, String>> {
    val lines = text.lines()
    return daeBlock(text, "dns", "routing")?.map { it to lines[it] }.orEmpty()
}

/** A DNS rule [line] with the server [old] it sends to (`-> old`, `fallback: old`) or tests (`upstream(old)`) named [new]. */
private fun renamedReference(line: String, old: String, new: String): String {
    val code = daeCode(line).ifEmpty { return line }
    val at = line.indexOf(code)
    val name = Regex.escape(old)
    val renamed = code
        .replace(Regex("""(->\s*)$name$"""), "$1$new")
        .replace(Regex("""^(fallback\s*:\s*)$name$"""), "$1$new")
        .replace(Regex("""\bupstream\s*\(([^)]*)\)""")) { call ->
            call.value.replace(Regex("""(?<=[(,\s])$name(?=\s*[,)])"""), new)
        }
    return line.replaceRange(at, at + code.length, renamed)
}

/** [upstream]'s file without its declaration. */
internal fun upstreamRemoved(upstream: HonkUpstream): String = HonkStatementAt(upstream.source, upstream.start, upstream.end).removed().second

/**
 * The file and its new text with a server [name] at [address], going direct, added last to the last `dns.upstream`
 * block of [config]'s files (the block made when none has one). When creating the first `dns.upstream` block, explicit
 * `default` references in `dns.routing` are rewritten to [name].
 */
internal fun upstreamAdded(config: HonkConfig, name: String, address: String): Pair<HonkSource, String> {
    val firstBlock = hasImplicitDefaultUpstream(config)
    val (source, inserted) = insertStatements(config, null, listOf(upstreamLine(name, address, null)), "dns", "upstream")
    if (!firstBlock || name == DEFAULT_UPSTREAM) return source to inserted
    val lines = inserted.lines().toMutableList()
    dnsRoutingLines(inserted).forEach { (index, line) -> lines[index] = renamedReference(line, DEFAULT_UPSTREAM, name) }
    return source to lines.joinToString("\n")
}

/** Whether a rule can send to a server of this [name]: honk lower-cases a rule's target, and takes its actions' names for actions. */
internal fun upstreamNameValid(name: String): Boolean = UPSTREAM_NAME.matches(name) && name !in DNS_ACTIONS

/** Whether no file declares a `dns.upstream` block yet, so honk uses its implicit `default` upstream. */
internal fun hasImplicitDefaultUpstream(config: HonkConfig): Boolean =
    upstreamFiles(config).none { daeBlock(it.content, "dns", "upstream") != null }

private fun upstreamFiles(config: HonkConfig) = config.sources.filter { it.kind == "main" || it.kind == "include" }

private fun upstreamLine(name: String, address: String, via: String?): String {
    val route = via?.let { " -> " + if (it.any(Char::isWhitespace)) it.daeQuoted() else it }.orEmpty()
    return "$name: ${address.daeQuoted()}$route"
}

private const val DEFAULT_UPSTREAM = "default"

private val UPSTREAM_NAME = Regex("[a-z0-9_-]+")

private val DECLARATION = Regex("""^[^:\s]+\s*:\s*(?:(['"])(.*?)\1|(\S+))(?:\s*->\s*(?:(['"])(.*?)\4|(\S+)))?$""")
