package com.javierrb35.bibliotecaia.sync

import android.net.Uri
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.backup.BackupManager
import com.javierrb35.bibliotecaia.backup.TempReadingCache
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.BookEntity
import com.javierrb35.bibliotecaia.data.BookFormat
import com.javierrb35.bibliotecaia.data.ReadingPositionEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Lectura bajo demanda desde una copia central ZIP: el original verificado se
 * publica en la caché temporal, conserva la identidad del libro, jamás lo marca
 * como descargado y se reutiliza sin red. Los viajes del motor de sincronización
 * (ADR-010) se retiraron con él; la lectura bajo demanda desde la carpeta de la
 * biblioteca la cubre PcCatalogueDeviceTest.
 */
@RunWith(AndroidJUnit4::class)
class OnDemandReadingJourneyTest {
    @Test fun centralZipModeFetchPublishesVerifiedTempWithoutPermanentLink() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "ondemand-zip-" + UUID.randomUUID()).apply { mkdirs() }
        val booksDir = File(root, "books").apply { mkdirs() }
        val bytes = "Original sintético de la copia central".toByteArray()
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val id = "book-zip"
        val owner = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val reader = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            // Dispositivo propietario: original local y posición publicada en
            // el archivo de copia central (producción: writeStaged).
            val original = File(booksDir, "Central.epub").apply { writeBytes(bytes) }
            val book = BookEntity(id, "Central", null, BookFormat.EPUB, "Central.epub",
                original.absolutePath, hash, bytes.size.toLong(), 1L)
            owner.bookDao().insert(book)
            owner.readingDao().savePosition(ReadingPositionEntity(id, """{"zip":7}""", 0.07f, 5L))
            val json = BackupManager(owner, "test").exportJson(0)
            val blocks = com.javierrb35.bibliotecaia.backup.CompleteBackupArchive
                .stageHistory(File(root, "export")) { after, limit ->
                owner.readingActivityDao().pageAfter(after, limit)
            }
            val archive = File(root, "central.zip")
            archive.outputStream().use {
                com.javierrb35.bibliotecaia.backup.CompleteBackupArchive
                    .writeStaged(it, json, listOf(book), blocks)
            }

            // Dispositivo lector: misma ficha e identidad, sin copia ni posición.
            reader.bookDao().insert(book.copy(localPath = ""))
            val remote = reader.bookDao().findById(id)!!
            assertEquals("", remote.localPath)

            // Lectura bajo demanda desde la copia central: recupera el original
            // verificado y fusiona los metadatos de lectura sin ruta permanente.
            com.javierrb35.bibliotecaia.backup.CompleteBackupManager(context, reader, "test")
                .readForTemp(Uri.fromFile(archive), remote) { }
            val temp = TempReadingCache.fileFor(context.cacheDir, hash)
            assertTrue(temp.isFile)
            assertArrayEquals(bytes, temp.readBytes())
            assertEquals("", reader.bookDao().findById(id)!!.localPath)
            assertEquals("""{"zip":7}""", reader.readingDao().position(id)!!.locator)
            assertEquals(1, reader.backupDao().booksAll().size)

            // Reutilización sin red: la copia temporal válida evita cualquier
            // recuperación posterior aunque el archivo central haya desaparecido.
            assertTrue(archive.delete())
            val reused = TempReadingCache.fetch(context, reader, "test", remote) { }
            assertEquals(temp, reused)
            assertArrayEquals(bytes, reused.readBytes())

            // La limpieza de la caché no toca los datos de lectura.
            TempReadingCache.retire(context.cacheDir, setOf(hash))
            assertFalse(temp.exists())
            assertEquals("""{"zip":7}""", reader.readingDao().position(id)!!.locator)
        } finally {
            owner.close(); reader.close()
            TempReadingCache.retire(context.cacheDir, setOf(hash))
            root.deleteRecursively()
        }
    }
}
