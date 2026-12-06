package com.javierrb35.bibliotecaia.backup

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.backup.CataloguePages.Section
import com.javierrb35.bibliotecaia.data.*
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CatalogueRestoreDeviceTest {
    private fun book(index: Int) = BookEntity("remote-$index", "Libro $index", "Autora", BookFormat.EPUB,
        "libro-$index.epub", "", index.toString(16).padStart(64, '0'), 100, 1)
    private fun snapshot(count: Int = 601) = LibrarySnapshot((0 until count).map(::book),
        emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
    private fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private class Fixture(val db: AppDatabase, val root: File) {
        val staging = File(root, "staging").apply { mkdir() }
        val indices = File(root, "indices").apply { mkdir() }
        val privateFiles = File(root, "files").apply { mkdir() }
        val restorer = CatalogueRestorer(db, "test", privateFiles)
    }
    private fun withDb(block: suspend Fixture.() -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "catalogue-restore-test-").toFile()
        try { runBlocking { withTimeout(90000) { Fixture(db, root).block() } } }
        finally { db.close(); root.deleteRecursively() }
    }

    /** Small synthetic fixtures only; production uses the paged Room exporter. */
    private fun stage(snapshot: LibrarySnapshot, parent: File): CataloguePages.Staged {
        val json = JSONObject(BackupCodec.toJson(snapshot, "test", 0))
        val pages = Section.entries.filter { it != Section.ORIGINALS }.flatMap { section ->
            val array = json.optJSONArray(section.wire)
            val rows = (0 until (array?.length() ?: 0)).map { CatalogueRows.row(section, array!!.getJSONObject(it)) }
                .sortedBy { it.key }
            CataloguePages.partition(section, rows.asSequence()).toList()
        }
        val manifest = CataloguePages.encodeManifest(pages.map { it.reference })
        val content = pages.associateBy { it.reference.name }
        return CataloguePages.stage(manifest, CataloguePages.hash(manifest), parent) {
            content.getValue(it.name).bytes.inputStream()
        }
    }

    private suspend fun Fixture.victim(): Pair<BookEntity, File> {
        val file = File(privateFiles, "books/victim/original.epub").apply { parentFile!!.mkdirs(); writeText("original privado sintético") }
        val book = book(9999).copy(id = "victim", localPath = file.absolutePath,
            fileName = file.name, sizeBytes = file.length(), contentHash = sha(file.readBytes()))
        db.backupDao().insertBooksIgnore(listOf(book))
        db.backupDao().insertAnnotationsIgnore(listOf(AnnotationEntity("victim-note", book.id, "chapter:1", "Cita", "Conservar", "NOTE", 1, 1, 1)))
        db.backupDao().insertPositionReplace(ReadingPositionEntity(book.id, "chapter:1", 0.4f, 20))
        return book to file
    }

    @Test fun crossPageIdentitiesPreserveLocalCopiesHierarchyNotesAndConflictsIdempotently() = withDb {
        val file = File(privateFiles, "books/local/original.epub").apply { parentFile!!.mkdirs(); writeText("copia existente") }
        val sameHash = sha(file.readBytes())
        val local = book(600).copy(id = "local", contentHash = sameHash, sizeBytes = file.length(), localPath = file.absolutePath)
        val dao = db.backupDao()
        dao.insertBooksIgnore(listOf(local))
        dao.insertCategoriesIgnore(listOf(CategoryEntity("local-root", "Historia")))
        dao.insertTagsIgnore(listOf(TagEntity("local-tag", "CLÁSICOS")))
        dao.insertAnnotationsIgnore(listOf(AnnotationEntity("shared-note", local.id, "chapter:1", "Cita", "Texto local", "NOTE", 1, 1, 10)))
        dao.insertVersionsIgnore(listOf(AnnotationVersionEntity("existing-version", "shared-note", "Anterior local", 2, 5)))
        dao.insertPositionReplace(ReadingPositionEntity(local.id, "chapter:8", 0.8f, 30))
        db.synopsisDao().save(BookSynopsisEntity(local.id, "Argumento del propietario", "user", 1, true))
        val incoming = snapshot().let { base -> base.copy(
            books = base.books.dropLast(1) + base.books.last().copy(contentHash = sameHash, sizeBytes = file.length()),
            categories = listOf(CategoryEntity("a-child", "Subcategoría", "z-remote-root")) +
                (0..256).map { CategoryEntity("m-$it", "Categoría $it") } + CategoryEntity("z-remote-root", " historia "),
            tags = listOf(TagEntity("remote-tag-1", "Clásicos"), TagEntity("remote-tag-2", " clásicos ")),
            collections = listOf(CollectionEntity("collection", "Colección", 1)),
            bookCategories = listOf(BookCategoryCrossRef("remote-600", "a-child")),
            bookTags = listOf(BookTagCrossRef("remote-600", "remote-tag-1"), BookTagCrossRef("remote-1", "remote-tag-2")),
            collectionBooks = listOf(CollectionBookCrossRef("collection", "remote-600")),
            annotations = listOf(AnnotationEntity("shared-note", "remote-600", "chapter:1", "Cita", "Texto remoto", "NOTE", 3, 1, 20),
                AnnotationEntity("unbound", null, null, "", "Nota sin libro", "NOTE", 1, 1, 1)),
            versions = listOf(AnnotationVersionEntity("incoming-version", "shared-note", "Anterior remoto", 4, 9)),
            positions = listOf(ReadingPositionEntity("remote-600", "chapter:2", 0.2f, 20)),
            synopses = listOf(BookSynopsisEntity("remote-600", "Argumento importado", MetadataReconciler.IMPORTED_SYNOPSIS_PROVIDER, 100, true))
        ) }
        stage(incoming, staging).use { prepared ->
            assertTrue(prepared.manifest.references.count { it.section == Section.BOOKS } > 1)
            val result = restorer.restoreMetadata(prepared, indices)
            assertEquals(600L, result.booksRestored)
            assertEquals(601, dao.booksAll().size)
            assertEquals(local.localPath, db.bookDao().findById(local.id)!!.localPath)
            assertEquals("copia existente", file.readText())
            assertEquals("local-root", dao.categoriesByIds(listOf("a-child")).single().parentId)
            assertEquals(setOf("local-tag"), dao.bookTagPairs().map { it.tagId }.toSet())
            assertEquals("local", dao.collectionBookPairs().single().bookId)
            assertEquals("local", dao.annotationsByIds(listOf("shared-note")).single().bookId)
            assertEquals("Texto remoto", dao.annotationsByIds(listOf("shared-note")).single().body)
            assertEquals(setOf("Anterior local", "Anterior remoto", "Texto local"), dao.versionsAll().map { it.body }.toSet())
            assertEquals("chapter:8", dao.positionFor(local.id)!!.locator)
            assertEquals("Argumento del propietario", db.synopsisDao().byBook(local.id)!!.text)
            assertEquals(0L, restorer.restoreMetadata(prepared, indices).booksRestored)
            assertEquals(3, dao.versionsAll().size)
        }
        assertEquals(0, indices.listFiles()!!.size)
    }

    @Test fun staleBookDataAndItsVersionsAreFilteredAcrossPagesByTombstone() = withDb {
        val base = snapshot()
        db.backupDao().saveDeletedBook(DeletedBookEntity(book(0).contentHash, 10))
        val incoming = base.copy(
            annotations = listOf(AnnotationEntity("stale-note", "remote-0", null, "", "No resucitar", "NOTE", 1, 1, 1)),
            versions = listOf(AnnotationVersionEntity("stale-version", "stale-note", "Anterior", 1, 1)),
            positions = listOf(ReadingPositionEntity("remote-0", "chapter:1", 0.5f, 1)))
        stage(incoming, staging).use { assertEquals(600L, restorer.restoreMetadata(it, indices).booksRestored) }
        assertNull(db.bookDao().findByHash(book(0).contentHash))
        assertTrue(db.backupDao().annotationsAll().isEmpty())
        assertTrue(db.backupDao().versionsAll().isEmpty())
        assertTrue(db.backupDao().positionsAll().isEmpty())
        assertEquals(10L, db.backupDao().deletedBook(book(0).contentHash)!!.deletedAt)
    }

    @Test fun repeatedBookUuidAcrossPagesFailsBeforeChangingDestination() = withDb {
        val base = snapshot()
        val incoming = base.copy(books = base.books.dropLast(1) + base.books.last().copy(id = base.books.first().id))
        stage(incoming, staging).use { prepared ->
            try { restorer.restoreMetadata(prepared, indices); fail("Duplicate UUID accepted") }
            catch (_: SQLiteConstraintException) { }
        }
        assertTrue(db.backupDao().booksAll().isEmpty())
        assertEquals(0, indices.listFiles()!!.size)
    }

    @Test fun lateMissingRelationRollsBackBooksTombstoneAndPrivateFileRemoval() = withDb {
        val (victim, file) = victim()
        val before = BackupManager(db, "test").exportJson(0)
        val incoming = snapshot().copy(deletedBooks = listOf(DeletedBookEntity(victim.contentHash, 10)),
            versions = listOf(AnnotationVersionEntity("broken", "missing-note", "No perder", 1, 1)))
        stage(incoming, staging).use { prepared ->
            try { restorer.restoreMetadata(prepared, indices); fail("Missing note accepted") }
            catch (e: IllegalArgumentException) { assertTrue(e.message!!.contains("anotación inexistente")) }
        }
        assertEquals(before, BackupManager(db, "test").exportJson(0))
        assertEquals("original privado sintético", file.readText())
        assertEquals(0, indices.listFiles()!!.size)
    }

    @Test fun lateLocalCorruptionOrCancellationRollsBackEveryEarlierPageAndFileEffect() = withDb {
        val (victim, file) = victim()
        val before = BackupManager(db, "test").exportJson(0)
        val incoming = snapshot().copy(deletedBooks = listOf(DeletedBookEntity(victim.contentHash, 10)))
        for (cancel in listOf(false, true)) {
            stage(incoming, staging).use { prepared ->
                var injected = false
                try {
                    restorer.restoreMetadata(prepared, indices) { section, _ ->
                        if (!injected && section == Section.BOOKS) {
                            injected = true
                            if (cancel) throw CancellationException("test pause")
                            val last = prepared.manifest.references.last { it.section == Section.BOOKS }
                            val directory = staging.listFiles()!!.single { it.isDirectory }
                            val late = File(directory, last.name)
                            late.writeBytes(late.readBytes().apply { this[lastIndex] = 0 })
                        }
                    }
                    fail("Late failure ignored")
                } catch (e: CancellationException) { assertTrue(cancel) }
                catch (e: IllegalArgumentException) {
                    assertFalse(cancel)
                    assertTrue(e.message!!.contains("Página de catálogo no verificada"))
                }
                assertTrue(injected)
            }
            assertEquals(before, BackupManager(db, "test").exportJson(0))
            assertEquals("original privado sintético", file.readText())
            assertEquals(0, indices.listFiles()!!.size)
        }
    }

    @Test fun existingVersionUuidCannotSilentlyDiscardDifferentIncomingText() = withDb {
        db.backupDao().insertAnnotationsIgnore(listOf(AnnotationEntity("note", null, null, "", "Nota", "NOTE", 1, 1, 1)))
        db.backupDao().insertVersionsIgnore(listOf(AnnotationVersionEntity("same-version", "note", "Local", 1, 1)))
        val before = BackupManager(db, "test").exportJson(0)
        val incoming = snapshot().copy(versions = listOf(AnnotationVersionEntity("same-version", "note", "Remota distinta", 1, 1)))
        stage(incoming, staging).use { prepared ->
            try { restorer.restoreMetadata(prepared, indices); fail("Version UUID collision ignored") }
            catch (e: IllegalArgumentException) { assertTrue(e.message!!.contains("versión distinta")) }
        }
        assertEquals(before, BackupManager(db, "test").exportJson(0))
    }

    @Test fun successfulGlobalCommitRetiresOnlyTheDeletedOwnedCopy() = withDb {
        val (victim, file) = victim()
        val sibling = File(file.parentFile, "keep.txt").apply { writeText("otra información") }
        val external = File(root, "external.epub").apply { writeBytes(file.readBytes()) }
        stage(snapshot(1).copy(deletedBooks = listOf(DeletedBookEntity(victim.contentHash, 10))), staging).use {
            assertEquals(1L, restorer.restoreMetadata(it, indices).booksRestored)
        }
        assertNull(db.bookDao().findById(victim.id))
        assertFalse(file.exists())
        assertTrue(sibling.isFile)
        assertTrue(external.isFile)
        assertEquals(10L, db.backupDao().deletedBook(victim.contentHash)!!.deletedAt)
        assertEquals(0, indices.listFiles()!!.size)
    }
}
