package com.javierrb35.bibliotecaia.reader.epub

import org.junit.Assert.*
import org.junit.Test

class EpubChapterNavigationTest {
    private val chapters = listOf("text/one.xhtml", "text/two.xhtml", "text/three.xhtml")

    /** Revisión UX 1.0, tanda 5: the index marks where the reader is. */
    @Test fun indexMarksTheEntryOfTheChapterBeingRead() {
        val toc = listOf("text/one.xhtml", "text/two.xhtml#a", "text/two.xhtml#b", "text/three.xhtml")
        assertEquals(1, EpubChapterNavigation.currentTocIndex(toc, chapters, "text/two.xhtml"))
        assertEquals(3, EpubChapterNavigation.currentTocIndex(toc, chapters, "text/three.xhtml#p9"))
        // A resource without an entry of its own belongs to the last entry before it.
        assertEquals(0, EpubChapterNavigation.currentTocIndex(
            listOf("text/one.xhtml", "text/three.xhtml"), chapters, "text/two.xhtml"))
        assertNull(EpubChapterNavigation.currentTocIndex(listOf("text/three.xhtml"), chapters, "text/one.xhtml"))
        assertNull(EpubChapterNavigation.currentTocIndex(toc, chapters, null))
        assertNull(EpubChapterNavigation.currentTocIndex(toc, chapters, "text/other.xhtml"))
    }

    /** Tanda 5: a note with a marked passage also shows what the reader wrote. */
    @Test fun notesListShowsWhatTheReaderWrote() {
        val dialogs = com.javierrb35.bibliotecaia.reader.ReaderDialogs
        assertEquals("Nota · «un pasaje largo»" to "Mi reflexión",
            dialogs.annotationLines("NOTE", " un pasaje\n largo ", " Mi   reflexión "))
        assertEquals("Subrayado · «pasaje»" to null, dialogs.annotationLines("HIGHLIGHT", "pasaje", ""))
        assertEquals("Marcador · Volver aquí" to null, dialogs.annotationLines("BOOKMARK", "", "Volver aquí"))
        assertEquals("Marcador · Punto de lectura" to null, dialogs.annotationLines("BOOKMARK", "", " "))
    }

    @Test fun scrollingArrowsFollowWholeChaptersNotViewportPages() {
        assertEquals(2, EpubChapterNavigation.adjacentIndex(chapters, "text/two.xhtml#p20", 1))
        assertEquals(0, EpubChapterNavigation.adjacentIndex(chapters, "text/two.xhtml#p20", -1))
    }

    @Test fun firstAndLastChapterDisableOutwardNavigation() {
        assertNull(EpubChapterNavigation.adjacentIndex(chapters, chapters.first(), -1))
        assertNull(EpubChapterNavigation.adjacentIndex(chapters, chapters.last(), 1))
    }

    @Test fun unknownAndMissingLocatorNeverJumpToAnArbitraryChapter() {
        assertNull(EpubChapterNavigation.chapterIndex(chapters, null))
        assertNull(EpubChapterNavigation.adjacentIndex(chapters, "missing.xhtml", 1))
        assertNull(EpubChapterNavigation.adjacentIndex(chapters, "text/two.xhtml", 0))
        assertNull(EpubChapterNavigation.adjacentIndex(emptyList(), "text/two.xhtml", 1))
    }
}
