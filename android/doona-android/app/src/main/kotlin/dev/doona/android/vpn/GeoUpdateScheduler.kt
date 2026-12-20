package dev.doona.android.vpn

import dev.doona.android.engine.Status
import dev.doona.android.feature.model.RvGeoUpdate
import dev.doona.android.honk.GeoData
import dev.doona.android.honk.GeoDataAutoUpdate
import dev.doona.android.honk.NativeSettings
import dev.doona.android.honk.geoData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

/** One IO coroutine for the process. In Standby only StateFlow subscriptions remain, never a timer. */
internal class GeoUpdateScheduler(
    private val settings: NativeSettings,
    private val clock: () -> Instant = Instant::now,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    private val changes = MutableStateFlow(0L)

    // An unchanged download doesn't advance either file's mtime. Its successful check still earns a full interval.
    private var completed: Instant? = null

    fun reschedule() = changes.update { it + 1 }

    suspend fun follow(status: StateFlow<Status>) {
        combine(status, changes) { session, revision -> session to revision }.collectLatest { (session, revision) ->
            if (session !is Status.Running) return@collectLatest
            scheduleWhile { status.value == session && changes.value == revision }
        }
    }

    private suspend fun scheduleWhile(current: () -> Boolean) {
        while (current()) {
            try {
                val policy = settings.geoSchedule() ?: return
                if (!policy.enabled || !current()) return
                val before = settings.api.geoData()
                if (!current()) return
                val ready = waitUntilDue(policy, before, current) ?: continue
                if (!current()) return
                val result = settings.updateGeo(ready, 1.seconds)
                if (result.update == RvGeoUpdate.Failed) delay(1.hours) else completed = clock()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // All supported interval schedules are at least one hour. No tight loop on a broken source or API.
                delay(1.hours)
            } catch (_: LinkageError) {
                return // The open barrier permanently disabled this core.
            }
        }
    }

    private suspend fun waitUntilDue(policy: GeoDataAutoUpdate, before: GeoData, current: () -> Boolean): GeoData? {
        if (before.updating) return before // Join a manual update; do not submit another.
        val start = clock()
        val modified = before.lastModified()
        val checked = before.successfulCheck()
        val reference = listOfNotNull(modified, checked, completed).maxOrNull()
        val due = {
            policy.cron?.let { GeoCron.parse(it)?.nextAfter(reference ?: start, zone()) }
                ?: reference?.plus(Duration.ofHours(policy.intervalHours.takeIf { it > 0 }?.toLong() ?: 24L)) ?: start
        }
        var now = start
        var deadline = due()
        if (deadline <= now) return before
        // delay() follows the monotonic clock, which stops in deep sleep. Re-read the wall clock and zone at least every 15 minutes.
        while (deadline > now) {
            val wait = Duration.between(now, deadline).coerceAtMost(Duration.ofMinutes(15))
            // Round up so that a deadline with sub-millisecond precision is not fired early.
            delay(wait.toMillis() + if (wait.nano % 1_000_000 == 0) 0L else 1L)
            if (!current()) return null
            now = clock()
            deadline = due()
        }
        val latest = settings.api.geoData()
        // A manual check can advance its deadline without replacing either file.
        return latest.takeIf { it.updating || (it.lastModified() == modified && it.successfulCheck() == checked) }
    }

    private fun GeoData.successfulCheck(): Instant? = if (lastError == null) lastCheckedAt?.let(::parseTimestamp) else null

    private fun GeoData.lastModified(): Instant? = assets.maxOfOrNull { it.modifiedAt?.let(::parseTimestamp) ?: Instant.MIN }?.takeUnless { it == Instant.MIN }

    private fun parseTimestamp(text: String): Instant = OffsetDateTime.parse(text).toInstant()
}
