package dev.doona.android.feature.policies

import dev.doona.android.engine.EngineException
import dev.doona.android.honk.HonkConfig
import dev.doona.android.honk.HonkDnsRule
import dev.doona.android.honk.HonkDnsRules
import dev.doona.android.honk.HonkSource
import dev.doona.android.honk.HonkSourceAt
import dev.doona.android.honk.HonkSpan
import dev.doona.android.honk.daeBlock
import dev.doona.android.honk.daeChildren
import dev.doona.android.honk.daeEntries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HonkTemplatesTest {
    @Test
    fun aTemplateWrittenWholeIsThatTemplateWithOrWithoutQuic() {
        for (id in HonkTemplates.ids) {
            val routing = HonkRouting.of(config(HonkTemplates.text(id)))
            assertEquals(id, routing.template)
            assertFalse(routing.blockQuic)
            val quic = HonkRouting.of(config(routing.withBlockQuic()))
            assertEquals(id, quic.template)
            assertTrue(quic.blockQuic)
        }
    }

    @Test
    fun routingEditedByHandOrSplitOverFilesIsNoTemplate() {
        val edited = HonkTemplates.text("gfw").replace("fallback:", "domain(example.com) -> direct\n    fallback:")
        assertNull(HonkRouting.of(config(edited)).template)
        val split = HonkConfig(listOf(source("a", HonkTemplates.text("gfw")), source("b", "routing {\n    fallback: direct\n}\n", "include")), "g")
        assertNull(HonkRouting.of(split).template)
        assertNull(HonkRouting.of(config("global {\n    log_level: info\n}\n")).template)
    }

    @Test
    fun adsTakeUpThePausedRuleOfTheTemplates() {
        val text = HonkTemplates.text("cn-direct")
        val paused = text.lines().indexOfFirst { it.startsWith("# paused r-") }
        val fallback = text.lines().indexOfFirst { it.trim() == "fallback: cloudflare" } + 1
        val added = checkNotNull(adsEdit(config(text), dns(rule("fallback: cloudflare", fallback, "fallback")), on = true)).second
        assertEquals(text.lines().toMutableList().also { it[paused] = "qname(geosite:category-ads-all) -> reject" }, added.lines())
    }

    @Test
    fun adsGoFirstIntoTheRequestsHonkRunsAndOutOfTheLineHonkReadThemFrom() {
        val text = HonkTemplates.text("cn-direct").lines().filterNot { it.startsWith("# paused r-") }.joinToString("\n")
        val lines = text.lines()
        val fallback = lines.indexOfFirst { it.trim() == "fallback: cloudflare" } + 1
        val off = dns(rule("qname(geosite:cn) -> alidns", fallback - 1), rule("fallback: cloudflare", fallback, "fallback"))
        assertFalse(blocksAds(off))
        assertNull(adsEdit(config(text), off, on = false))
        val (source, added) = checkNotNull(adsEdit(config(text), off, on = true))
        assertEquals("main", source.id)
        val at = added.lines().indexOfFirst { it.trim() == "qname(geosite:category-ads-all) -> reject" }
        assertEquals(lines.indexOfFirst { it.trim() == "request {" } + 1, at)
        assertEquals(lines[at].takeWhile { it == ' ' }, added.lines()[at].takeWhile { it == ' ' })
        val on = dns(rule("qname(geosite:category-ads-all) -> reject", at + 1), rule("fallback: cloudflare", fallback + 1, "fallback"))
        assertTrue(blocksAds(on))
        assertNull(adsEdit(config(added), on, on = true))
        assertEquals(text, checkNotNull(adsEdit(config(added), on, on = false)).second)
    }

    @Test
    fun adsWithOnlyAnImplicitFallbackGoInTheMainFilesRequestBlock() {
        val ads = "qname(geosite:category-ads-all) -> reject"
        val fallback = dns(HonkDnsRule("i:1:dns_request:fallback", 0, "fallback: default", "upstream", "default", null, "fallback"))
        val emptyRequest = "        request {\n        }\n"
        val include = source("i", "dns {\n    routing {\n$emptyRequest    }\n}\n", "include")
        val withAds = "        request {\n            $ads\n        }\n"
        val response = "        response {\n            fallback: accept\n        }\n"
        val mainWithDns = "dns {\n    routing {\n"
        val end = "    }\n}\n"
        for ((original, expected) in listOf(
            "# main\n" to "# main\n$mainWithDns$withAds$end",
            "dns {\n}\n" to "$mainWithDns$withAds$end",
            "$mainWithDns$response$end" to "$mainWithDns$response$withAds$end",
            "$mainWithDns$emptyRequest$response$end" to "$mainWithDns$withAds$response$end",
        )) {
            val main = source("main", original)
            val (file, written) = checkNotNull(adsEdit(HonkConfig(listOf(main, include), "g"), fallback, on = true))
            assertEquals(main, file)
            assertEquals(expected, written)
        }
    }

    @Test
    fun aTemplateTakesTheRoutingKeepsTheFilesGroupsAddsItsOwnAndKeepsQuic() {
        val hand = HonkTemplates.text("cn-direct").replace("    fallback: proxy\n", "    domain(suffix: corp.example) -> direct\n    fallback: proxy\n")
        val routing = HonkRouting.of(config(HonkRouting.of(config(hand)).withBlockQuic()))
        assertNull(routing.template)
        val written = routing.withTemplate(HonkTemplates.text("services"), daeChildren(hand, "group").map { it.first }.toSet()).single().second
        val after = HonkRouting.of(config(written))
        assertEquals("services", after.template)
        assertTrue(after.blockQuic)
        val groups = daeChildren(written, "group").map { it.first }
        val own = daeChildren(hand, "group").map { it.first }
        val theirs = daeChildren(HonkTemplates.text("services"), "group").map { it.first }
        assertEquals(own + theirs.filter { it !in own }, groups)
        assertEquals(daeBlock(hand, "dns")?.let { hand.lines().slice(it) }, daeBlock(written, "dns")?.let { written.lines().slice(it) })
    }

    @Test
    fun aFileWithNoGroupsGetsTheTemplatesGroupBlock() {
        val bare = "routing {\n    fallback: direct\n}\n"
        val written = HonkRouting.of(config(bare)).withTemplate(HonkTemplates.text("gfw"), setOf("proxy")).single().second
        assertEquals("gfw", HonkRouting.of(config(written)).template)
        assertEquals(daeChildren(HonkTemplates.text("gfw"), "group").map { it.first } - "proxy", daeChildren(written, "group").map { it.first })
    }

    @Test
    fun firstDeclarationWritesOnlyUserUpstreamAndUsesTheLastWritableBlock() {
        val empty = config("")
        fun declared(text: String) = daeEntries(text.lines().slice(daeBlock(text, "dns", "upstream")!!)).map { it.substringBefore(':') }
        assertEquals(listOf("new"), declared(upstreamAdded(empty, "new", "udp://1").second))
        assertEquals(listOf("default"), declared(upstreamAdded(empty, "default", "udp://2").second))
        assertEquals("dns {\n    upstream {\n        new: 'udp://1'\n    }\n}", upstreamAdded(config("dns {\n    upstream {\n    }\n}"), "new", "udp://1").second)
        for (name in listOf("request", "response")) {
            assertEquals("dns {\n    routing {\n        $name {\n            match -> reject\n        }\n    }\n}\n", insertStatements(empty, null, listOf("match -> reject"), "dns", "routing", name).second)
        }
        val main = source("main", "routing {\n}")
        val include = source("i", "routing {\r\n}\r\n", "include")
        val (file, text) = insertStatements(HonkConfig(listOf(main, include), "g"), null, listOf("domain(a) -> direct"), "routing")
        assertEquals(include, file)
        assertEquals("routing {\r\n    domain(a) -> direct\r\n}\r\n", text)
        assertEquals("routing {\n    domain(a) -> direct\n}\n", insertStatements(empty, null, listOf("domain(a) -> direct"), "routing").second)
        val locked = HonkSource("i", "i.dae", "include", "hash", "routing {\n}", false, 1, "now")
        assertThrows(EngineException::class.java) { insertStatements(HonkConfig(listOf(main, locked), "g"), null, listOf("domain(a) -> direct"), "routing") }
    }

    @Test
    fun aRuleOverTwoLinesIsEditedWhole() {
        val text = "routing {\n    domain(a.example) && # both\n        dport(443) -> proxy # web\n    fallback: direct\n}\n"
        val rule = statementAt(config(text), HonkSourceAt("main.dae", "main", 2, 5, HonkSpan(2, 5, 3, 28), "0".repeat(64)))
        assertEquals("domain(a.example) && dport(443) -> proxy", rule.code)
        assertEquals("routing {\n    dip(1.1.1.1) -> direct # web\n    fallback: direct\n}\n", rule.replaced("dip(1.1.1.1) -> direct").second)
        assertEquals("routing {\n    fallback: direct\n}\n", rule.removed().second)
        assertEquals("routing {\n    # both\n    $PAUSED${rule.code} # web\n    fallback: direct\n}\n", rule.commented(PAUSED).second)
    }

    @Test
    fun addingFirstDnsUpstreamNoAliDnsQuotesApostropheAndRewritesDefault() {
        val cfg = config("dns {\n    routing {\n        request {\n            fallback: default\n        }\n    }\n}\n")
        val written = upstreamAdded(cfg, "cf", "https://example.com/a'b").second
        assertFalse(written.contains("223.5.5.5"))
        assertTrue(written.contains("cf: \"https://example.com/a'b\""))
        assertTrue(written.contains("fallback: cf"))
        assertFalse(written.contains("fallback: default"))
    }

    private fun config(text: String) = HonkConfig(listOf(source("main", text)), "g")

    private fun source(id: String, text: String, kind: String = "main") = HonkSource(id, "$id.dae", kind, "0".repeat(64), text, true, text.lines().size, "2026-08-15T09:30:00Z")

    private fun rule(expression: String, line: Int, kind: String = "rule") =
        HonkDnsRule("d$line", line, expression, "upstream", null, HonkSourceAt("main.dae", "main", line, 13), kind)

    private fun dns(vararg request: HonkDnsRule) = HonkDnsRules("generation-1", request.toList(), emptyList())
}
