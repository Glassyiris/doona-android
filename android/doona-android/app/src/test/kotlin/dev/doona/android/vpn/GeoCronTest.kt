package dev.doona.android.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class GeoCronTest {
    private fun next(expr: String, after: String, zone: String = "UTC") = GeoCron.parse(expr)?.nextAfter(Instant.parse(after), ZoneId.of(zone))

    @Test
    fun stepsRangesListsAndSundayAliasesMatchTheLocalCalendar() {
        assertEquals(Instant.parse("2026-12-01T03:30:00Z"), next("0,30 1-3/2 */3 1-12 *", "2026-12-01T03:00:00Z"))
        for (dow in listOf("0", "7", "5-7")) assertEquals(Instant.parse("2026-11-15T03:00:00Z"), next("0 3 * * $dow", "2026-11-14T04:00:00Z"))
        assertEquals(Instant.parse("2028-02-29T00:00:00Z"), next("0 0 29 2 *", "2026-12-01T00:00:00Z"))
        assertEquals(Instant.parse("2027-02-01T00:00:00Z"), next("0 0 31 2 1", "2026-12-01T00:00:00Z"))
    }

    @Test
    fun skippedTimeIsNotShiftedAndRepeatedTimeFiresOnlyOnce() {
        val zone = "America/New_York"
        assertEquals(Instant.parse("2026-03-09T06:30:00Z"), next("30 2 * * *", "2026-03-08T05:00:00Z", zone))
        assertEquals(Instant.parse("2026-11-02T06:30:00Z"), next("30 1 * * *", "2026-11-01T05:30:00Z", zone))
    }

    @Test
    fun malformedOrImpossibleSchedulesFallBack() {
        for (bad in listOf("", "0 3 * *", "60 3 * * *", "0 */0 * * *", "0 3 * * 8", "0 1,,2 * * *", "0 7-3 * * *", "0 0 31 2 *")) {
            assertNull(bad, next(bad, "2026-12-01T00:00:00Z"))
        }
    }
}
