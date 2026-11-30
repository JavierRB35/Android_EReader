package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.ReadingActivityEntity
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ReadingDashboardViewTest {
    private val zone = ZoneId.of("Europe/Madrid")
    private val today = LocalDate.of(2026, 10, 25)
    private val start = today.atStartOfDay(zone).toInstant().toEpochMilli()
    @Test fun periodsAndEquivalentWindowsUseCalendarDays() {
        val quarter = ReadingDashboardView.window(ReadingDashboardView.Period.QUARTER, today, null, zone)
        assertEquals(LocalDate.of(2026, 10, 1), quarter.from)
        assertEquals(today.plusDays(1), quarter.until)
        assertEquals(quarter.from, quarter.previous().until)
        assertEquals(java.time.temporal.ChronoUnit.DAYS.between(quarter.from, quarter.until),
            java.time.temporal.ChronoUnit.DAYS.between(quarter.previous().from, quarter.previous().until))
        assertEquals(today.minusDays(6), ReadingDashboardView.window(ReadingDashboardView.Period.WEEK, today, null, zone).from)
    }
    @Test fun crossedFiltersAndExportScopeDoNotIncludeUnselectedRows() {
        fun event(id: String, book: String, mode: String, offset: Long) =
            ReadingActivityEntity(id, id, book.repeat(64), id, start + offset, start + offset + 2000, zone.id, mode)
        val selected = event("yes", "a", "LISTENING", -1000)
        val rows = listOf(selected, event("book", "b", "LISTENING", 0),
            event("mode", "a", "VISUAL_ESTIMATED", 0), event("date", "a", "LISTENING", -4000))
        val window = ReadingDashboardView.window(ReadingDashboardView.Period.DAY, today, null, zone)
        val scope = ReadingDashboardView.Scope(window, "a".repeat(64), ReadingDashboardView.Mode.LISTENING)
        assertEquals(listOf(selected), ReadingDashboardView.select(rows, scope, zone))
        val facts = ReadingDashboardFacts.calculate(rows, window, zone, setOf("a".repeat(64)), scope.mode.values)
        assertEquals(1000L, facts.totalMs)
        assertEquals(1000L, ReadingDashboardView.buckets(window, facts).single().observedMs)
    }
    @Test fun longWindowIsBoundedAndMissingCoverageIsNotZero() {
        val window = ReadingDashboardFacts.Window(today.minusDays(365), today.plusDays(1))
        val facts = ReadingDashboardFacts.Facts(2000, 1, 1, 1, mapOf(today to 2000L), true, emptyMap())
        val buckets = ReadingDashboardView.buckets(window, facts)
        assertTrue(buckets.size <= 40)
        assertEquals(window.from, buckets.first().from)
        assertEquals(window.until, buckets.last().until)
        assertEquals(2000L, buckets.sumOf { it.observedMs ?: 0L })
        assertTrue(buckets.first().observedMs == null)
    }
}
