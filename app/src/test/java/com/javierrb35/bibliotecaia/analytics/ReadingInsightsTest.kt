package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ReadingInsightsTest {
    private val zone = ZoneId.of("UTC")
    private val day = LocalDate.of(2026, 11, 30)
    private val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
    private fun doc(id: String, category: String?) = CatalogSearchDocument(
        BookEntity(id, "Libro " + id, "Autor", BookFormat.EPUB, "book.epub", "", id.repeat(64), 1, 1),
        category, "Tema", null, null, null)
    private fun event(id: String, hash: String, offset: Long = 0) =
        ReadingActivityEntity(id, id, hash.repeat(64), "device", start + offset, start + offset + 2000, "UTC", "VISUAL_ESTIMATED")
    @Test fun mapUsesActualMetadataAndUnionsOverlappingBooks() {
        val rows = listOf(event("1", "a"), event("2", "b", 1000), event("3", "c"))
        val scope = ReadingDashboardView.Scope(ReadingDashboardFacts.Window(day, day.plusDays(1)), null, ReadingDashboardView.Mode.READING)
        val result = ReadingInsights.calculate(listOf(doc("a", "Historia"), doc("b", "Historia"), doc("d", null)), rows, emptyList(), scope, zone)
        assertEquals(3000L, result.categories.first { it.label == "Historia" }.observedMs)
        assertNull(result.categories.first { it.label == "Sin clasificar" }.observedMs)
        assertEquals(2, result.portfolio.observedBooks)
        assertEquals(1, result.portfolio.noActivityRecord)
        assertEquals(1, result.portfolio.historyWithoutCatalogue)
        assertEquals(3000L, result.diary.single().observedMs)
        assertEquals(3, result.diary.single().books)
        assertEquals(listOf("Libro a", "Libro b"), result.relations.first { it.label == "Categoría: Historia" }.titles)
        assertEquals(listOf("Libro a", "Libro b", "Libro d"), result.relations.first { it.label == "Etiqueta: Tema" }.titles)
    }
    @Test fun diaryDoesNotInventDatesAndFiltersByBook() {
        val scope = ReadingDashboardView.Scope(ReadingDashboardFacts.Window(day.minusDays(2), day.plusDays(1)), "a".repeat(64), ReadingDashboardView.Mode.READING)
        val note = AnnotationEntity("n", "a", null, "", "Nota", "NOTE", 0, start, start)
        val result = ReadingInsights.calculate(listOf(doc("a", "Historia"), doc("b", "Arte")), listOf(event("1", "b")), listOf(note), scope, zone)
        assertEquals(1, result.portfolio.total)
        assertEquals(0, result.portfolio.observedBooks)
        assertEquals(listOf(ReadingInsights.DiaryDay(day, 0, 0, 1)), result.diary)
    }

    @Test fun languageAndEraUseDeclaredMetadataAndDoNotCountOverlappingTimeTwice() {
        val a = com.javierrb35.bibliotecaia.data.ReadingBibliographicProfile("a".repeat(64), "Español", "Siglo XIX")
        val b = a.copy(bookHash = "b".repeat(64))
        val docs = listOf(doc("a", null).copy(readingProfile = a.encode()),
            doc("b", null).copy(readingProfile = b.encode()), doc("c", null))
        val scope = ReadingDashboardView.Scope(ReadingDashboardFacts.Window(day, day.plusDays(1)),
            null, ReadingDashboardView.Mode.READING)
        val result = ReadingInsights.calculate(docs, listOf(event("a", "a"), event("b", "b", 1000)),
            emptyList(), scope, zone)
        assertEquals(3000L, result.languages.single { it.label == "Español" }.observedMs)
        assertEquals(2, result.eras.single { it.label == "Siglo XIX" }.books)
        assertNull(result.languages.single { it.label == "Sin clasificar" }.observedMs)
    }
}
