package dev.doona.android.honk

import org.junit.Assert.assertEquals
import org.junit.Test

/** honk sends a rule's bytes as decimal strings of u64 counters. */
class NativeRoutingTest {
    @Test
    fun aRulesBytesAddBothWays() {
        assertEquals(1_196_420_000L, rule("115656745", "1080763255").bytes)
    }

    @Test
    fun bytesPastLongStopAtItsMaximumInsteadOfThrowing() {
        assertEquals(Long.MAX_VALUE, rule("18446744073709551615", "0").bytes)
        assertEquals(Long.MAX_VALUE, rule(Long.MAX_VALUE.toString(), "1").bytes)
    }

    private fun rule(up: String, down: String) = HonkRule("traffic:0", 0, "domain(a.example) -> Proxy", "Proxy", false, null, "rule", up, down)
}
