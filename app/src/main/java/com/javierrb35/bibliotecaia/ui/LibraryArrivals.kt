package com.javierrb35.bibliotecaia.ui

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/**
 * Weekly register of the books another device (the updater service, another
 * Android) added to the library. Pure grouping and wording; the data comes
 * from `PcCatalogue.arrivals` and Room.
 */
object LibraryArrivals {
    /** [at]: when this device first saw the book, epoch millis. [device]: who added it. */
    data class Item(val bookId: String, val title: String, val authors: String?, val at: Long, val device: String)

    /** One week, Monday to Sunday; [start] is its Monday. */
    data class Week(val start: LocalDate, val items: List<Item>)

    private val months = listOf("enero", "febrero", "marzo", "abril", "mayo", "junio", "julio", "agosto",
        "septiembre", "octubre", "noviembre", "diciembre")

    /** Newest week first; inside a week, newest first and then by title. Weeks without books are not listed. */
    fun weeks(items: List<Item>, zone: ZoneId): List<Week> =
        items.groupBy { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) }
            .map { (start, books) -> Week(start, books.sortedWith(compareByDescending<Item> { it.at }.thenBy { it.title.lowercase() })) }
            .sortedByDescending { it.start }

    /** «Semana del 14 al 20 de diciembre de 2026»; both months (and years) are named when the week crosses them. */
    fun label(start: LocalDate): String {
        val end = start.plusDays(6)
        fun month(date: LocalDate) = months[date.monthValue - 1]
        val from = when {
            start.year != end.year -> "${start.dayOfMonth} de ${month(start)} de ${start.year}"
            start.month != end.month -> "${start.dayOfMonth} de ${month(start)}"
            else -> start.dayOfMonth.toString()
        }
        return "Semana del $from al ${end.dayOfMonth} de ${month(end)} de ${end.year}"
    }

    fun count(books: Int): String = if (books == 1) "1 libro" else "$books libros"

    /** Short, stable name of who added a book: the first five characters of its device id. */
    fun origin(device: String): String = device.take(5)

    fun origins(items: List<Item>): List<String> = items.map { origin(it.device) }.distinct().sorted()

    /** Second line of a book: author and, only when more than one device adds books, who added it. */
    fun detail(item: Item, severalOrigins: Boolean): String =
        listOfNotNull(item.authors?.trim()?.takeIf { it.isNotEmpty() },
            if (severalOrigins) "origen ${origin(item.device)}" else null).joinToString(" · ")

    fun summary(items: List<Item>): String {
        val origins = origins(items)
        return when {
            items.isEmpty() -> "Todavía no hay libros añadidos por el servicio. Aparecerán aquí, semana a semana, " +
                "cuando la app lea su catálogo (se hace sola al abrir la biblioteca, o desde Ajustes → " +
                "«Actualizar catálogo de la biblioteca»)."
            origins.size == 1 -> "Añadidos por el servicio (origen ${origins[0]}): ${count(items.size)}. " +
                "La fecha es la del día en que esta app los vio por primera vez."
            else -> "Añadidos desde ${origins.size} orígenes (${origins.joinToString(", ")}): ${count(items.size)}. " +
                "La fecha es la del día en que esta app los vio por primera vez."
        }
    }

    /** The whole register as plain text, to copy or share. */
    fun text(weeks: List<Week>): String {
        val several = origins(weeks.flatMap { it.items }).size > 1
        return buildString {
            append("Libros añadidos a la biblioteca por semana\n")
            for (week in weeks) {
                append('\n').append(label(week.start)).append(" · ").append(count(week.items.size)).append('\n')
                for (item in week.items) {
                    append("- ").append(item.title)
                    detail(item, several).takeIf { it.isNotEmpty() }?.let { append(" — ").append(it) }
                    append('\n')
                }
            }
        }
    }
}
