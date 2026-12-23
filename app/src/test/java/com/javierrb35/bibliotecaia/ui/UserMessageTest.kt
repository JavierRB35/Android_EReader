package com.javierrb35.bibliotecaia.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class UserMessageTest {
    private val fallback = "No se pudo abrir el libro. Vuelve a intentarlo."

    @Test fun ownSpanishExplanationIsShownAsWritten() {
        val own = IllegalStateException("El original no está guardado en la carpeta de la biblioteca.")
        assertEquals(own.message, UserMessage.of(own, fallback))
        assertEquals("Falta la carpeta de la biblioteca.",
            UserMessage.of(IllegalArgumentException("Falta la carpeta de la biblioteca."), fallback))
    }

    @Test fun systemAndLibraryDetailNeverReachesTheReader() {
        for (error in listOf(
            java.io.FileNotFoundException("/data/user/0/app/files/books/a.epub: open failed: ENOENT (No such file or directory)"),
            java.io.IOException("Leyendo el paquete del libro"),
            IllegalStateException("java.lang.NullPointerException at com.example.Foo"),
            IllegalStateException("Permission Denial: reading content://com.android.externalstorage/tree"),
            IllegalArgumentException("Failed to find configured root that contains /storage/emulated/0"),
            SecurityException("No persistable permission grants found"),
            NullPointerException(),
            IllegalStateException("null"),
            IllegalStateException("x")))
            assertEquals(fallback, UserMessage.of(error, fallback))
    }
}
