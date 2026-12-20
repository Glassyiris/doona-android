package dev.doona.android.vpn

import dev.doona.android.engine.Status
import dev.doona.android.feature.model.RvGeoInterval
import dev.doona.android.honk.NativeSettings
import dev.doona.android.honk.SettingsHonk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
class GeoUpdateSchedulerTest {
    private class Host(val scope: TestScope, val base: Instant = Instant.parse("2026-12-01T00:00:00Z")) {
        val api = SettingsHonk()
        private val status = MutableStateFlow<Status>(Status.Stopped)
        private val scheduler: GeoUpdateScheduler
        val settings = NativeSettings(api, onGeoScheduleChanged = ::reschedule)
        val posts get() = api.calls.count { it.method == "POST" }

        init {
            scheduler = GeoUpdateScheduler(settings, { base.plusMillis(scope.testScheduler.currentTime) }, { ZoneOffset.UTC })
            scope.backgroundScope.launch { scheduler.follow(status) }
            api.now("POST", UPDATE, 202, SettingsHonk.GEODATA_QUEUED)
            api.now("GET", SettingsHonk.GEODATA_OPERATION, 200, SettingsHonk.geoUpdate())
            api.now("PATCH", SETTINGS, 200, "{}")
            data(base)
            policy(24)
        }

        private fun reschedule() = scheduler.reschedule()
        fun policy(hours: Int, cron: String? = null, enabled: Boolean = true) = api.now("GET", SETTINGS, 200, SettingsHonk.runtimeSettings(enabled, hours, cron))
        fun data(modified: Instant?, updating: Boolean = false) = api.now("GET", GEO, 200, geo(modified, updating))
        fun geo(modified: Instant?, updating: Boolean = false): String {
            val timestamp = modified?.let { "\"$it\"" } ?: "null"
            return """{"assets":[{"kind":"geoip","sha256":"a","modified_at":$timestamp}],"updating":$updating}"""
        }
        fun run() {
            status.value = Status.Running(1)
            advance(0)
        }
        fun stop() {
            status.value = Status.Stopped
            advance(0)
        }
        fun advance(ms: Long) {
            scope.testScheduler.advanceTimeBy(ms)
            scope.testScheduler.runCurrent()
        }
        fun close() {
            stop()
        }
    }

    @Test
    fun standbyNeverReadsOrSchedulesEvenAfterSettingsChange() = runTest {
        val host = Host(this)
        host.advance(30 * DAY)
        assertTrue("Standby must not read the API", host.api.calls.isEmpty())
        host.settings.setGeoInterval(RvGeoInterval.Weekly)
        host.advance(30 * DAY)
        assertEquals(listOf("PATCH"), host.api.calls.map { it.method })
    }

    @Test
    fun runningWithoutAnEnabledPolicyHasNoTimer() = runTest {
        for (body in listOf("{}", """{"geodata":{}}""", SettingsHonk.runtimeSettings(enabled = false))) {
            val host = Host(this)
            host.api.now("GET", SETTINGS, 200, body)
            host.run()
            host.advance(30 * DAY)
            assertEquals(body, listOf(SETTINGS), host.api.calls.map { it.path })
            host.close()
        }
    }

    @Test
    fun dailyWeeklyCustomAndCronFireOnlyAtTheExactDeadline() = runTest {
        val cases = listOf(Triple(24, null, DAY), Triple(168, null, 7 * DAY), Triple(6, null, 6 * HOUR), Triple(24, "0 3 * * *", 3 * HOUR), Triple(0, "bad cron", DAY))
        for ((hours, cron, wait) in cases) {
            val host = Host(this)
            host.data(host.base.plusMillis(testScheduler.currentTime))
            host.policy(hours, cron)
            host.run()
            val until = if (cron == "0 3 * * *") {
                val now = host.base.plusMillis(testScheduler.currentTime).atZone(ZoneOffset.UTC)
                val at = now.toLocalDate().atTime(3, 0).toInstant(ZoneOffset.UTC)
                java.time.Duration.between(now.toInstant(), if (at > now.toInstant()) at else at.plusMillis(DAY)).toMillis()
            } else {
                wait
            }
            host.advance(until - 1)
            assertEquals(listOf(SETTINGS, GEO), host.api.calls.map { it.path })
            host.advance(1)
            assertEquals(1, host.posts)
            assertTrue(host.api.calls.any { it.path == SettingsHonk.GEODATA_OPERATION })
            // The data can be byte-identical; completing the check must not trigger another POST.
            host.advance(HOUR)
            assertEquals(1, host.posts)
            host.close()
        }
    }

