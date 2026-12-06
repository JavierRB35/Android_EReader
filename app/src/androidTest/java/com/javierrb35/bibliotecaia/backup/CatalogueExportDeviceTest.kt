package com.javierrb35.bibliotecaia.backup

import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.backup.CataloguePages.Section
import com.javierrb35.bibliotecaia.data.*
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CatalogueExportDeviceTest {
    private fun book(index: Int) = BookEntity(
        id = "book-" + index.toString().padStart(6, '0'), title = "Título íntegro $index",
        authors = "Autora ñ", format = if (index == 0) BookFormat.PDF else BookFormat.EPUB,
        fileName = "original-$index." + if (index == 0) "pdf" else "epub",
        localPath = "/private/local-only/$index", contentHash = index.toString(16).padStart(64, '0'),
        sizeBytes = 512 + index.toLong(), addedAt = 123456L, lastOpenedAt = 234567L,
        readingStatus = ReadingStatus.READING, favorite = true, progress = 0.27f,
        readingStatusUpdatedAt = 345678L, originalPublicationYear = 1900,
        publicationYear = 2020, publicationYearChecked = true)

    private fun withDb(block: suspend (AppDatabase, File, CopyOnWriteArrayList<String>) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val queries = CopyOnWriteArrayList<String>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .setQueryCallback(RoomDatabase.QueryCallback { sql, _ -> queries.add(sql) }, Executor { it.run() }).build()
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "catalogue-export-test-").toFile()
        try { runBlocking { withTimeout(90000) { block(db, root, queries) } } }
        finally { db.close(); root.deleteRecursively() }
    }

    private suspend fun seed(db: AppDatabase) {
        val dao = db.backupDao()
        val books = (0..1000).map(::book)
        dao.insertBooksIgnore(books)
        dao.insertCategoriesIgnore(listOf(CategoryEntity("", "Histórica sin ID"),
            CategoryEntity("parent", "Padre"), CategoryEntity("child", "Hija", "parent", 7)))
        // UTF-8 order of these IDs differs from Kotlin's UTF-16 order.
        dao.insertTagsIgnore(listOf(TagEntity("\uE000", "Etiqueta BMP"), TagEntity("📚", "Etiqueta suplementaria")))
        dao.insertCollectionsIgnore(listOf(CollectionEntity("collection", "Colección", 12)))
        dao.insertBookCategoriesIgnore(books.map { BookCategoryCrossRef(it.id, "child") })
        dao.insertBookTagsIgnore(books.flatMap { listOf(BookTagCrossRef(it.id, "\uE000"), BookTagCrossRef(it.id, "📚")) })
        dao.insertCollectionBooksIgnore(books.map { CollectionBookCrossRef("collection", it.id) })
        dao.insertAnnotationsIgnore(books.mapIndexed { i, b -> AnnotationEntity(
            "note-$i", if (i == 0) null else b.id, "chapter:2", "Cita exacta", "Reflexión 日本語 📚 $i",
            "NOTE", 7, 11, 12, if (i % 7 == 0) 13L else null) })
        dao.insertVersionsIgnore(books.mapIndexed { i, _ -> AnnotationVersionEntity(
            "version-$i", "note-$i", "Versión anterior $i", 9, 10) })
        books.forEach { dao.insertPositionReplace(ReadingPositionEntity(it.id, "chapter:2", 0.27f, 20)) }
        db.synopsisDao().insertIgnore(books.map { BookSynopsisEntity(it.id, "Argumento completo", "metadata", 30, true) })
        db.classificationDao().insertIgnore(books.map { BookClassificationEntity(it.id,
            BookClassificationEntity.STATUS_REVIEW, BookClassificationEntity.BASIS_METADATA, "metadata", 31) })
        dao.saveDeletedBook(DeletedBookEntity("f".repeat(64), 100))
        val goal = ReadingGoalSettings(12, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31), 60,
            setOf(LocalDate.of(2026, 1, 5)), deleted = true)
        db.readingAnalyticsEditDao().merge(listOf(ReadingAnalyticsEdit("goal", "GOAL", goal.encode(), 9, "test-device")))
    }

    @Test fun boundedExportMatchesEveryLegacyMetadataFieldAndUsesIndexedQueries() = withDb { db, root, queries ->
        seed(db)
        val expected = JSONObject(BackupManager(db, "test").exportJson(0, includeReadingActivity = false))
        val expectedRows = Section.entries.filter { it != Section.ORIGINALS }.associateWith { section ->
            val array = expected.optJSONArray(section.wire)
            (0 until (array?.length() ?: 0)).associate { i ->
                val value = array!!.getJSONObject(i)
                CatalogueRows.key(CatalogueRows.components(section, value)) to value
            }
        }
        queries.clear()
        var maxRows = 0
        val seen = mutableMapOf<Section, MutableSet<String>>()
        CatalogueExporter(db).prepare(root).use { prepared ->
            val exportQueries = queries.toList()
            assertTrue("No indexed book export query was recorded", exportQueries.any { it.contains("FROM books WHERE contentHash >=") })
            assertFalse(exportQueries.any { it.contains("OFFSET", ignoreCase = true) })
            // Room 2.6.1 InvalidationTracker reads its own modification log
            // without LIMIT after a transaction. It contains table IDs, not
            // library records. Keep every other SELECT * subject to this gate.
            val reads = exportQueries.filter { it.trimStart().startsWith("SELECT * FROM") &&
                !it.contains("FROM room_table_modification_log WHERE") }
            assertTrue("Unbounded export reads: ${reads.filterNot { it.contains("LIMIT") }}",
                reads.all { it.contains("LIMIT") })
            val tables = listOf("books", "categories", "tags", "collections", "deleted_books",
                "book_categories", "book_tags", "collection_books", "annotations", "annotation_versions",
                "reading_positions", "book_synopses", "book_classifications", "reading_analytics_edits")
            tables.forEach { table -> assertTrue("Missing bounded export query for $table",
                reads.any { it.contains("FROM $table WHERE") && it.contains("LIMIT") }) }
            for (ref in prepared.references) {
                assertTrue(ref.bytes <= CataloguePages.MAX_PAGE_BYTES)
                val rows = CataloguePages.decodePage(ref, prepared.open(ref).use { it.readBytes() })
                maxRows = maxOf(maxRows, rows.size)
                // Reuses real legacy entity validation, not just JSON/hash checks.
                CatalogueRows.decode(ref.section, rows)
                rows.forEach { row ->
                    assertTrue(seen.getOrPut(ref.section) { HashSet() }.add(row.key))
                    val old = expectedRows.getValue(ref.section).getValue(row.key)
                    assertEquals(old.keys().asSequence().toSet(), row.value.keys().asSequence().toSet())
                    old.keys().forEach { key -> assertEquals("${ref.section}/$key", old.get(key), row.value.get(key)) }
                }
            }
            assertEquals(CataloguePages.MAX_ROWS, maxRows)
            expectedRows.forEach { (section, rows) -> assertEquals(rows.keys, seen[section].orEmpty()) }
            assertEquals(4, prepared.references.count { it.section == Section.BOOKS })
        }
        assertEquals(0, root.listFiles()!!.size)
        assertEquals("/private/local-only/0", db.bookDao().findById(book(0).id)!!.localPath)

        val plans = listOf(
            "SELECT * FROM books WHERE contentHash >= '0' AND (0 OR contentHash > '0') ORDER BY contentHash LIMIT 32",
            "SELECT * FROM book_tags WHERE (bookId,tagId) >= ('book-000100','x') AND (0 OR (bookId,tagId) > ('book-000100','x')) ORDER BY bookId,tagId LIMIT 32"
        )
        for (sql in plans) {
            val details = mutableListOf<String>()
            db.openHelper.readableDatabase.query("EXPLAIN QUERY PLAN $sql").use { cursor ->
                while (cursor.moveToNext()) details.add(cursor.getString(3))
            }
            assertTrue("Expected indexed keyset lookup: $details", details.any { it.contains("SEARCH") && it.contains("INDEX") })
            assertFalse("No sorting the whole catalogue: $details", details.any { it.contains("TEMP B-TREE") })
        }
    }

    @Test fun cancelledPreparationPreservesDatabaseAndUnrelatedFiles() = withDb { db, root, _ ->
        db.backupDao().insertBooksIgnore((0..1000).map(::book))
        val unrelated = File(root, "keep.txt").apply { writeText("conservar") }
        try {
            CatalogueExporter(db).prepare(root) { throw CancellationException("pause") }.close()
            fail("Expected cancellation")
        } catch (_: CancellationException) { }
        assertEquals(listOf(unrelated), root.listFiles()!!.toList())
        assertEquals("conservar", unrelated.readText())
        assertEquals(1001, db.backupDao().booksAll().size)
    }

    @Test fun concurrentWriteCannotMixGenerationsAcrossPages() = withDb { db, root, _ ->
        db.backupDao().insertBooksIgnore((0..1000).map(::book))
        kotlinx.coroutines.coroutineScope {
            val started = CompletableDeferred<Unit>()
            val writer = async(Dispatchers.IO) {
                started.await()
                db.backupDao().insertBooksIgnore(listOf(book(2000)))
            }
            try {
                CatalogueExporter(db).prepare(root) { started.complete(Unit) }.use { prepared ->
                    assertEquals(1001, prepared.references.filter { it.section == Section.BOOKS }.sumOf { it.count })
                    for (ref in prepared.references.filter { it.section == Section.BOOKS }) {
                        val rows = CataloguePages.decodePage(ref, prepared.open(ref).use { it.readBytes() })
                        assertFalse(rows.any { it.value.getString("id") == book(2000).id })
                    }
                }
                writer.await()
                assertNotNull(db.bookDao().findById(book(2000).id))
            } finally { writer.cancel() }
        }
    }
}
