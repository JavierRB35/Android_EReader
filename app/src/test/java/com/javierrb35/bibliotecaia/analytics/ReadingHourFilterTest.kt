package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.ReadingActivityEntity
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class ReadingHourFilterTest {
    private fun event(from: Long, until: Long) = ReadingActivityEntity(
        "raw", "session", "a".repeat(64), "device", from, until, "UTC", "VISUAL_ESTIMATED")
    private fun checkDay(date: String, zoneName: String, hour: Int, expectedMs: Long) {
        val zone = ZoneId.of(zoneName)
        val day = LocalDate.parse(date)
        val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val raw = event(start, end)
        val selected = ReadingHourFilter.clip(listOf(raw), start, end, zone, setOf(hour))
        assertEquals(expectedMs, selected.sumOf { it.endMs - it.startMs })
        assertEquals(start, raw.startMs)
        assertEquals(end, raw.endMs)
        assertEquals(selected, ReadingHourFilter.clip(selected, start, end, zone, setOf(hour)))
        val facts = ReadingDashboardFacts.calculate(selected, ReadingDashboardFacts.Window(day, day.plusDays(1)), zone)
        assertEquals(expectedMs, facts.totalMs)
        assertEquals(if (expectedMs > 0) 1 else 0, facts.sessions)
    }

    @Test fun repeatedSkippedAndHalfHourTransitionsPreserveActualElapsedTime() {
        checkDay("2026-10-25", "Europe/Madrid", 2, 7_200_000)
        checkDay("2026-03-29", "Europe/Madrid", 2, 0)
        checkDay("2026-04-05", "Australia/Lord_Howe", 1, 5_400_000)
    }

    @Test fun originalExportMembershipUsesTheSelectedPeriodAndNeverClipsEvidence() {
        val zone = ZoneId.of("UTC")
        val day = LocalDate.of(2026, 11, 30)
        val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val raw = event(start + 23 * 3_600_000, start + 25 * 3_600_000)
        assertFalse(ReadingHourFilter.intersects(raw, start, start + 24 * 3_600_000, zone, setOf(0)))
        assertTrue(ReadingHourFilter.intersects(raw, start + 24 * 3_600_000, start + 48 * 3_600_000, zone, setOf(0)))
        assertEquals(2 * 3_600_000L, raw.endMs - raw.startMs)
    }

    @Test fun clockFilterDoesNotDiscardHistoricalWorksWithoutCatalogueAndPersists() {
        val dims = ReadingDimensions(hours = setOf(0, 1, 23))
        assertNull(dims.hashes(emptyList(), null))
        assertFalse(dims.catalogueActive)
        assertTrue(dims.active)
        assertEquals(dims, ReadingDimensions.decode(dims.encode()))
        assertEquals(emptySet<Int>(), ReadingDimensions.decode("{}").hours)
        assertTrue(dims.labels().any { it.startsWith("Horas locales:") })
    }

    @Test fun dashboardAndHourProfileUseTheSameFilteredIntervals() {
        val zone = ZoneId.of("UTC")
        val day = LocalDate.of(2026, 11, 30)
        val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val raw = event(start, start + 4 * 3_600_000)
        val scope = ReadingDashboardView.Scope(ReadingDashboardFacts.Window(day, day.plusDays(1)),
            null, ReadingDashboardView.Mode.READING, ReadingDimensions(hours = setOf(1, 3)))
        val selected = ReadingDashboardView.select(listOf(raw), scope, zone)
        val facts = ReadingDashboardFacts.calculate(selected, scope.window, zone)
        assertEquals(7_200_000L, facts.totalMs)
        assertEquals(mapOf(1 to 3_600_000L, 3 to 3_600_000L), facts.hourlyMs)
        assertEquals(1, facts.sessions)
        assertEquals(4 * 3_600_000L, raw.endMs - raw.startMs)
    }
}
