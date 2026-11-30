package com.javierrb35.bibliotecaia.analytics

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** Descriptive patterns of the available observations, not estimates of missing days. */
object ReadingPatterns {
    data class Average(val observedDays: Int, val averageMs: Long?)
    data class Month(val totalMs: Long, val observedDays: Int)
    data class Summary(val daysInWindow: Long, val averageActiveDayMs: Long?,
                       val longestRecordedStreak: Int, val recent7: Average,
                       val weekdays: Map<Int, Average>, val months: Map<Int, Month>,
                       val hours: Map<Int, Long>)

    fun calculate(daily: Map<LocalDate, Long>, window: ReadingDashboardFacts.Window,
                  hours: Map<Int, Long> = emptyMap()): Summary {
        val recorded = daily.filter { (day, ms) -> day >= window.from && day < window.until && ms > 0 }
        fun average(values: Collection<Long>) = Average(values.size,
            if (values.isEmpty()) null else values.sum() / values.size)
        var streak = 0
        var longest = 0
        var last: LocalDate? = null
        for (day in recorded.keys.sorted()) {
            streak = if (last?.plusDays(1) == day) streak + 1 else 1
            longest = maxOf(longest, streak)
            last = day
        }
        val recentStart = maxOf(window.from, window.until.minusDays(7))
        val weekdays = (1..7).associateWith { weekday ->
            average(recorded.filterKeys { it.dayOfWeek.value == weekday }.values)
        }
        val months = recorded.entries.groupBy { it.key.monthValue }.mapValues { (_, entries) ->
            Month(entries.sumOf { it.value }, entries.size)
        }
        return Summary(ChronoUnit.DAYS.between(window.from, window.until), average(recorded.values).averageMs,
            longest, average(recorded.filterKeys { it >= recentStart }.values), weekdays, months, hours)
    }

    /** Clock-hour profile across observed intervals. Split at local hour boundaries
     * and offset transitions, including repeated or skipped hours and non-hour DST. */
    fun hours(intervals: Iterable<ReadingInterval>, from: Long, until: Long, zone: ZoneId): Map<Int, Long> {
        val result = sortedMapOf<Int, Long>()
        for ((start, end) in ReadingTimeAnalytics.merged(intervals, from, until)) {
            var cursor = start
            while (cursor < end) {
                val instant = Instant.ofEpochMilli(cursor)
                val local = instant.atZone(zone)
                val nextWall = local.toLocalDateTime().truncatedTo(ChronoUnit.HOURS).plusHours(1)
                val boundary = nextWall.toInstant(local.offset).toEpochMilli()
                val transition = zone.rules.nextTransition(instant)?.instant?.toEpochMilli() ?: Long.MAX_VALUE
                val next = minOf(end, boundary, transition)
                check(next > cursor) { "Hour boundary did not advance" }
                result[local.hour] = (result[local.hour] ?: 0L) + next - cursor
                cursor = next
            }
        }
        return result
    }
}
