package dev.doona.android.feature.policies

import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.model.RvRuleSource
import dev.doona.android.feature.model.RvTemplate
import dev.doona.android.feature.model.rvTemplate
import dev.doona.android.honk.HonkConfig
import dev.doona.android.honk.HonkDnsRules
import dev.doona.android.honk.HonkDnsUpstreams
import dev.doona.android.honk.HonkRules
import dev.doona.android.honk.HonkSource
import dev.doona.android.honk.daeBlock
import dev.doona.android.honk.daeBraces
import dev.doona.android.honk.daeChildren
import dev.doona.android.honk.daeCode
import dev.doona.android.honk.daeEntries

/**
 * doona's starting configurations, in 範本's order. Their ids are the ones [rvTemplate] names.
 */
internal object HonkTemplates {
    val ids = listOf("cn-direct", "gfw", "services", "regions", "homebound")

    fun text(id: String): String =
        checkNotNull(HonkTemplates::class.java.getResource("/dev/doona/android/templates/$id.dae")) { "no template $id" }.readText()

    /** The templates as 範本 lists them: one that reads GeoSite categories needs a GeoSite file honk loaded. */
    fun listed(geosite: Boolean): List<RvTemplate> = ids.map { rvTemplate(it, needsGeosite = !geosite && GEOSITE in text(it)) }

    /** Each template's routing entries, read once. */
    val routing: Map<String, List<String>> by lazy { ids.associateWith { routingEntries(text(it)) } }
}

/**
 * The files with routing and the one receiving the template. A template in one file is recognized even when other
 * files still have empty routing blocks.
 */
internal class HonkRouting private constructor(
    val source: HonkSource,
    val template: String?,
    val blockQuic: Boolean,
    private val holders: List<HonkSource>,
) {
    fun withBlockQuic(): String {
        val text = source.content
        val body = routingBodies(text).first { daeEntries(text.substring(it).lines()).isNotEmpty() }
        val separator = if (text.startsWith("\n", body.first)) "" else "\n"
        return text.replaceRange(body.first, body.first, "\n$INDENT$QUIC$separator")
    }

    /** Replaces routing in [holders], adds missing groups to [source], and folds in the DNS edit, if any. */
    fun withTemplate(template: String, existing: Set<String>, quic: Boolean = blockQuic, dns: Pair<HonkSource, String>? = null): List<Pair<HonkSource, String>> = buildList {
        val body = template.substring(routingBodies(template).single())
        val rules = if (quic) "\n$INDENT$QUIC$body" else body
        val written = addGroups(replaceRouting(dns.textFor(source), rules), template, existing)
        if (source.content != written) add(source to written)
        for (other in holders.filterNot { it == source }.sortedBy { it.path }) {
            val cleared = replaceRouting(dns.textFor(other), null)
            if (other.content != cleared) add(other to cleared)
        }
        if (dns != null && dns.first !in holders && dns.first != source) add(dns)
    }

    private fun Pair<HonkSource, String>?.textFor(target: HonkSource): String = if (this?.first == target) second else target.content

    companion object {
        fun of(config: HonkConfig): HonkRouting {
            val holders = config.files.mapNotNull { source ->
                val bodies = routingBodies(source.content)
                if (bodies.isEmpty()) null else source to routingEntries(source.content, bodies)
            }
            val nonempty = holders.filter { it.second.isNotEmpty() }
            val source = (nonempty.firstOrNull() ?: holders.firstOrNull())?.first ?: config.main
            val template = nonempty.singleOrNull()?.second?.filterNot { it == QUIC }?.let { rules ->
                HonkTemplates.routing.entries.firstOrNull { it.value == rules }?.key
            }
            return HonkRouting(source, template, holders.any { QUIC in it.second }, holders.map { it.first })
        }
    }
}

/** Where the rules of [routing] come from: the template it is, else the user's own files. */
internal fun honkRuleSource(routing: HonkRouting): RvRuleSource = routing.template?.let { RvRuleSource.Template(rvTemplate(it)) } ?: RvRuleSource.File

internal fun withoutBlockQuic(config: HonkConfig, rules: HonkRules): Pair<HonkSource, String> {
    val rule = rules.rules.firstOrNull { it.expression == QUIC_MATCH && it.outbound == "block" && !it.must }
    return statementAt(config, rule?.source).removed()
}

/** Whether 封鎖廣告's DNS rule is among honk's running request rules. */
internal fun blocksAds(dns: HonkDnsRules): Boolean = dns.request.any { it.expression == ADS }

/**
 * The file and new text for 封鎖廣告: on takes up the paused rule, or puts one first in the running DNS requests, or in
 * the main file when the request fallback is implicit and no request rules are written. Off removes the rule from its source file.
 * Null when there is nothing to change.
 */
