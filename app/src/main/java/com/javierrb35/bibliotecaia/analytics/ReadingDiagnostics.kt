package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.ReadingStatus
import kotlin.math.roundToLong

/** Shared, local diagnostics for the dashboard and reports. All observations
 * remain scoped to the same selection; no inferred words, comprehension or
 * historical completion events. A null metric is explicitly unavailable. */
internal object ReadingDiagnostics {
    const val RATE = "Ritmo de cobertura neta estimado"
    const val DATED_COMPLETION = "Marcas Leído vigentes fechadas en el período"
    data class Metric(val label: String, val value: Long?, val unit: String, val note: String)

    fun metrics(facts: ReadingDashboardFacts.Facts, insights: ReadingInsights.Result): List<Metric> {
        val p = insights.portfolio
        val dayCount = facts.activeDays.takeIf { facts.observed && it > 0 }
        val sessions = facts.sessions.takeIf { facts.observed && it > 0 }
        val sample = facts.advanceRateSampleMs?.takeIf { it > 0L }
        val rate = if (sample != null && facts.advanceUnits != null)
            (facts.advanceUnits.toDouble() * 3_600_000.0 / sample).roundToLong() else null
        fun knownObserved(dimensions: List<ReadingInsights.Dimension>): Long? =
            if (!facts.observed) null else dimensions.count {
                it.label != "Sin clasificar" && (it.observedMs ?: 0L) > 0L
            }.toLong()
        return listOf(
            Metric("Frecuencia: sesiones en días registrados", sessions?.toLong(), "sesiones",
                dayCount?.let { "En $it días con actividad; no se presupone actividad en días sin registro." }
                    ?: "Sin actividad registrada."),
            Metric("Intensidad: tiempo neto por día registrado", dayCount?.let { facts.totalMs / it }, "ms",
                "Tiempo total de la unión de intervalos dividido por días con registro."),
            Metric("Tiempo neto por sesión registrada", sessions?.let { facts.totalMs / it }, "ms",
                "Cociente de tiempo total no duplicado y sesiones distintas; no es la duración media de sesiones solapadas."),
            Metric(RATE, rate, "unidades UTF-16/h",
                "Cobertura única estimada por hora de observación de rangos completos y no simultáneos. No es velocidad de lectura, palabras/hora ni comprensión."),
            Metric("Muestra temporal del ritmo", sample, "ms",
                "Solo eventos con evidencia espacial; si una observación se recorta o solapa, el ritmo queda desconocido."),
            Metric("Autores conocidos con actividad", knownObserved(insights.authors), "autores",
                "Etiquetas de autor del catálogo actual; sin clasificar no se atribuye a un autor."),
            Metric("Categorías conocidas con actividad", knownObserved(insights.categories), "categorías",
                "Categorías del catálogo actual; no se suman sus tiempos solapados."),
            Metric("Anotaciones conservadas creadas en el filtro", insights.diary.sumOf { it.annotations.toLong() }, "anotaciones",
                "Cuenta registros no eliminados por fecha de creación; no mide tiempo de anotación."),
            Metric("Obras marcadas Leído en el catálogo actual", (p.statuses[ReadingStatus.FINISHED] ?: 0).toLong(),
                "obras", "Estado actual de ${p.total} obras del filtro, independiente del tiempo registrado."),
            Metric(DATED_COMPLETION, p.finishedMarkedInWindow?.toLong(), "obras",
                "Última marca de estado Leído vigente con fecha explícita en el filtro; no es el historial completo de finalizaciones."),
            Metric("Marcas Leído sin fecha conocida", p.finishedWithoutTimestamp?.toLong(), "obras",
                "Las marcas antiguas sin fecha no se asignan a ningún período.")
        )
    }
}
