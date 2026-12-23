package com.javierrb35.bibliotecaia.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ADR-010: «Eliminar» solo actúa en este dispositivo (SharedLibrary.deletePermanent →
 * BookDeletion). Los avisos no pueden prometer borrar el original de Drive ni
 * cambiar otros dispositivos, y deben decir que el libro sigue en la carpeta de la biblioteca.
 */
class BookRemovalTextTest {
    private val all = listOf(
        BookRemovalText.ACTION, BookRemovalText.SHORT_ACTION, BookRemovalText.ACTION_DESCRIPTION,
        BookRemovalText.CONFIRM, BookRemovalText.QUEUED,
        BookRemovalText.singleTitle(), BookRemovalText.singleMessage("Dune"),
        BookRemovalText.batchTitle(3), BookRemovalText.batchMessage("• Dune (EPUB)")
    )

    @Test fun neverPromisesToDeleteFromDriveOrOtherDevices() {
        for (text in all) {
            val t = text.lowercase()
            assertFalse(text, t.contains("definitivamente"))
            assertFalse(text, t.contains("vinculados"))
            assertFalse(text, t.contains("se eliminará el original") || t.contains("se eliminarán de drive"))
        }
    }

    @Test fun explainsTheBookStaysInTheSharedLibrary() {
        for (text in listOf(BookRemovalText.singleMessage("Dune"), BookRemovalText.batchMessage("• Dune (EPUB)"))) {
            assertTrue(text, text.contains("este dispositivo"))
            assertTrue(text, text.contains("seguirá") || text.contains("seguirán"))
            assertTrue(text, text.contains("carpeta de la biblioteca"))
            assertTrue(text, text.contains("otros dispositivos"))
        }
        assertTrue(BookRemovalText.singleMessage("Dune").contains("«Dune»"))
        assertTrue(BookRemovalText.batchMessage("• Dune (EPUB)").startsWith("• Dune (EPUB)"))
    }

    @Test fun batchActionUsesTheSameWording() {
        assertEquals(BookRemovalText.ACTION, LibraryBatchAction.DELETE.label)
        assertEquals("Quitar 3 libros de mi biblioteca", BookRemovalText.batchTitle(3))
        assertEquals("Quitar 1 libro de mi biblioteca", BookRemovalText.batchTitle(1))
    }
}
