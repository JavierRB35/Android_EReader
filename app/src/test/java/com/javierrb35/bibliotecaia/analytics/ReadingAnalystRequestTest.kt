package com.javierrb35.bibliotecaia.analytics

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class ReadingAnalystRequestTest {
    @Test fun contextIsBoundedAndAbsenceIsNotInactivity() {
        val day = LocalDate.of(2026, 11, 30)
        val scope = ReadingDashboardView.Scope(ReadingDashboardFacts.Window(day, day.plusDays(1)), "a".repeat(64),
            ReadingDashboardView.Mode.READING)
        val facts = ReadingDashboardFacts.Facts(0, 0, 0, 0, emptyMap(), false, emptyMap())
        val portfolio = ReadingInsights.Portfolio(1, emptyMap(), 0, 1, 0)
        val request = ReadingAnalystRequest.build(scope, facts, null, portfolio,
            emptyList(), (1..30).map { "Libro $it" })
        assertEquals(16, request.fragments.size)
        assertTrue(request.fragments.any { it.contains("No equivale a no haber leído") })
        assertFalse(request.fragments.joinToString().contains("a".repeat(64)))
        assertFalse(request.fragments.joinToString().contains("Libro 13"))
        assertTrue(ReadingAnalystRequest.referencesInRange("Hecho [1], otro [16].", request))
        assertFalse(ReadingAnalystRequest.referencesInRange("Hecho [17].", request))
        assertFalse(ReadingAnalystRequest.referencesInRange("Sin evidencia.", request))
    }

    @Test fun boundedFactsDoNotExposeIdsAndRejectOutOfRangeReferences() {
        val day = LocalDate.of(2026, 12, 1)
        val scope = ReadingDashboardView.Scope(ReadingDashboardFacts.Window(day, day.plusDays(1)),
            "f".repeat(64), ReadingDashboardView.Mode.READING)
        val facts = ReadingDashboardFacts.Facts(60000, 1, 1, 1, mapOf(day to 60000L), true, emptyMap())
        val portfolio = ReadingInsights.Portfolio(1, emptyMap(), 1, 0, 0)
        val request = ReadingAnalystRequest.build(scope, facts, null, portfolio,
            listOf("Libro observado" to 60000L), listOf("Candidata propia", "Candidata propia"))
        assertEquals(6, request.fragments.size)
        assertFalse(request.fragments.joinToString().contains("f".repeat(64)))
        assertEquals(1, request.fragments.count { it.contains("Candidata propia") })
        assertTrue(ReadingAnalystRequest.referencesInRange("Actividad [2]; propuesta [6].", request))
        assertFalse(ReadingAnalystRequest.referencesInRange("Actividad [2]; propuesta [0].", request))
        assertFalse(ReadingAnalystRequest.referencesInRange("Actividad [2]; propuesta [7].", request))
        assertFalse(ReadingAnalystRequest.referencesInRange("Actividad [999999999999999999999].", request))
    }
}
