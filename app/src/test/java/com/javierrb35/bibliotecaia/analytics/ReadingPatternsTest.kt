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
    @Test fun rollingWindowsExcludeMissingAndOutsideFilterWithoutLookAhead() {
        val from = LocalDate.of(2026, 1, 1)
        val window = ReadingDashboardFacts.Window(from, from.plusDays(100))
        val daily = mapOf(from.minusDays(1) to 99_000L, from to 100L,
            from.plusDays(3) to 300L, from.plusDays(6) to 500L,
            from.plusDays(25) to 900L, from.plusDays(90) to 1800L)
        val result = ReadingPatterns.rolling(daily, window, listOf(from, from.plusDays(6),
            from.plusDays(29), from.plusDays(99)))
        val first = result.first()
        assertEquals(1, first.calendarDays)
        assertEquals(1, first.observedDays)
        assertEquals(100L, first.averageMs)
        val week = result.single { it.through == from.plusDays(6) && it.requestedDays == 7 }
        assertEquals(7, week.calendarDays)
        assertEquals(3, week.observedDays)
        assertEquals(300L, week.averageMs)
        val month = result.single { it.through == from.plusDays(29) && it.requestedDays == 30 }
        assertEquals(4, month.observedDays)
        assertEquals(450L, month.averageMs)
        val empty = result.single { it.through == from.plusDays(99) && it.requestedDays == 7 }
        assertEquals(0, empty.observedDays)
        assertNull(empty.averageMs)
        val quarter = result.single { it.through == from.plusDays(99) && it.requestedDays == 90 }
        assertEquals(2, quarter.observedDays)
        assertEquals(1350L, quarter.averageMs)
    }

    @Test fun seasonalMonthProfileKeepsCoverageAcrossYearsAndExcludesUnobservedMonths() {
        val start = LocalDate.of(2025, 1, 1)
        val end = LocalDate.of(2027, 1, 1)
        val days = mapOf(
            start.minusDays(1) to 9999L,
            start to 100L,
            start.plusDays(1) to 300L,
            LocalDate.of(2026, 1, 3) to 500L,
            LocalDate.of(2025, 7, 1) to 200L,
            LocalDate.of(2026, 7, 1) to 0L,
            end to 9999L
        )
        val profile = ReadingPatterns.calculate(days, ReadingDashboardFacts.Window(start, end))
        assertEquals(setOf(1, 7), profile.months.keys)
        assertEquals(ReadingPatterns.Month(900L, 3), profile.months[1])
        assertEquals(ReadingPatterns.Month(200L, 1), profile.months[7])
        assertFalse(profile.months.containsKey(2))
        assertEquals(275L, profile.averageActiveDayMs)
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
