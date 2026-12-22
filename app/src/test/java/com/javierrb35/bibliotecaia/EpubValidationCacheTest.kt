package com.javierrb35.bibliotecaia

import com.javierrb35.bibliotecaia.reader.epub.EpubOpener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.io.File

class EpubValidationCacheTest {
    @Test fun aChangedFileIsValidatedAgain() {
        val file = File.createTempFile("bia-validation", ".epub")
        try {
            file.writeBytes(ByteArray(10))
            val first = EpubOpener.validationKey(file)
            assertEquals(first, EpubOpener.validationKey(file))
            file.writeBytes(ByteArray(11))
            assertNotEquals(first, EpubOpener.validationKey(file))
        } finally { file.delete() }
    }

    @Test fun onlyTheNewestKeysAreKeptWithoutDuplicates() {
        assertEquals(listOf("b", "c", "a"), EpubOpener.remember(listOf("a", "b", "c"), "a", max = 3))
        assertEquals(listOf("b", "c", "d"), EpubOpener.remember(listOf("a", "b", "c"), "d", max = 3))
    }
}
