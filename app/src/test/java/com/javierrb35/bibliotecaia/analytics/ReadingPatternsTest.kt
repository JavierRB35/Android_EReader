package com.javierrb35.bibliotecaia.analytics

import org.junit.Assert.*
import org.junit.Test
import java.time.*

class ReadingPatternsTest {
    @Test fun gapsAreNotZerosAndOnlyConsecutiveRecordedDaysCount() {
        val start = LocalDate.of(2026, 11, 1)
        val window = ReadingDashboardFacts.Window(start, start.plusDays(10))
        val p = ReadingPatterns.calculate(mapOf(start to 100L, start.plusDays(1) to 300L,
            start.plusDays(5) to 500L, start.plusDays(6) to 0L), window)
        assertEquals(10L, p.daysInWindow)
        assertEquals(300L, p.averageActiveDayMs)
        assertEquals(2, p.longestRecordedStreak)
        assertEquals(1, p.recent7.observedDays)
        assertEquals(500L, p.recent7.averageMs)
        assertNull(p.weekdays.getValue(3).averageMs)
        assertEquals(900L, p.months.getValue(11).totalMs)
    }
    @Test fun repeatedHourDoesNotLoseOrDoubleCountRealTime() {
        val zone = ZoneId.of("Europe/Madrid")
        val start = Instant.parse("2026-10-25T00:00:00Z").toEpochMilli()
        val end = start + 3 * 3600000L
        val row = ReadingInterval("a","book","a",start,end)
        val p = ReadingPatterns.hours(listOf(row, row.copy(id = "b", deviceKey = "b")), start, end, zone)
        assertEquals(7200000L, p[2])
        assertEquals(3600000L, p[3])
        assertEquals(end-start, p.values.sum())
    }
    @Test fun halfHourOffsetTransitionPreservesEveryMillisecond() {
        val zone = ZoneId.of("Australia/Lord_Howe")
        val start = Instant.parse("2026-04-04T14:00:00Z").toEpochMilli()
        val end = start + 3 * 3600000L
        val p = ReadingPatterns.hours(listOf(ReadingInterval("a","book","d",start,end)),start,end,zone)
        assertEquals(end-start, p.values.sum())
        assertEquals(5400000L, p[1])
    }
}