internal fun adsEdit(config: HonkConfig, dns: HonkDnsRules, on: Boolean): Pair<HonkSource, String>? {
    if (!on) {
        val at = dns.request.firstOrNull { it.expression == ADS }?.source ?: return null
        val source = config.sources.firstOrNull { it.id == at.sourceId } ?: throw EngineException(ErrorCode.Busy)
        val lines = source.content.lines()
        if (daeCode(lines.getOrNull(at.line - 1).orEmpty()) != ADS) throw EngineException(ErrorCode.Busy)
        return source to lines.filterIndexed { index, _ -> index != at.line - 1 }.joinToString("\n")
    }
    if (blocksAds(dns)) return null
    pausedDnsRules(config, "request").firstOrNull { it.expression == ADS }?.let { return statementAt(config, it.source).replaced(ADS) }
    val at = dns.request.lastOrNull { it.source != null }?.source
    if (at == null) {
        val main = config.main
        val anchor = dns.requestFallbackAnchor?.takeIf { it.sourceId == main.id }
        return insertStatements(HonkConfig(listOf(main), config.generationId), anchor?.place, listOf(ADS), "dns", ROUTING, "request")
    }
    val source = config.sources.firstOrNull { it.id == at.sourceId } ?: throw EngineException(ErrorCode.Busy)
    val lines = source.content.lines()
    val body = daeBlock(source.content, "dns", ROUTING, "request") ?: throw EngineException(ErrorCode.Busy)
    val indent = lines.getOrNull(body.first)?.takeWhile { it == ' ' } ?: "$INDENT$INDENT$INDENT"
    return source to (lines.take(body.first) + "$indent$ADS" + lines.drop(body.first)).joinToString("\n")
}

/** Empty request blocks and an implicit fallback do not provide rules to keep. */
internal fun hasDnsRequests(dns: HonkDnsRules): Boolean = dns.request.any { !it.isFallback || it.source != null }

/** The template's request rules and missing upstreams. */
internal fun templateDns(template: String, upstreams: HonkDnsUpstreams, ads: Boolean): String {
    val declared = upstreams.upstreams.filter { it.source != null }.mapTo(mutableSetOf()) { it.name }
    val lines = template.lines()
    val servers = lines.slice(checkNotNull(daeBlock(template, "dns", "upstream")))
        .filter { daeCode(it).substringBefore(':') !in declared }
    val requests = lines.slice(checkNotNull(daeBlock(template, "dns", ROUTING, "request")))
    return buildString {
        append("\n\ndns {\n")
        if (servers.isNotEmpty()) {
            append("    upstream {\n")
            servers.forEach { appendLine(it) }
            append("    }\n")
        }
        append("    routing {\n        request {\n")
        if (ads) appendLine("            $ADS")
        requests.filterNot { ads && it.trimEnd().endsWith(ADS) }.forEach { appendLine(it) }
        append("        }\n    }\n}\n")
    }
}

private fun addGroups(content: String, template: String, existing: Set<String>): String {
    val templateLines = template.lines()
    val added = daeChildren(template, GROUP).filter { it.first !in existing }.flatMap { templateLines.slice(it.second) }
    if (added.isEmpty()) return content
    val groups = daeBlock(content, GROUP) ?: return (listOf("group {") + added + listOf("}", "", content)).joinToString("\n")
    val lines = content.lines()
    return (lines.take(groups.last + 1) + added + lines.drop(groups.last + 1)).joinToString("\n")
}

private fun replaceRouting(content: String, rules: String?): String {
    val bodies = routingBodies(content)
    if (bodies.isEmpty() && rules != null) return "$content\n\nrouting {$rules}\n"
    val text = StringBuilder(content)
    for (i in bodies.indices.reversed()) {
        val body = bodies[i]
        val replacement = if (i == 0 && rules != null) rules else "\n"
        if (replacement == "\n" && content.substring(body).isBlank()) continue
        val closingIndent = content.substring(body).substringAfterLast('\n', "").takeWhile { it == ' ' || it == '\t' }
        text.replace(body.first, body.last + 1, replacement + closingIndent)
    }
    return text.toString()
}

/** The bodies of top-level routing blocks, including inline and repeated blocks. */
private fun routingBodies(text: String): List<IntRange> = buildList {
    var depth = 0
    var offset = 0
    var body = -1
    var header = ""
    for (line in text.split('\n')) {
        val code = daeCode(line)
        val at = offset + line.indexOf(code)
        var start = 0
        daeBraces(code).forEachIndexed { i, brace ->
            when (brace) {
                '{' -> if (depth++ == 0 && code.substring(start, i).trim().ifEmpty { header } == ROUTING) body = at + i + 1

                '}' -> if (--depth == 0) {
                    if (body >= 0) add(body until at + i)
                    body = -1
                    start = i + 1
                    header = ""
                }
            }
        }
        if (depth == 0) header = code.substring(start).trim().ifEmpty { header }
        offset += line.length + 1
    }
}

internal fun routingEntries(text: String): List<String> = routingEntries(text, routingBodies(text))

private fun routingEntries(text: String, bodies: List<IntRange>): List<String> = bodies.flatMap { daeEntries(text.substring(it).lines()) }

/** 阻擋 QUIC: UDP to port 443 is refused, so apps fall back to TCP (doona web's templates write the same rule). */
private const val QUIC_MATCH = "l4proto(udp) && dport(443)"
private const val QUIC = "$QUIC_MATCH -> block"

/** 封鎖廣告: ad domains get an empty answer. */
private const val ADS = "qname(geosite:category-ads-all) -> reject"

private const val ROUTING = "routing"
private const val GEOSITE = "geosite:"
private const val GROUP = "group"
private const val INDENT = "    "
