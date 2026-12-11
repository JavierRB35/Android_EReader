package com.javierrb35.bibliotecaia.data

import com.javierrb35.bibliotecaia.ui.ReadingJournalSummaryText
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class ReadingJournalTest {
    private val hash = "a".repeat(64)
    private fun reading(key: Char, started: LocalDate?, finished: LocalDate?, note: String = "") =
        HistoricalReading("12345678-1234-1234-1234-12345678900$key", hash, finished, note, false, started)

    @Test fun readingWithStartAndEndRoundTripsAndOldPayloadsStayCompatible() {
        val r = reading('1', LocalDate.of(2024, 3, 1), LocalDate.of(2024, 3, 20), "Verano")
        assertEquals(r, HistoricalReading.decode(r.encode()))
        // A record written before the start date existed has no "started" key.
        val legacy = HistoricalReading("12345678-1234-1234-1234-123456789abc", hash, LocalDate.of(2020, 1, 1), "x")
        assertFalse(legacy.encode().contains("started"))
        assertNull(HistoricalReading.decode(legacy.encode()).started)
        val inProgress = reading('2', LocalDate.of(2026, 12, 1), null)
        assertTrue(inProgress.inProgress)
        assertEquals(inProgress, HistoricalReading.decode(inProgress.encode()))
        ReadingAnalyticsEdit(inProgress.id, "HISTORICAL", inProgress.encode(), 1, "w").validate()
    }

    @Test fun readingCannotEndBeforeItStarts() {
        assertThrows(IllegalArgumentException::class.java) {
            reading('3', LocalDate.of(2024, 3, 20), LocalDate.of(2024, 3, 1))
        }
        Unit
    }

    @Test fun reviewRoundTripsValidatesAndIsOnePerBook() {
        val review = BookReview(hash, 9, "Muy bueno", LocalDate.of(2026, 12, 11))
        assertEquals(review, BookReview.decode(review.encode()))
        assertEquals("review:$hash", review.id)
        ReadingAnalyticsEdit(review.id, BookReview.KIND, review.encode(), 1, "w").validate()
        // A review stored under another id is rejected (corrupt backup).
        assertThrows(IllegalArgumentException::class.java) {
            ReadingAnalyticsEdit("review:" + "b".repeat(64), BookReview.KIND, review.encode(), 1, "w").validate()
        }
        assertThrows(IllegalArgumentException::class.java) { BookReview(hash, 0, " ", LocalDate.now()) }
        assertThrows(IllegalArgumentException::class.java) { BookReview(hash, 11, "", LocalDate.now()) }
        BookReview(hash, 0, "Solo comentario", LocalDate.now())
        BookReview(hash, 0, "", LocalDate.now(), deleted = true)
        assertEquals(9, BookReview.halfStarsOf(4.5f))
        assertEquals(10, BookReview.halfStarsOf(7f))
        Unit
    }

    @Test fun summaryCountsRereadingsAndLabelsFitTheDetailRow() {
        val first = reading('4', LocalDate.of(2019, 5, 1), LocalDate.of(2019, 5, 30))
        val second = reading('5', null, LocalDate.of(2024, 1, 2))
        val gone = reading('6', null, LocalDate.of(2025, 1, 2)).copy(deleted = true)
        val s = ReadingJournal.summarize(listOf(first, second, gone), BookReview(hash, 9, "", LocalDate.now()))
        assertEquals(2, s.readings)
        assertEquals(LocalDate.of(2024, 1, 2), s.lastFinished)
        assertEquals("4,5/5 · 2 lecturas", ReadingJournalSummaryText.label(s))
        assertEquals("Valorar ›", ReadingJournalSummaryText.label(ReadingJournal.summarize(emptyList(), null)))
        val reading = ReadingJournal.summarize(listOf(reading('7', LocalDate.of(2026, 12, 1), null)), null)
        assertEquals("leyendo", ReadingJournalSummaryText.label(reading))
        assertEquals("1 lectura", ReadingJournalSummaryText.label(ReadingJournal.summarize(listOf(first), null)))
    }

    @Test fun savingAReadingSuggestsTheBookStatus() {
        val finished = reading('8', null, LocalDate.of(2024, 1, 2))
        val open = reading('9', LocalDate.of(2026, 12, 1), null)
        assertEquals(ReadingStatus.FINISHED, ReadingJournal.suggestedStatus(ReadingStatus.PENDING, emptyList(), finished))
        assertNull(ReadingJournal.suggestedStatus(ReadingStatus.FINISHED, emptyList(), finished))
        // Logging an old reading while a re-reading is open keeps «Leyendo».
        assertNull(ReadingJournal.suggestedStatus(ReadingStatus.READING, listOf(open), finished))
        assertEquals(ReadingStatus.READING, ReadingJournal.suggestedStatus(ReadingStatus.FINISHED, listOf(finished), open))
        // Closing the open re-reading finishes the book.
        val closed = open.copy(date = LocalDate.of(2026, 12, 10))
        assertEquals(ReadingStatus.FINISHED, ReadingJournal.suggestedStatus(ReadingStatus.READING, listOf(open, finished), closed))
        // An abandoned book is not marked as read by an older recollection.
        val older = reading('0', null, LocalDate.of(2010, 1, 1))
        assertNull(ReadingJournal.suggestedStatus(ReadingStatus.ABANDONED, listOf(finished), older))
        // Neither dates: only a note, no status change.
        assertNull(ReadingJournal.suggestedStatus(ReadingStatus.PENDING, emptyList(),
            HistoricalReading("12345678-1234-1234-1234-123456789aaa", hash, null, "Recuerdo")))
    }
}
