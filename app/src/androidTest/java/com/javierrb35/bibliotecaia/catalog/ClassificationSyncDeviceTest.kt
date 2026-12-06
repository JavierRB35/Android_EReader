package com.javierrb35.bibliotecaia.catalog

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.backup.BackupManager
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.BookClassificationEntity
import com.javierrb35.bibliotecaia.data.BookEntity
import com.javierrb35.bibliotecaia.data.BookFormat
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Sincronización A/B del estado de catalogación por SHA-256 (#142). */
@RunWith(AndroidJUnit4::class)
class ClassificationSyncDeviceTest {

    private fun book(id: String) = BookEntity(
        id = id, title = "Libro compartido", authors = "Autor/a",
        format = BookFormat.EPUB, fileName = "libro.epub", localPath = "",
        contentHash = id.replace("-", "").padStart(64, '0').take(64),
        sizeBytes = 1, addedAt = 1)

    @Test fun classificationTravelsBetweenDevicesAndNewestWins() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val deviceA = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val deviceB = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val id = UUID.randomUUID().toString()
            deviceA.bookDao().insert(book(id))
            deviceB.bookDao().insert(book(id))

            // A cataloga y publica su snapshot.
            deviceA.classificationDao().save(BookClassificationEntity(
                id, BookClassificationEntity.STATUS_CLASSIFIED,
                BookClassificationEntity.BASIS_AI, "gemini", 1_000))
            val published = BackupManager(deviceA, "test").exportJson()

            // B sincroniza: el estado llega por hash, no por id de dispositivo.
            BackupManager(deviceB, "test").restoreJson(published, synchronize = true)
            assertEquals(BookClassificationEntity.STATUS_CLASSIFIED,
                deviceB.classificationDao().byBook(id)?.status)
            assertEquals("gemini", deviceB.classificationDao().byBook(id)?.provider)

            // B revisa la ficha más tarde: su marca más reciente gana al volver a sincronizar.
            deviceB.classificationDao().save(BookClassificationEntity(
                id, BookClassificationEntity.STATUS_REVIEW,
                BookClassificationEntity.BASIS_AI, "groq", 2_000))
            BackupManager(deviceA, "test").restoreJson(
                BackupManager(deviceB, "test").exportJson(), synchronize = true)
            assertEquals(BookClassificationEntity.STATUS_REVIEW,
                deviceA.classificationDao().byBook(id)?.status)
            assertEquals("groq", deviceA.classificationDao().byBook(id)?.provider)

            // Una restauración normal (no sincronización) nunca baja el estado.
            deviceA.classificationDao().save(BookClassificationEntity(
                id, BookClassificationEntity.STATUS_PENDING,
                BookClassificationEntity.BASIS_NONE, null, 3_000))
            BackupManager(deviceA, "test").restoreJson(published, synchronize = false)
            assertEquals(BookClassificationEntity.STATUS_PENDING,
                deviceA.classificationDao().byBook(id)?.status)
        } finally {
            deviceA.close()
            deviceB.close()
        }
    }

    @Test fun deletedBookAlsoRemovesItsClassificationOnRestore() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val deviceA = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val deviceB = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val id = UUID.randomUUID().toString()
            deviceA.bookDao().insert(book(id))
            deviceA.classificationDao().save(BookClassificationEntity(
                id, BookClassificationEntity.STATUS_CLASSIFIED,
                BookClassificationEntity.BASIS_AI, "gemini", 1_000))
            val published = BackupManager(deviceA, "test").exportJson()
            BackupManager(deviceB, "test").restoreJson(published, synchronize = true)
            assertNotNull(deviceB.classificationDao().byBook(id))

            // A elimina el libro: la baja debe arrastrar también la clasificación.
            com.javierrb35.bibliotecaia.data.BookDeletion.remove(deviceA, id)
            BackupManager(deviceB, "test").restoreJson(
                BackupManager(deviceA, "test").exportJson(), synchronize = true)
            assertNull(deviceB.bookDao().findById(id))
            assertNull(deviceB.classificationDao().byBook(id))
        } finally {
            deviceA.close()
            deviceB.close()
        }
    }

    @Test fun exceptionalPatchPreservesExistingDataAndSynchronizesOnce() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val a = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val id = UUID.randomUUID().toString()
            val target = book(id)
            val deleted = book(UUID.randomUUID().toString())
            val changed = book(UUID.randomUUID().toString())
            val done = book(UUID.randomUUID().toString())
            for (item in listOf(target, deleted, changed, done)) a.bookDao().insert(item)
            b.bookDao().insert(target.copy(id = UUID.randomUUID().toString()))
            a.backupDao().saveDeletedBook(com.javierrb35.bibliotecaia.data.DeletedBookEntity(deleted.contentHash, 9))
            a.classificationDao().save(BookClassificationEntity(done.id, "classified", "ai", "gemini", 9))
            val manual = com.javierrb35.bibliotecaia.data.CategoryEntity("manual", "Categoría manual", null, 0)
            a.categoryDao().insert(manual)
            a.refsDao().addBookCategory(com.javierrb35.bibliotecaia.data.BookCategoryCrossRef(id, manual.id))
            val saved = com.javierrb35.bibliotecaia.data.BookSynopsisEntity(id, "Argumento original", "manual", 1, false)
            a.synopsisDao().save(saved)
            fun row(item: BookEntity) = OneOffCatalogPatch.Record(item.contentHash, item.title,
                item.authors.orEmpty(), listOf("Otra categoría"), listOf("Tema"), false, null)
            val records = listOf(row(target), row(deleted), row(changed).copy(title = "Antiguo"),
                row(done), row(book(UUID.randomUUID().toString())))
            val preview = OneOffCatalogPatch.preview(a, records)
            assertEquals(1, preview.entries.size)
            assertEquals(4, preview.omitted)
            assertEquals(emptyList<String>(), preview.entries.single().categories)
            OneOffCatalogPatch.apply(a, records, preview)
            assertEquals(saved, a.synopsisDao().byBook(id))
            assertEquals(listOf("Categoría manual"), a.refsDao().categoryNamesForBook(id))
            assertEquals(listOf("Tema"), a.refsDao().tagNamesForBook(id))
            assertEquals("classified", a.classificationDao().byBook(id)?.status)
            assertEquals("gemini", a.classificationDao().byBook(done.id)?.provider)
            assertTrue(OneOffCatalogPatch.preview(a, records).entries.isEmpty())
            BackupManager(b, "test").restoreJson(BackupManager(a, "test").exportJson(), synchronize = true)
            val peer = b.bookDao().findByHash(target.contentHash)!!
            assertEquals("chatgpt", b.classificationDao().byBook(peer.id)?.provider)
            assertEquals(listOf("Tema"), b.refsDao().tagNamesForBook(peer.id))
            assertEquals("Argumento original", b.synopsisDao().byBook(peer.id)?.text)
        } finally { a.close(); b.close() }
    }

    @Test fun exceptionalPatchRejectsStalePreviewAndMarksDraftForReview() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val a = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val target = book(UUID.randomUUID().toString())
            a.bookDao().insert(target)
            val raw = org.json.JSONObject().put("format", "bibliotecaai.metadata-patch")
                .put("version", 1).put("provider", "chatgpt").put("records",
                    org.json.JSONArray().put(org.json.JSONObject().put("sha256", target.contentHash)
                        .put("expected_title", target.title).put("expected_authors", target.authors)
                        .put("categories", org.json.JSONArray()).put("tags", org.json.JSONArray().put("Tema"))
                        .put("classification_status", "review").put("classification_basis", "bibliographic_inference_review")
                        .put("synopsis", "Borrador").put("synopsis_status", "preliminary")
                        .put("synopsis_basis", "title_author_model_inference_not_verified")))
            val rows = OneOffCatalogPatch.read(raw.toString().byteInputStream())
            val preview = OneOffCatalogPatch.preview(a, rows)
            val tag = com.javierrb35.bibliotecaia.data.TagEntity("manual", "Manual")
            a.tagDao().insert(tag)
            a.refsDao().addBookTag(com.javierrb35.bibliotecaia.data.BookTagCrossRef(target.id, tag.id))
            try {
                OneOffCatalogPatch.apply(a, rows, preview)
                fail("La vista previa obsoleta debe rechazarse")
            } catch (_: IllegalArgumentException) { }
            assertNull(a.synopsisDao().byBook(target.id))
            OneOffCatalogPatch.apply(a, rows, OneOffCatalogPatch.preview(a, rows))
            assertEquals(listOf("Manual"), a.refsDao().tagNamesForBook(target.id))
            assertTrue(a.synopsisDao().byBook(target.id)!!.text.startsWith("Argumento preliminar"))
            assertEquals("review", a.classificationDao().byBook(target.id)?.status)
            assertTrue(OneOffCatalogPatch.preview(a, rows).entries.isEmpty())
            raw.put("version", 2)
            try {
                OneOffCatalogPatch.read(raw.toString().byteInputStream())
                fail("Versión desconocida")
            } catch (_: IllegalArgumentException) { }
        } finally { a.close() }
    }
}
