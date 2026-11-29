package dev.doona.android.feature.diagnostics

import dev.doona.android.honk.FakeHonk
import org.junit.Assert.assertEquals
import org.junit.Test

class DiagReadsTest {
    /** DNS 統計 follows honk's cursor from the newest page and stops at its bound, keeping honk's count of what it retains. */
    @Test
    fun theStatisticsReadAtMostTheirPagesOfTheLog() {
        val api = FakeHonk().apply {
            on("GET", "/api/v1/dns/log?limit=200", 200, page("c1", "a.example."))
            on("GET", "/api/v1/dns/log?limit=200&cursor=c1", 200, page("c2", "b.example."))
            on("GET", "/api/v1/dns/log?limit=200&cursor=c2", 200, page(null, "c.example."))
        }
        val two = api.dnsLogPages(2)
        assertEquals(listOf("a.example.", "b.example."), two.records.map { it.name })
        assertEquals(RETAINED, two.retained)
        assertEquals(listOf("a.example.", "b.example.", "c.example."), api.dnsLogPages(5).records.map { it.name })
        assertEquals(5, api.calls.size)
    }

    private fun page(next: String?, name: String): String {
        val record = """{"id":"$name","observed_at":"2026-08-15T09:59:59Z","question":{"name":"$name","type":"A"},"status":"NOERROR",""" +
            """"cached":false,"route":{"source":"dns.routing","rule":null},"elapsed_ms":38,"answers":[]}"""
        return """{"observed_at":"2026-08-15T10:00:00Z","total":$RETAINED,"next_cursor":${next?.let { "\"$it\"" } ?: "null"},"records":[$record]}"""
    }

    private companion object {
        const val RETAINED = 600
    }
}
