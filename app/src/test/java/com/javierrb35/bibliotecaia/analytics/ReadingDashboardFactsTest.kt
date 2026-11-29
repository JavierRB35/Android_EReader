package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.ReadingActivityEntity
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class ReadingDashboardFactsTest {
    private val zone = ZoneId.of("Europe/Madrid")
    private val day = LocalDate.of(2026, 10, 25)
    private val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
    private val window = ReadingDashboardFacts.Window(day, day.plusDays(1))
    private fun event(id: String, offset: Long, modality: String = "VISUAL_ESTIMATED") =
        ReadingActivityEntity(id, id, "a".repeat(64), id, start + offset,
            start + offset + 2000, zone.id, modality)

    @Test fun concurrentDevicesAndModalitiesDoNotInflateTotal() {
        val a = event("a", 0)
        val b = event("b", 1000, "LISTENING")
        val facts = ReadingDashboardFacts.calculate(listOf(a, a, b, event("c", 0, "AI")), window, zone)
        assertEquals(3000L, facts.totalMs)
        assertEquals(1, facts.activeDays)
        assertEquals(2, facts.sessions)
        assertEquals(1, facts.books)
        assertEquals(2000L, facts.modalityMs.getValue("LISTENING"))
    }

    @Test fun emptyFilterAndPreviousPeriodAreExplicit() {
        val facts = ReadingDashboardFacts.calculate(listOf(event("a", 0)), window, zone, emptySet())
        assertFalse(facts.observed)
        assertEquals(0L, facts.totalMs)
        assertEquals(day.minusDays(1), window.previous().from)
        assertEquals(day, window.previous().until)
    }
}
