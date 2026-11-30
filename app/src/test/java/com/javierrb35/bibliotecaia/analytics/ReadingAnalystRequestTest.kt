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
}
