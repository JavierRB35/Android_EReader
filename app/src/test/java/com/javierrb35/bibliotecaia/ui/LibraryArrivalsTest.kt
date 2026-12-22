package com.javierrb35.bibliotecaia.ui

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryArrivalsTest {
    private val madrid = ZoneId.of("Europe/Madrid")
    private val service = "78f72" + "0".repeat(27)
    private val tablet = "440ab" + "0".repeat(27)

    private fun at(year: Int, month: Int, day: Int, hour: Int = 12, minute: Int = 0) =
        LocalDateTime.of(year, month, day, hour, minute).atZone(madrid).toInstant().toEpochMilli()

    private fun item(title: String, at: Long, device: String = service, authors: String? = "Autora") =
        LibraryArrivals.Item("id-$title", title, authors, at, device)

    @Test fun booksAreGroupedByWeekFromMondayToSundayNewestFirst() {
        val weeks = LibraryArrivals.weeks(listOf(
            item("Lunes", at(2026, 12, 14, 0, 0)),          // first minute of the week
            item("Domingo", at(2026, 12, 20, 23, 59)),      // last minute of the same week
            item("Siguiente", at(2026, 12, 21, 0, 0)),      // next Monday
            item("Antiguo", at(2026, 11, 3))), madrid)
        assertEquals(listOf(LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 14), LocalDate.of(2026, 11, 2)),
            weeks.map { it.start })
        assertEquals("dentro de la semana, lo más reciente primero", listOf("Domingo", "Lunes"), weeks[1].items.map { it.title })
        assertEquals("las semanas sin libros no aparecen", 3, weeks.size)
    }

    @Test fun weekLabelsNameTheMonthsAndYearsTheyCross() {
        assertEquals("Semana del 14 al 20 de diciembre de 2026", LibraryArrivals.label(LocalDate.of(2026, 12, 14)))
        assertEquals("Semana del 30 de noviembre al 6 de diciembre de 2026", LibraryArrivals.label(LocalDate.of(2026, 11, 30)))
        assertEquals("Semana del 28 de diciembre de 2026 al 3 de enero de 2027", LibraryArrivals.label(LocalDate.of(2026, 12, 28)))
        assertEquals("1 libro", LibraryArrivals.count(1))
        assertEquals("3 libros", LibraryArrivals.count(3))
    }

    @Test fun originIsShownOnlyWhenSeveralDevicesAddBooks() {
        val one = listOf(item("El novio", at(2026, 12, 15)))
        assertEquals("Autora", LibraryArrivals.detail(one[0], severalOrigins = false))
        assertTrue(LibraryArrivals.summary(one), LibraryArrivals.summary(one).contains("Añadidos por el servicio (origen 78f72): 1 libro."))
        val two = one + item("Otro", at(2026, 12, 16), tablet, authors = null)
        assertEquals("origen 440ab", LibraryArrivals.detail(two[1], severalOrigins = true))
        assertTrue(LibraryArrivals.summary(two), LibraryArrivals.summary(two).contains("2 orígenes (440ab, 78f72): 2 libros."))
        assertTrue(LibraryArrivals.summary(emptyList()).contains("Todavía no hay libros"))
    }

    @Test fun registerTextListsEveryWeekWithItsBooks() {
        val text = LibraryArrivals.text(LibraryArrivals.weeks(listOf(
            item("El novio", at(2026, 12, 15), authors = "Freida McFadden"),
            item("Sin autor", at(2026, 12, 8), authors = null)), madrid))
        assertTrue(text, text.contains("Semana del 14 al 20 de diciembre de 2026 · 1 libro\n- El novio — Freida McFadden\n"))
        assertTrue(text, text.contains("Semana del 7 al 13 de diciembre de 2026 · 1 libro\n- Sin autor\n"))
        assertFalse("un solo origen no se repite en cada línea", text.contains("origen"))
    }
}
