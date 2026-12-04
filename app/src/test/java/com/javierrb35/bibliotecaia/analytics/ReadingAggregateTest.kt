package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.*
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class ReadingAggregateTest {
    private val day = LocalDate.of(2026, 10, 25)
    private val zone = ZoneId.of("Europe/Madrid")
    private val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
    private fun doc(id: String, language: String?) = CatalogSearchDocument(
        BookEntity(id, "Obra " + id, "Autor", BookFormat.EPUB, "book.epub", "", id.repeat(64), 1, 1),
        "Historia", "Tema", null, null, null,
        ReadingBibliographicProfile(id.repeat(64), language.orEmpty()).encode())
    private fun event(id: String, offset: Long, duration: Long, hash: String = "a", mode: String = "VISUAL_ESTIMATED") =
        ReadingActivityEntity(id, "session-" + id, hash.repeat(64), "device", start + offset,
            start + offset + duration, zone.id, mode)

    @Test fun streamingSummaryMatchesReferenceWithOverlapsFiltersNotesAndPreviousWindow() {
        val docs = listOf(doc("a", "Español"), doc("b", "Español"), doc("c", null))
        val rows = listOf(event("prior", -86_400_000, 10_000),
            event("long", 0, 5 * 3_600_000), event("overlap", 3_600_000, 10_000, "b"),
            event("listening", 7_200_000, 9_000, "b", "LISTENING"),
            event("unknown", 4 * 3_600_000, 10_000, "d"), event("navigation", 7_200_000, 3_000, "a", "NAVIGATION"))
        val notes = listOf(AnnotationEntity("note", "a", null, "", "Private", "NOTE", 0, start + 7_200_000, start + 7_200_000),
            AnnotationEntity("global", null, null, "", "Private", "NOTE", 0, start + 1000, start + 1000))
        val window = ReadingDashboardFacts.Window(day, day.plusDays(1))
        for (dimensions in listOf(ReadingDimensions(), ReadingDimensions(hours = setOf(2)),
            ReadingDimensions(language = "Español", hours = setOf(2, 4)))) {
            val scope = ReadingDashboardView.Scope(window, null, ReadingDashboardView.Mode.READING, dimensions)
            val aggregate = ReadingAggregate(docs, scope, zone, window.previous())
            rows.sortedWith(compareBy({ it.startMs }, { it.id })).forEach(aggregate::add)
            notes.forEach { aggregate.addNote(it.bookId, it.createdAt) }
            val hashes = dimensions.hashes(docs, null)
            val selected = ReadingHourFilter.clip(rows.filter { hashes == null || it.bookHash in hashes },
                window.previous().from.atStartOfDay(zone).toInstant().toEpochMilli(),
                window.until.atStartOfDay(zone).toInstant().toEpochMilli(), zone, dimensions.hours)
            val expected = ReadingDashboardFacts.calculate(selected, window, zone, hashes, scope.mode.values)
            val prior = ReadingDashboardFacts.calculate(selected, window.previous(), zone, hashes, scope.mode.values)
            val actual = aggregate.finish(expected.sessions, prior.sessions)
            assertEquals(expected, actual.current)
            assertEquals(prior, actual.previous)
            assertEquals(ReadingInsights.calculate(docs, rows, notes, scope, zone), actual.insights)
        }
    }

    @Test fun quarterMillionDisjointEventsAreConsumedWithoutRetainingTheHistory() {
        val window = ReadingDashboardFacts.Window(day, day.plusDays(4))
        val aggregate = ReadingAggregate(emptyList(),
            ReadingDashboardView.Scope(window, null, ReadingDashboardView.Mode.READING), zone, null)
        val count = 250_003
        val started = System.nanoTime()
        repeat(count) { i -> aggregate.add(event(i.toString(), i * 1000L, 1)) }
        val result = aggregate.finish(count)
        println("ReadingAggregate generated=" + count + " elapsedMs=" + (System.nanoTime() - started) / 1_000_000 + " outputDays=" + result.current.dailyMs.size)
        assertEquals(count.toLong(), result.current.totalMs)
        assertEquals(count, result.current.sessions)
        assertEquals(1, result.byBook.size)
        assertEquals(count.toLong(), result.byBook.single().second)
        assertTrue(result.current.dailyMs.size <= 4)
        assertEquals(1, result.insights.portfolio.historyWithoutCatalogue)
    }

    @Test fun skippedAndHalfHourTransitionsMatchReference() {
        for ((date, zoneName, hour) in listOf(Triple("2026-03-29", "Europe/Madrid", 2),
            Triple("2026-04-05", "Australia/Lord_Howe", 1))) {
            val z = ZoneId.of(zoneName)
            val d = LocalDate.parse(date)
            val from = d.atStartOfDay(z).toInstant().toEpochMilli()
            val until = d.plusDays(1).atStartOfDay(z).toInstant().toEpochMilli()
            val scope = ReadingDashboardView.Scope(ReadingDashboardFacts.Window(d, d.plusDays(1)),
                null, ReadingDashboardView.Mode.READING, ReadingDimensions(hours = setOf(hour)))
            val row = event("day", 0, 1).copy(startMs = from, endMs = until, zoneId = zoneName)
            val aggregate = ReadingAggregate(emptyList(), scope, z, null)
            aggregate.add(row)
            val expected = ReadingDashboardFacts.calculate(ReadingDashboardView.select(listOf(row), scope, z), scope.window, z)
            assertEquals(expected, aggregate.finish(expected.sessions).current)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun unorderedInputIsRejectedInsteadOfSilentlyLosingTime() {
        val scope = ReadingDashboardView.Scope(ReadingDashboardFacts.Window(day, day.plusDays(1)), null, ReadingDashboardView.Mode.READING)
        val aggregate = ReadingAggregate(emptyList(), scope, zone, null)
        aggregate.add(event("later", 1000, 1))
        aggregate.add(event("earlier", 0, 1))
    }
}
