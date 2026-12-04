package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.ReadingActivityEntity
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** Dashboard uses observed events, never inferred historical zeros. All dates are local, half-open. */
object ReadingDashboardView {
    /** Use two equal-width filter columns only where the viewport allows them. */
    fun controlColumns(widthDp: Int): Int = if (widthDp >= 600) 2 else 1

    enum class Period(val title: String) {
        DAY("Hoy"), WEEK("7 días"), MONTH("Mes"), QUARTER("Trimestre"),
        HALF("Semestre"), YEAR("Año"), HISTORY("Histórico"), CUSTOM("Personalizado")
    }
    enum class Mode(val title: String, val values: Set<String>) {
        READING("Lectura y escucha", setOf("VISUAL_ESTIMATED", "LISTENING", "MANUAL")),
        VISUAL("Lectura estimada", setOf("VISUAL_ESTIMATED")),
        LISTENING("Escucha", setOf("LISTENING")),
        MANUAL("Registro manual", setOf("MANUAL")),
        ANNOTATION("Anotación", setOf("ANNOTATION")),
        NAVIGATION("Navegación", setOf("NAVIGATION")),
        AI("Consulta IA", setOf("AI"))
    }
    data class Scope(val window: ReadingDashboardFacts.Window, val book: String?, val mode: Mode,
                     val dimensions: ReadingDimensions = ReadingDimensions())
    data class Bucket(val from: LocalDate, val until: LocalDate, val observedMs: Long?)

    fun window(period: Period, today: LocalDate, earliest: Long?, zone: ZoneId): ReadingDashboardFacts.Window {
        val until = today.plusDays(1)
        val from = when (period) {
            Period.DAY -> today
            Period.WEEK -> today.minusDays(6)
            Period.MONTH -> today.withDayOfMonth(1)
            Period.QUARTER -> today.withMonth((today.monthValue - 1) / 3 * 3 + 1).withDayOfMonth(1)
            Period.HALF -> today.withMonth(if (today.monthValue <= 6) 1 else 7).withDayOfMonth(1)
            Period.YEAR -> today.withDayOfYear(1)
            Period.HISTORY -> earliest?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
                ?.coerceAtMost(today) ?: today
            Period.CUSTOM -> error("Custom dates required")
        }
        return ReadingDashboardFacts.Window(from, until)
    }

    fun select(events: List<ReadingActivityEntity>, scope: Scope, zone: ZoneId): List<ReadingActivityEntity> {
        val from = scope.window.from.atStartOfDay(zone).toInstant().toEpochMilli()
        val until = scope.window.until.atStartOfDay(zone).toInstant().toEpochMilli()
        return ReadingHourFilter.clip(events, from.coerceAtLeast(0), until, zone, scope.dimensions.hours).filter { it.startMs < until && it.endMs > from &&
            (scope.book == null || it.bookHash == scope.book) && it.modality in scope.mode.values }
    }

    /** At most 40 equal-day groups; no missing day is fabricated as a measured zero. */
    fun buckets(window: ReadingDashboardFacts.Window, facts: ReadingDashboardFacts.Facts): List<Bucket> {
        val days = ChronoUnit.DAYS.between(window.from, window.until)
        val step = ((days + 39) / 40).coerceAtLeast(1)
        val sums = facts.dailyMs.entries.groupingBy { ChronoUnit.DAYS.between(window.from, it.key) / step }
            .fold(0L) { sum, entry -> sum + entry.value }
        return generateSequence(window.from) { it.plusDays(step).takeIf { next -> next < window.until } }
            .map { from ->
                val index = ChronoUnit.DAYS.between(window.from, from) / step
                Bucket(from, from.plusDays(step).coerceAtMost(window.until), sums[index])
            }.toList()
    }
}
