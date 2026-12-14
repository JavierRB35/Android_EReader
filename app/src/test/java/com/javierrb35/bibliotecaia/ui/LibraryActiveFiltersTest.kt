package com.javierrb35.bibliotecaia.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** UX mejora 5: active filters are listed with readable labels and removed one by one. */
class LibraryActiveFiltersTest {
    @Test fun noFiltersMeansNothingToShow() {
        assertTrue(LibrarySearch.Filters().active().isEmpty())
    }

    @Test fun everyActiveFilterHasAReadableLabel() {
        val filters = LibrarySearch.Filters(category = "Novela", format = "EPUB", availability = "remote",
            favorite = true, sort = "title", decade = "1990-1999")
        assertEquals(listOf("Género: Novela", "EPUB", "Años 1990 (1990–1999)", "No descargados",
            "Solo favoritos", "Orden: Título"), filters.active().map { it.second })
        assertEquals(filters.count, filters.active().size)
    }

    @Test fun removingOneKeepsTheOthers() {
        val filters = LibrarySearch.Filters(tag = "clásico", decade = "0-1799", sort = "author")
        val withoutTag = filters.without("tag")
        assertEquals(LibrarySearch.Filters(decade = "0-1799", sort = "author"), withoutTag)
        assertEquals(listOf("Antes de 1800", "Orden: Autor"), withoutTag.active().map { it.second })
        assertEquals(LibrarySearch.Filters(tag = "clásico", decade = "0-1799"), filters.without("sort"))
    }
}
