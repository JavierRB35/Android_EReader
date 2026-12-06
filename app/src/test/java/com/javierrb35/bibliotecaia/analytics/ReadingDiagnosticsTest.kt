package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.ReadingStatus
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class ReadingDiagnosticsTest {
    @Test fun diagnosticsUseNetTimeKnownDimensionsAndExplicitCompletionOnly() {
        val day = LocalDate.of(2026, 11, 30)
        val facts = ReadingDashboardFacts.Facts(90_000, 2, 3, 3, mapOf(day to 90_000L),
            true, emptyMap(), advanceUnits = 200, repeatedUnits = 50, advanceRateSampleMs = 20_000)
        val portfolio = ReadingInsights.Portfolio(5, mapOf(ReadingStatus.FINISHED to 2), 3, 2, 0, 1, 1)
        val insights = ReadingInsights.Result(
            listOf(ReadingInsights.Dimension("Autor", 2, 90_000), ReadingInsights.Dimension("Sin clasificar", 1, 5000),
                ReadingInsights.Dimension("Otro", 1, null)),
            listOf(ReadingInsights.Dimension("Historia", 3, 90_000)), emptyList(),
            listOf(ReadingInsights.DiaryDay(day, 90_000, 3, 2)), portfolio, emptyList())
        val rows = ReadingDiagnostics.metrics(facts, insights).associateBy { it.label }
        assertEquals(45_000L, rows.getValue("Intensidad: tiempo neto por día registrado").value)
        assertEquals(30_000L, rows.getValue("Tiempo neto por sesión registrada").value)
        assertEquals(36_000L, rows.getValue(ReadingDiagnostics.RATE).value)
        assertEquals(1L, rows.getValue("Autores conocidos con actividad").value)
        assertEquals(1L, rows.getValue("Categorías conocidas con actividad").value)
        assertEquals(2L, rows.getValue("Anotaciones conservadas creadas en el filtro").value)
        assertEquals(1L, rows.getValue(ReadingDiagnostics.DATED_COMPLETION).value)
        val withoutSample = ReadingDiagnostics.metrics(facts.copy(advanceRateSampleMs = null), insights)
        assertNull(withoutSample.single { it.label == ReadingDiagnostics.RATE }.value)
        val noActivity = ReadingDiagnostics.metrics(ReadingDashboardFacts.Facts(0, 0, 0, 0, emptyMap(), false, emptyMap()),
            insights.copy(diary = emptyList()))
        assertNull(noActivity.single { it.label == "Intensidad: tiempo neto por día registrado" }.value)
        assertNull(noActivity.single { it.label == "Autores conocidos con actividad" }.value)
        assertEquals(0L, noActivity.single { it.label == "Anotaciones conservadas creadas en el filtro" }.value)
        assertEquals(2L, noActivity.single { it.label == "Obras marcadas Leído en el catálogo actual" }.value)
    }
}
