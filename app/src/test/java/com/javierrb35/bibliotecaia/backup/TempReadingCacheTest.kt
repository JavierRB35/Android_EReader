package com.javierrb35.bibliotecaia.backup

import com.javierrb35.bibliotecaia.data.BookEntity
import com.javierrb35.bibliotecaia.data.BookFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Lectura bajo demanda: la caché temporal sólo contiene bytes desechables con
 *  identidad por hash; limpieza, límites y protección de lectores activos. */
class TempReadingCacheTest {
    @get:Rule val folder = TemporaryFolder()
    private val cacheDir get() = File(folder.root, "cache")
    private fun book(hash: String, bytes: Int, path: String = "") =
        BookEntity("id-" + hash.take(8), "Título " + hash.take(8), null,
            BookFormat.EPUB, "libro.epub", path, hash, bytes.toLong(), 1L)

    private fun publish(hash: String, size: Int, bytes: ByteArray = ByteArray(size) { it.toByte() }): File {
        assertEquals(hash, TempReadingCache.publish(cacheDir, hash, size.toLong()) { part ->
            part.outputStream().use { it.write(bytes) }
        }.let { sha256(it) })
        return TempReadingCache.fileFor(cacheDir, hash)
    }

    private fun sha256(file: File): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(file.readBytes())
            .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun hashOf(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }

    @Test fun publishedCopyIsAtomicAndValidOnlyWhenComplete() {
        val bytes = "original sintético verificable".toByteArray()
        val hash = hashOf(bytes)
        val file = publish(hash, bytes.size, bytes)
        assertTrue(file.isFile)
        assertTrue(TempReadingCache.valid(cacheDir, hash, bytes.size.toLong()))
        // La identidad por hash es el nombre; una longitud distinta no es válida.
        assertFalse(TempReadingCache.valid(cacheDir, hash, bytes.size.toLong() + 1))
        // El partial ya no existe: nunca queda un archivo final incompleto.
        assertEquals(emptyList<File>(), TempReadingCache.directory(cacheDir)
            .listFiles().orEmpty().filter { it.name.endsWith(".part") })
    }

    @Test fun interruptedPublishLeavesNoFinalFileOrPartials() {
        val bytes = "original interrumpido".toByteArray()
        val hash = hashOf(bytes)
        try {
            TempReadingCache.publish(cacheDir, hash, bytes.size.toLong() + 5) { part ->
                part.outputStream().use { it.write(bytes) }
            }
            throw AssertionError("Una escritura incompleta debe fallar")
        } catch (expected: IllegalArgumentException) {
        }
        assertFalse(TempReadingCache.fileFor(cacheDir, hash).exists())
        // Los partials huérfanos de un cierre inesperado se barren limpio.
        val orphan = File(TempReadingCache.directory(cacheDir).apply { mkdirs() },
            "bia-temp-" + hash + "-orphan.part")
        orphan.writeBytes(bytes)
        assertEquals(1, TempReadingCache.sweep(cacheDir))
        assertFalse(orphan.exists())
        assertFalse(TempReadingCache.fileFor(cacheDir, hash).exists())
    }

    @Test fun activeReaderPinsProtectItsCopyFromTheSizeLimit() {
        val first = ByteArray(60) { 1 }
        val second = ByteArray(60) { 2 }
        val hashOne = hashOf(first)
        val hashTwo = hashOf(second)
        publish(hashOne, first.size, first)
        // Envejece la primera copia para forzar la expulsión LRU.
        TempReadingCache.fileFor(cacheDir, hashOne)
            .setLastModified(System.currentTimeMillis() - 300_000L)
        publish(hashTwo, second.size, second)
        // Un lector activo mantiene su copia aunque el límite se exceda.
        TempReadingCache.pin(hashOne)
        TempReadingCache.sweep(cacheDir, limitBytes = 1L)
        assertTrue(TempReadingCache.fileFor(cacheDir, hashOne).isFile)
        assertTrue(TempReadingCache.fileFor(cacheDir, hashTwo).isFile)
        TempReadingCache.unpin(hashOne)
        // Sin pin, la copia más antigua sale primero para volver al límite.
        TempReadingCache.sweep(cacheDir, limitBytes = 1L)
        assertFalse(TempReadingCache.fileFor(cacheDir, hashOne).exists())
        assertTrue(TempReadingCache.fileFor(cacheDir, hashTwo).isFile)
    }

    @Test fun pinnedHashIsReportedWhileAReaderUsesIt() {
        val bytes = ByteArray(8)
        val hash = hashOf(bytes)
        TempReadingCache.pin(hash)
        assertTrue(TempReadingCache.pinned(hash))
        TempReadingCache.pin(hash)
        TempReadingCache.unpin(hash)
        assertTrue(TempReadingCache.pinned(hash))
        TempReadingCache.unpin(hash)
        assertFalse(TempReadingCache.pinned(hash))
    }

    @Test fun retireDropsRedundantCopiesButNeverPinnedOnes() {
        val bytes = ByteArray(8)
        val hash = hashOf(bytes)
        publish(hash, bytes.size, bytes)
        TempReadingCache.pin(hash)
        TempReadingCache.retire(cacheDir, setOf(hash))
        assertTrue(TempReadingCache.fileFor(cacheDir, hash).isFile)
        TempReadingCache.unpin(hash)
        TempReadingCache.retire(cacheDir, setOf(hash))
        assertFalse(TempReadingCache.fileFor(cacheDir, hash).exists())
    }

    @Test fun cachedMatchesOnlyTheVerifiedOriginalOfTheBook() {
        val bytes = ByteArray(32)
        val hash = hashOf(bytes)
        val novel = book(hash, bytes.size)
        assertNull(TempReadingCache.cached(cacheDir, novel))
        publish(hash, bytes.size, bytes)
        assertEquals(TempReadingCache.fileFor(cacheDir, hash), TempReadingCache.cached(cacheDir, novel))
        // El mismo hash con otro tamaño declarado no engaña a la caché.
        assertNull(TempReadingCache.cached(cacheDir, novel.copy(sizeBytes = bytes.size + 1L)))
    }

    @Test fun sweepNeverTouchesUnrelatedFilesOrDirectoryContent() {
        val cache = TempReadingCache.directory(cacheDir).apply { mkdirs() }
        File(cache, "otro-archivo.txt").writeBytes(ByteArray(2))
        assertEquals(0, TempReadingCache.sweep(cacheDir, limitBytes = 1L))
        assertTrue(File(cache, "otro-archivo.txt").isFile)
    }
}
