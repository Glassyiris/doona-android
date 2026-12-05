package dev.doona.android.vpn

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Five numeric cron fields; Sunday is 0 or 7. Evaluate wall time, not a repeating 24-hour timer. */
internal class GeoCron private constructor(
    private val minutes: IntArray,
    private val hours: IntArray,
    private val days: Long,
    private val months: Long,
    private val weekdays: Long,
    private val bothDays: Boolean,
) {
    fun nextAfter(after: Instant, zone: ZoneId): Instant? {
        var date = after.atZone(zone).toLocalDate()
        val end = date.plusYears(400) // One complete Gregorian cycle, including leap days.
        while (date <= end) {
            if (!months.has(date.monthValue)) {
                date = date.withDayOfMonth(1).plusMonths(1)
                continue
            }
            if (matchesDay(date)) firstOn(date, after, zone)?.let { return it }
            date = date.plusDays(1)
        }
        return null
    }

    private fun matchesDay(date: LocalDate): Boolean {
        val day = days.has(date.dayOfMonth)
        val weekday = weekdays.has(date.dayOfWeek.value % 7)
        return if (bothDays) day && weekday else day || weekday
    }

    private fun firstOn(date: LocalDate, after: Instant, zone: ZoneId): Instant? {
        for (hour in hours) for (minute in minutes) {
            val local = date.atTime(hour, minute)
            // A skipped local time does not fire. A repeated local time fires at its first occurrence only.
            val offset = zone.rules.getValidOffsets(local).firstOrNull() ?: continue
            val instant = local.toInstant(offset)
            if (instant > after) return instant
        }
        return null
    }

    companion object {
        private val spaces = Regex("\\s+")

        fun parse(text: String): GeoCron? {
            val fields = text.trim().split(spaces)
            if (fields.size != 5) return null
            val minutes = field(fields[0], 0..59) ?: return null
            val hours = field(fields[1], 0..23) ?: return null
            val days = field(fields[2], 1..31) ?: return null
            val months = field(fields[3], 1..12) ?: return null
            val week = field(fields[4], 0..7) ?: return null
            return GeoCron(members(minutes, 59), members(hours, 23), days, months, week or (week shr 7), fields[2].startsWith('*') || fields[4].startsWith('*'))
        }

        private fun field(text: String, valid: IntRange): Long? {
            var mask = 0L
            for (item in text.split(',')) {
                val base = item.substringBefore('/')
                val range = range(base, valid) ?: return null
                val step = if (base == item) 1 else positiveStep(item.substringAfter('/'), base) ?: return null
                for (n in range step step) mask = mask or (1L shl n)
            }
            return mask
        }

        private fun range(text: String, valid: IntRange): IntRange? {
            if (text == "*") return valid
            val from = number(text.substringBefore('-')) ?: return null
            val to = number(text.substringAfter('-', text)) ?: return null
            return (from..to).takeIf { from in valid && to in valid && from <= to }
        }

        private fun positiveStep(text: String, base: String): Int? = number(text)?.takeIf { it > 0 && (base == "*" || '-' in base) }
        private fun number(text: String): Int? = text.takeIf { it.all { c -> c in '0'..'9' } }?.toIntOrNull()
        private fun members(mask: Long, maximum: Int) = (0..maximum).filter { mask.has(it) }.toIntArray()
        private fun Long.has(value: Int) = this and (1L shl value) != 0L
    }
}
