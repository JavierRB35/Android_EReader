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

    @Test fun completionUsesOnlyExplicitCurrentStateStampAndRespectsFilters() {
        fun finished(id: String, stamp: Long): CatalogSearchDocument {
            val d = doc(id, "Historia")
            return d.copy(book = d.book.copy(readingStatus = ReadingStatus.FINISHED,
                readingStatusUpdatedAt = stamp))
        }
        val reopened = doc("e", "Historia").let { it.copy(book = it.book.copy(
            readingStatus = ReadingStatus.READING, readingStatusUpdatedAt = start + 1000)) }
        val docs = listOf(finished("a", start + 3_600_000), finished("b", 0),
            finished("c", start - 1), finished("d", start + 7_200_000), reopened)
        val scope = ReadingDashboardView.Scope(ReadingDashboardFacts.Window(day, day.plusDays(1)),
            null, ReadingDashboardView.Mode.READING, ReadingDimensions(hours = setOf(1)))
        val insights = ReadingInsights.calculate(docs, emptyList(), emptyList(), scope, zone)
        assertEquals(4, insights.portfolio.statuses[ReadingStatus.FINISHED])
        assertEquals(1, insights.portfolio.finishedMarkedInWindow)
        assertEquals(1, insights.portfolio.finishedWithoutTimestamp)
        val aggregate = ReadingAggregate(docs, scope, zone, null).finish(0)
        assertEquals(insights.portfolio, aggregate.insights.portfolio)
        val facts = aggregate.current
        val metrics = ReadingDiagnostics.metrics(facts, insights)
        assertNull(metrics.single { it.label == ReadingDiagnostics.RATE }.value)
        assertEquals(1L, metrics.single { it.label == ReadingDiagnostics.DATED_COMPLETION }.value)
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