    @Test
    fun persistedAndManualUnchangedChecksMoveTheDeadlineButFailedChecksDoNot() = runTest {
        val host = Host(this)
        val modified = host.base.minusMillis(2 * DAY).toString()
        fun checked(at: Instant) = SettingsHonk.geoData(checked = at.toString(), modified = modified)
        host.api.now("GET", GEO, 200, checked(host.base))
        host.run()
        host.advance(DAY - HOUR)
        assertEquals(0, host.posts)
        host.api.now("GET", GEO, 200, checked(host.base.plusMillis(DAY - HOUR)))
        host.advance(DAY - 1)
        assertEquals(0, host.posts)
        host.advance(1)
        assertEquals(1, host.posts)
        host.close()
        val failed = Host(this)
        failed.api.now("GET", GEO, 200, SettingsHonk.geoData(checked = failed.base.plusMillis(testScheduler.currentTime).toString(), modified = modified, error = SettingsHonk.GEODATA_ERROR))
        failed.run()
        assertEquals(1, failed.posts)
    }

    @Test
    fun stoppingCancelsTomorrowAndReconnectingFindsTheOverdueUpdate() = runTest {
        val host = Host(this)
        host.run()
        host.advance(DAY - 1)
        host.stop()
        val reads = host.api.calls.size
        host.advance(3 * DAY)
        assertEquals(reads, host.api.calls.size)
        host.run()
        assertEquals(1, host.posts)
    }

    @Test
    fun successfulPatchesReplaceDeadlinesAndOffDisarmsThem() = runTest {
        val host = Host(this)
        host.run()
        host.advance(HOUR)
        host.policy(168)
        host.settings.setGeoInterval(RvGeoInterval.Weekly)
        host.advance(3 * DAY)
        assertEquals(0, host.posts)
        host.policy(24)
        host.settings.setGeoInterval(RvGeoInterval.Daily)
        host.advance(0)
        assertEquals(1, host.posts)
        host.advance(1000)
        host.policy(24, enabled = false)
        host.settings.setGeoInterval(RvGeoInterval.Off)
        host.advance(0)
        val reads = host.api.calls.size
        host.advance(8 * DAY)
        assertEquals(reads, host.api.calls.size)
    }

    @Test
    fun conflictJoinsManualUpdateWithoutAnotherDownload() = runTest {
        val host = Host(this)
        host.data(null)
        host.api.now("POST", UPDATE, 409, SettingsHonk.GEODATA_IN_FLIGHT)
        host.run()
        assertEquals(1, host.posts)
        host.data(null, updating = true)
        host.advance(5_000)
        host.data(host.base)
        host.advance(1_000 + HOUR)
        assertEquals(1, host.posts)
        assertTrue(host.api.calls.none { it.path.startsWith("/api/v1/operations/") })
    }

    @Test
    fun failedDownloadWaitsAnHourBeforeRetrying() = runTest {
        val host = Host(this)
        host.data(null)
        host.api.now("GET", SettingsHonk.GEODATA_OPERATION, 200, SettingsHonk.geoUpdate(status = "failed"))
        host.run()
        val reads = host.api.calls.size
        host.advance(HOUR - 1)
        assertEquals(reads, host.api.calls.size)
        host.advance(1)
        assertEquals(2, host.posts)
        host.stop()
    }

    @Test
    fun rfc3339TimestampsWithTimezoneOffsetsAreParsed() = runTest {
        val host = Host(this)
        // 2026-12-01T08:00:00+08:00 equals host.base (2026-12-01T00:00:00Z).
        host.api.now("GET", GEO, 200, SettingsHonk.geoData(checked = "2026-12-01T08:00:00+08:00", modified = "2026-11-30T08:00:00+08:00"))
        host.run()
        host.advance(DAY - 1)
        assertEquals(0, host.posts)
        host.advance(1)
        assertEquals(1, host.posts)
        host.close()
    }

    private companion object {
        const val SETTINGS = "/api/v1/runtime/settings"
        const val GEO = "/api/v1/geodata"
        const val UPDATE = "$GEO/update"
        const val HOUR = 3_600_000L
        const val DAY = 24 * HOUR
    }
}
