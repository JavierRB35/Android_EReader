package com.javierrb35.bibliotecaia.ui

import com.javierrb35.bibliotecaia.data.BookEntity
import com.javierrb35.bibliotecaia.data.BookFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** UX mejora 1: «Continuar leyendo» also offers a book read without downloading it. */
class RecentReadingTest {
    private fun book(id: String, local: Boolean, opened: Long? = 1L, format: BookFormat = BookFormat.EPUB) =
        BookEntity(id, id, null, format, "$id.epub", if (local) "/x/$id.epub" else "",
            "%064x".format(id.hashCode()), 10L, 0L, lastOpenedAt = opened)

    private fun pick(books: List<BookEntity>, connected: Boolean, removing: Set<String> = emptySet()) =
        RecentReading.pick(books,
            downloaded = { it.localPath.isNotEmpty() },
            readableOnDemand = { connected },
            removing = { it.id in removing })

    @Test fun notDownloadedBookReadOnDemandIsOffered() {
        val recent = pick(listOf(book("remota", local = false), book("local", local = true)), connected = true)
        assertEquals("remota", recent?.book?.id)
        assertEquals(false, recent?.downloaded)
    }

    @Test fun withoutLibraryTheLastDownloadedBookIsOffered() {
        val recent = pick(listOf(book("remota", local = false), book("local", local = true)), connected = false)
        assertEquals("local", recent?.book?.id)
        assertEquals(true, recent?.downloaded)
    }

    @Test fun bookWhoseCopyIsBeingRemovedIsSkipped() {
        val recent = pick(listOf(book("quitando", local = true), book("otra", local = true)),
            connected = false, removing = setOf("quitando"))
        assertEquals("otra", recent?.book?.id)
    }

    @Test fun historicalPdfAndUnopenedBooksAreNeverOffered() {
        assertNull(pick(listOf(book("pdf", local = true, format = BookFormat.PDF),
            book("nunca", local = true, opened = null)), connected = true))
    }
}
