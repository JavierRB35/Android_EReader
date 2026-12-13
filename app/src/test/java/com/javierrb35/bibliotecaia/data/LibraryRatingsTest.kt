package com.javierrb35.bibliotecaia.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class LibraryRatingsTest {
    private fun hash(i: Int) = i.toString(16).padStart(64, '0')
    private fun edit(review: BookReview) = ReadingAnalyticsEdit(review.id, BookReview.KIND, review.encode(), 1, "w")
    private fun review(i: Int, half: Int, comment: String = "", deleted: Boolean = false) =
        BookReview(hash(i), half, comment, LocalDate.of(2026, 12, 13), deleted)

    /** Only the queries LibraryRatings uses; the card list never reads the catalogue. */
    private class FakeDao(rows: List<ReadingAnalyticsEdit>) : ReadingAnalyticsEditDao() {
        private val rows = rows.sortedBy { it.id }
        var pages = 0
        override suspend fun all() = error("no debe leer toda la tabla")
        override suspend fun correctionPage(afterId: String, limit: Int) = error("no")
        override suspend fun findMany(ids: List<String>) = error("no")
        override suspend fun kindPage(kind: String, afterId: String, limit: Int): List<ReadingAnalyticsEdit> {
            pages++
            return rows.filter { it.kind == kind && it.id > afterId }.take(limit)
        }
        override suspend fun find(id: String) = error("no")
        override suspend fun kindForBook(kind: String, bookHash: String) = error("no")
        override suspend fun put(edit: ReadingAnalyticsEdit) = error("no")
    }

    @Test fun glyphsShowWholeAndHalfStarsOnly() {
        assertEquals("½", LibraryRatings.glyphs(1))
        assertEquals("★★★", LibraryRatings.glyphs(6))
        assertEquals("★★★★½", LibraryRatings.glyphs(9))
        assertEquals("★★★★★", LibraryRatings.glyphs(10))
        assertEquals("", LibraryRatings.glyphs(0))
        assertEquals("valoración 4,5 de 5", LibraryRatings.spoken(9))
        assertEquals("valoración 3 de 5", LibraryRatings.spoken(6))
    }

    @Test fun onlyLiveReviewsWithStarsReachTheCards() = runBlocking {
        val rows = listOf(
            edit(review(1, 9)),
            edit(review(2, 0, "Solo comentario")),          // sin estrellas: no se muestra
            edit(review(3, 6, deleted = true)),              // borrada
            ReadingAnalyticsEdit("review:" + hash(4), BookReview.KIND, "{roto", 1, "w"),
            ReadingAnalyticsEdit("goal", "GOAL", "{}", 1, "w"))
        assertEquals(mapOf(hash(1) to 9), LibraryRatings.load(FakeDao(rows)))
    }

    @Test fun manyReviewsAreReadInPages() = runBlocking {
        val rows = (1..1201).map { edit(review(it, 1 + it % 10)) }
        val dao = FakeDao(rows)
        val ratings = LibraryRatings.load(dao)
        assertEquals(1201, ratings.size)
        assertEquals(3, dao.pages)
        assertEquals(1 + 777 % 10, ratings[hash(777)])
    }
}
