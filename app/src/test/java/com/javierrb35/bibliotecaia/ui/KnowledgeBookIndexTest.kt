package com.javierrb35.bibliotecaia.ui

import com.javierrb35.bibliotecaia.data.AnnotationEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeBookIndexTest {
    private fun note(id: String, book: String?, kind: String, quote: String = "") =
        AnnotationEntity(id, book, "{\"format\":\"EPUB\"}", quote,
            if (kind == "NOTE") "Texto" else "", kind, 0, 1L, 1L)

    private val entries = listOf(
        note("one", "book-A", "NOTE", "A"),
        note("two", "book-B", "HIGHLIGHT", "B"),
        note("three", "book-A", "HIGHLIGHT", "C"),
        note("idea", null, "NOTE")
    )

    @Test fun showsRealBookCountsWithoutInventingSources() {
        val choices = KnowledgeBookIndex.choices(entries, mapOf(
            "book-A" to "Obra A", "book-B" to "Obra B"))
        assertEquals(KnowledgeBookIndex.ALL, choices.first().id)
        assertEquals(4, choices.first().count)
        assertEquals(2, choices.first { it.id == "book-A" }.count)
        assertEquals(1, choices.first { it.id == KnowledgeBookIndex.INDEPENDENT }.count)
    }

    @Test fun filtersByBookWithoutChangingStoredNotes() {
        assertEquals(2, KnowledgeBookIndex.byBook(entries, "book-A").size)
        assertEquals(1, KnowledgeBookIndex.byBook(entries, KnowledgeBookIndex.INDEPENDENT).size)
        assertEquals(entries.size, KnowledgeBookIndex.byBook(entries, KnowledgeBookIndex.ALL).size)
        assertTrue(KnowledgeBookIndex.byBook(entries, "not-in-library").isEmpty())
    }

    @Test fun distinguishesBookmarksFromNotesAndFragments() {
        val bookmark = note("mark", "book-A", "BOOKMARK", "context")
        val all = entries + bookmark
        assertEquals(listOf("one"), KnowledgeBookIndex.byKind(all, "NOTE").map { it.id })
        assertEquals(listOf("mark"), KnowledgeBookIndex.byKind(all, "BOOKMARK").map { it.id })
        assertEquals(listOf("idea"), KnowledgeBookIndex.byKind(all, "IDEAS").map { it.id })
        assertEquals(listOf("one", "two", "three"), KnowledgeBookIndex.byKind(all, "QUOTE").map { it.id })
        assertEquals(all, KnowledgeBookIndex.byKind(all, "ALL"))
    }

    @Test fun searchesAuthorTitleAndQuoteTogetherWithoutChangingNotes() {
        val titles = mapOf("book-A" to "El árbol", "book-B" to "Otra obra")
        val authors = mapOf("book-A" to "Pär Lagerkvist")
        assertEquals(listOf("one"), KnowledgeBookIndex.search(entries,
            "lagerkvist arbol texto", titles, authors).map { it.id })
        assertEquals(listOf("one", "three"), KnowledgeBookIndex.search(entries,
            "PÄR", titles, authors).map { it.id })
        assertEquals(entries, KnowledgeBookIndex.search(entries, " ", titles, authors))
        assertTrue(KnowledgeBookIndex.search(entries, "inexistente", titles, authors).isEmpty())
    }

    @Test fun ordersNotesDeterministicallyWithoutChangingIdentity() {
        val records = listOf(
            entries[0].copy(createdAt = 1L, updatedAt = 9L),
            entries[1].copy(createdAt = 4L, updatedAt = 4L),
            entries[3].copy(createdAt = 2L, updatedAt = 3L))
        val titles = mapOf("book-A" to "Zeta", "book-B" to "Árbol")
        assertEquals(listOf("one", "two", "idea"),
            KnowledgeBookIndex.sorted(records, KnowledgeBookIndex.Sort.MODIFIED, titles).map { it.id })
        assertEquals(listOf("two", "idea", "one"),
            KnowledgeBookIndex.sorted(records, KnowledgeBookIndex.Sort.CREATED, titles).map { it.id })
        assertEquals(listOf("two", "one", "idea"),
            KnowledgeBookIndex.sorted(records, KnowledgeBookIndex.Sort.BOOK, titles).map { it.id })
        assertEquals("two", KnowledgeBookIndex.sorted(records,
            KnowledgeBookIndex.Sort.RELEVANCE, titles, "arbol").first().id)
        assertEquals(listOf("one", "two", "idea"), records.map { it.id })
    }

    @Test fun relevanceCountsAuthorMatchesAlongsideTitleAndBody() {
        val records = listOf(entries[0].copy(updatedAt = 1L), entries[1].copy(updatedAt = 9L))
        val titles = mapOf("book-A" to "El árbol", "book-B" to "El árbol")
        val authors = mapOf("book-A" to "Pär Lagerkvist")
        assertEquals(listOf("one", "two"), KnowledgeBookIndex.sorted(records,
            KnowledgeBookIndex.Sort.RELEVANCE, titles, "arbol PÄR", authors).map { it.id })
        assertEquals(listOf("two", "one"), KnowledgeBookIndex.sorted(records,
            KnowledgeBookIndex.Sort.RELEVANCE, titles, "arbol", authors).map { it.id })
    }

    @Test fun dateFilterUsesCalendarBoundariesAndCreationNotModification() {
        val zone = java.time.ZoneId.of("Europe/Madrid")
        val today = java.time.LocalDate.of(2026, 3, 29)
        val boundary = today.minusDays(6).atStartOfDay(zone).toInstant().toEpochMilli()
        val end = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val records = listOf(entries[0].copy(createdAt = boundary - 1, updatedAt = boundary + 1),
            entries[1].copy(createdAt = boundary), entries[2].copy(createdAt = end - 1),
            entries[3].copy(createdAt = end))
        assertEquals(listOf("two", "three"),
            KnowledgeBookIndex.byPeriod(records, KnowledgeBookIndex.Period.WEEK, today, zone).map { it.id })
        assertEquals(records, KnowledgeBookIndex.byPeriod(records, KnowledgeBookIndex.Period.ALL, today, zone))
    }

    @Test fun groupingPreservesEveryIdentityAndRelativeOrderWithinEachBook() {
        val result = KnowledgeBookIndex.grouped(entries, KnowledgeBookIndex.Group.BOOK,
            mapOf("book-A" to "Obra A", "book-B" to "Obra B"), java.time.ZoneId.of("UTC"))
        assertEquals(listOf("one", "three", "two", "idea"), result.notes.map { it.id })
        assertEquals(mapOf("one" to "Obra A", "two" to "Obra B", "idea" to "Notas independientes"), result.headings)
        val dates = KnowledgeBookIndex.grouped(entries, KnowledgeBookIndex.Group.DATE, emptyMap(), java.time.ZoneId.of("UTC"))
        assertEquals(entries, dates.notes)
        assertEquals(setOf("one"), dates.headings.keys)
        assertEquals(entries, KnowledgeBookIndex.grouped(entries, KnowledgeBookIndex.Group.NONE, emptyMap(), java.time.ZoneId.of("UTC")).notes)
    }

    @Test fun categoryFilterCombinesWithBookAndTypeWithoutInventingCategories() {
        val categories = mapOf("book-A" to listOf("Ficción", "Ensayo"), "book-B" to listOf("Historia"))
        val notes = KnowledgeBookIndex.byCategory(entries, "Ficción", categories)
        assertEquals(listOf("one", "three"), notes.map { it.id })
        assertEquals(listOf("one"), KnowledgeBookIndex.byKind(notes, "NOTE").map { it.id })
        assertTrue(KnowledgeBookIndex.byCategory(entries, "Desconocida", categories).isEmpty())
        assertEquals(entries, KnowledgeBookIndex.byCategory(entries, "", categories))
    }

    @Test fun fragmentAndIdeaFiltersHaveNoFalseMatches() {
        assertEquals(3, KnowledgeBookIndex.byKind(entries, "QUOTE").size)
        assertEquals(listOf("idea"), KnowledgeBookIndex.byKind(entries, "IDEAS").map { it.id })
    }
}
