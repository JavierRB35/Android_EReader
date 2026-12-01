package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.ReadingActivityEntity
import java.time.LocalDate
import java.time.ZoneId

/** Local dashboard facts. Missing observations are not evidence of zero historical reading. */
object ReadingDashboardFacts {
    data class Window(val from: LocalDate, val until: LocalDate) {
        init { require(until.isAfter(from)) }
        fun previous(): Window {
            val days = java.time.temporal.ChronoUnit.DAYS.between(from, until)
            return Window(from.minusDays(days), from)
        }
    }
    data class Facts(val totalMs: Long, val activeDays: Int, val books: Int,
        val sessions: Int, val dailyMs: Map<LocalDate, Long>, val observed: Boolean,
        val modalityMs: Map<String, Long>, val hourlyMs: Map<Int, Long> = emptyMap(),
        val advanceUnits: Long? = null, val repeatedUnits: Long? = null,
        // Duration of fully selected, non-overlapping events carrying traversal evidence.
        val advanceRateSampleMs: Long? = null)

    fun calculate(events: List<ReadingActivityEntity>, window: Window, zone: ZoneId,
        bookHashes: Set<String>? = null, modalities: Set<String> = setOf("VISUAL_ESTIMATED", "LISTENING", "MANUAL")): Facts {
        val from = window.from.atStartOfDay(zone).toInstant().toEpochMilli()
        val until = window.until.atStartOfDay(zone).toInstant().toEpochMilli()
        val selected = events.filter { it.startMs < until && it.endMs > from &&
            (bookHashes == null || it.bookHash in bookHashes) && it.modality in modalities }
        val intervals = selected.map { it.interval() }
        val daily = ReadingTimeAnalytics.byDay(intervals, from, until, zone)
        return Facts(ReadingTimeAnalytics.totalMs(intervals, from, until), daily.size,
            selected.map { it.bookHash }.distinct().size, selected.map { it.sessionId }.distinct().size,
            daily, selected.isNotEmpty(), selected.groupBy { it.modality }.mapValues { (_, rows) ->
                ReadingTimeAnalytics.totalMs(rows.map { it.interval() }, from, until)
            }, ReadingPatterns.hours(intervals, from, until, zone))
    }
}
