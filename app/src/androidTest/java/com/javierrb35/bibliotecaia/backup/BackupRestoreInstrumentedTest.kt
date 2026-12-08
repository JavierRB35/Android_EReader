package com.javierrb35.bibliotecaia.backup

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.data.AnnotationEntity
import com.javierrb35.bibliotecaia.data.AnnotationVersionEntity
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.BookCategoryCrossRef
import com.javierrb35.bibliotecaia.data.BookEntity
import com.javierrb35.bibliotecaia.data.BookFormat
import com.javierrb35.bibliotecaia.data.CategoryEntity
import com.javierrb35.bibliotecaia.data.ReadingPositionEntity
import com.javierrb35.bibliotecaia.data.ReadingStatus
import com.javierrb35.bibliotecaia.data.TagEntity
import com.javierrb35.bibliotecaia.data.BookTagCrossRef
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Device/emulator contract: real Room transaction, no mocks or network. */
@RunWith(AndroidJUnit4::class)
class BackupRestoreInstrumentedTest {

    @Test fun smallImportDoesNotReadUnrelatedBooksNotesOrVersions() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val queries = java.util.concurrent.CopyOnWriteArrayList<String>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .setQueryCallback(androidx.room.RoomDatabase.QueryCallback { sql, _ -> queries.add(sql) },
                java.util.concurrent.Executor { it.run() }).build()
        try { runBlocking {
            val dao = db.backupDao()
            dao.insertBooksIgnore((0 until 3000).map { index ->
                book("unrelated-$index").copy(contentHash = index.toString(16).padStart(64, '0'))
            })
            dao.insertBooksIgnore(listOf(book("local-book", "/offline/original.epub")))
            dao.insertAnnotationsIgnore(listOf(AnnotationEntity("unrelated-note", "unrelated-1", "chapter:1",
                "Texto", "Conservar íntegra", "NOTE", 1, 1, 10)))
            dao.insertVersionsIgnore(listOf(AnnotationVersionEntity("unrelated-version", "unrelated-note",
                "Conservar versión", 1, 5)))
            queries.clear()
            val manager = BackupManager(db, "test")
            manager.restoreJson(BackupCodec.toJson(snapshot(), "test", 123), synchronize = true)
            val restoreQueries = queries.toList()
            val globalRead = Regex("(?is)^\\s*SELECT\\s+\\*\\s+FROM\\s+(books|annotations|annotation_versions|deleted_books)\\s*;?\\s*$")
            assertFalse("Small import scanned unrelated entities: $restoreQueries",
                restoreQueries.any(globalRead::matches))
            assertEquals("/offline/original.epub", db.bookDao().findById("local-book")!!.localPath)
            assertEquals("local-book", dao.annotationsByIds(listOf("note-1")).single().bookId)
            assertEquals("Conservar íntegra", dao.annotationsByIds(listOf("unrelated-note")).single().body)
            assertEquals("Conservar versión", dao.versionsForAnnotations(listOf("unrelated-note")).single().body)
            assertEquals(3001, dao.booksAll().size)
            assertEquals("chapter:2", dao.positionFor("local-book")!!.locator)

            // Existing annotations can receive a version even when the incoming
            // snapshot has no book or annotation rows; bounded lookup must retain this contract.
            val versionOnly = snapshot().copy(books = emptyList(), categories = emptyList(), tags = emptyList(),
                bookCategories = emptyList(), bookTags = emptyList(), annotations = emptyList(), positions = emptyList(),
                versions = listOf(AnnotationVersionEntity("additional-version", "unrelated-note", "Otra versión", 1, 11)))
            manager.restoreJson(BackupCodec.toJson(versionOnly, "test", 124))
            assertEquals(2, dao.versionsForAnnotations(listOf("unrelated-note")).size)
        } } finally { db.close() }
    }

    @Test fun importOverSqlParameterLimitKeepsIdentityChecksAndRollsBackCollisions() = withDb { db ->
        runBlocking {
            val incoming = (0 until 1001).map { index ->
                book("page-$index").copy(contentHash = index.toString(16).padStart(64, '0'))
            }
            val base = snapshot().copy(books = incoming, categories = emptyList(), tags = emptyList(),
                bookCategories = emptyList(), bookTags = emptyList(), annotations = emptyList(),
                versions = emptyList(), positions = emptyList())
            val manager = BackupManager(db, "test")
            assertEquals(1001, manager.restoreJson(BackupCodec.toJson(base, "test", 1)).booksRestored)
            assertEquals(0, manager.restoreJson(BackupCodec.toJson(base, "test", 2)).booksRestored)
            val collision = base.copy(books = listOf(
                book("new-before-conflict").copy(contentHash = "e".repeat(64)),
                incoming.last().copy(contentHash = "f".repeat(64))))
            try {
                manager.restoreJson(BackupCodec.toJson(collision, "test", 3))
                fail("Different edition with same ID must be rejected")
            } catch (_: IllegalArgumentException) { }
            assertNull(db.bookDao().findById("new-before-conflict"))
            assertEquals(incoming.last().contentHash, db.bookDao().findById(incoming.last().id)!!.contentHash)
            assertEquals(1001, db.backupDao().booksAll().size)
        }
    }

    private fun book(id: String, path: String = "") = BookEntity(
        id = id, title = "Don Quijote", authors = null,
        format = BookFormat.EPUB, fileName = "quijote.epub",
        localPath = path, contentHash = "same-verified-content-hash",
        sizeBytes = 567, addedAt = 100, progress = 0.10f,
    )
    private fun snapshot(): LibrarySnapshot = LibrarySnapshot(
        books = listOf(book("remote-book")),
        categories = listOf(CategoryEntity("remote-category", "Novela")),
        tags = listOf(TagEntity("remote-tag", "Clásicos")),
        collections = emptyList(),
        bookCategories = listOf(BookCategoryCrossRef("remote-book", "remote-category")),
        bookTags = listOf(BookTagCrossRef("remote-book", "remote-tag")),
        collectionBooks = emptyList(),
        annotations = listOf(AnnotationEntity("note-1", "remote-book", "chapter:1",
            "En un lugar", "Nota original", "NOTE", 1, 1, 10)),
        versions = listOf(AnnotationVersionEntity("version-1", "note-1",
            "Nota anterior", 1, 5)),
        positions = listOf(ReadingPositionEntity("remote-book", "chapter:2", 0.75f, 20)),
    )

    private inline fun withDb(block: (AppDatabase) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try { block(db) } finally { db.close() }
    }

    @Test fun existingBookHashPreservesLocalFileAndRestoresNoteAndPosition() = withDb { db ->
        runBlocking {
            val dao = db.backupDao()
            val original = book("local-book", "/real/offline/book.epub")
            db.bookDao().insert(original)
            dao.insertCategoriesIgnore(listOf(CategoryEntity("local-category", "Novela")))
            dao.insertTagsIgnore(listOf(TagEntity("local-tag", "Clásicos")))
            val manager = BackupManager(db, "0.1.0")
            val json = BackupCodec.toJson(snapshot(), "0.1.0", 123)

            val report = manager.restoreJson(json)
            assertEquals(0, report.booksRestored)
            assertEquals(1, report.booksSkipped)
            assertEquals(0, report.categoriesRestored)
            assertEquals(0, report.tagsRestored)
            assertEquals(1, report.annotationsRestored)
            assertEquals(1, report.positionsUpdated)

            val restoredBook = dao.booksAll().single()
            assertEquals("local-book", restoredBook.id)
            assertEquals(original.localPath, restoredBook.localPath)
            assertEquals(0.75f, restoredBook.progress, 0f)
            assertEquals("local-book", dao.annotationsAll().single().bookId)
            assertEquals("local-book", dao.positionsAll().single().bookId)
            assertEquals(1, dao.versionsAll().size)
            assertEquals("local-category", dao.bookCategoryPairs().single().categoryId)
            assertEquals("local-tag", dao.bookTagPairs().single().tagId)

            // Idempotent: reimporting the same JSON makes no new changes.
            val again = manager.restoreJson(json)
            assertEquals(0, again.booksRestored)
            assertEquals(0, again.annotationsRestored)
            assertEquals(0, again.positionsUpdated)
            assertEquals(0, again.categoriesRestored)
            assertEquals(0, again.tagsRestored)
            assertEquals(1, dao.annotationsAll().size)
            assertEquals(1, dao.versionsAll().size)
        }
    }

    @Test fun syncUpdatesNotesAndTombstonesAndBackwardPositionsWithoutReplacingLocalPath() = withDb { db ->
        runBlocking {
            val original = book("local-book", "/real/offline/book.epub")
            db.bookDao().insert(original)
            val manager = BackupManager(db, "0.1.0")
            val initial = snapshot()
            manager.restoreJson(BackupCodec.toJson(initial, "0.1.0", 1), synchronize = true)
            val edited = initial.copy(
                annotations = listOf(initial.annotations.single().copy(body = "Editado", updatedAt = 30)),
                positions = listOf(ReadingPositionEntity("remote-book", "chapter:1", .25f, 31)))
            manager.restoreJson(BackupCodec.toJson(edited, "0.1.0", 2), synchronize = true)
            assertEquals("Editado", db.backupDao().annotationsAll().single().body)
            assertEquals(.25f, db.backupDao().positionsAll().single().progress, 0f)
            val removed = edited.copy(annotations = listOf(edited.annotations.single().copy(
                updatedAt = 40, deletedAt = 40)))
            manager.restoreJson(BackupCodec.toJson(removed, "0.1.0", 3), synchronize = true)
            manager.restoreJson(BackupCodec.toJson(initial, "0.1.0", 1), synchronize = true)
            assertEquals(40L, db.backupDao().annotationsAll().single().deletedAt)
            assertEquals(.25f, db.backupDao().positionsAll().single().progress, 0f)
            assertEquals(original.localPath, db.bookDao().findById("local-book")!!.localPath)
        }
    }

    @Test fun concurrentOfflineAnnotationEditsConvergeAndPreserveBothTexts() = withDb { dbA ->
        withDb { dbB ->
            runBlocking {
                val baseBook = book("shared-book", "/offline/quijote.epub")
                val baseNote = AnnotationEntity("note-conflict", "shared-book", "chapter:1",
                    "En un lugar", "Texto común", "NOTE", 1, 10L, 10L)
                val baseSnapshot = LibrarySnapshot(
                    books = listOf(baseBook),
                    categories = emptyList(), tags = emptyList(), collections = emptyList(),
                    bookCategories = emptyList(), bookTags = emptyList(), collectionBooks = emptyList(),
                    annotations = listOf(baseNote),
                    versions = emptyList(),
                    positions = emptyList(),
                )
                val mgrA = BackupManager(dbA, "0.1.0")
                val mgrB = BackupManager(dbB, "0.1.0")
                val baseJson = BackupCodec.toJson(baseSnapshot, "0.1.0", 10L)
                mgrA.restoreJson(baseJson, synchronize = true)
                mgrB.restoreJson(baseJson, synchronize = true)

                // Both devices edit the exact same note offline without seeing each other.
                val repoA = com.javierrb35.bibliotecaia.data.ReadingRepository(dbA)
                val repoB = com.javierrb35.bibliotecaia.data.ReadingRepository(dbB)
                repoA.editAnnotation("note-conflict", 10L, "Edición dispositivo A", 1)
                repoB.editAnnotation("note-conflict", 10L, "Edición dispositivo B", 2)
                // Force deterministic newer timestamp on B while preserving A's divergent body.
                val editedA = dbA.readingDao().annotation("note-conflict")!!.copy(updatedAt = 100L)
                val editedB = dbB.readingDao().annotation("note-conflict")!!.copy(updatedAt = 200L)
                dbA.readingDao().updateAnnotation(editedA)
                dbB.readingDao().updateAnnotation(editedB)

                val exportA = mgrA.exportJson(300L)
                val exportB = mgrB.exportJson(300L)
                mgrA.restoreJson(exportB, synchronize = true)
                mgrB.restoreJson(exportA, synchronize = true)

                // Both devices must converge to the exact same live note and retain A's losing edit.
                val finalA = dbA.readingDao().annotation("note-conflict")!!
                val finalB = dbB.readingDao().annotation("note-conflict")!!
                assertEquals("Edición dispositivo B", finalA.body)
                assertEquals(finalA.body, finalB.body)
                assertEquals(finalA.updatedAt, finalB.updatedAt)

                val versionsA = dbA.readingDao().versions("note-conflict").map { it.body }.toSet()
                val versionsB = dbB.readingDao().versions("note-conflict").map { it.body }.toSet()
                assertTrue(versionsA.containsAll(setOf("Texto común", "Edición dispositivo A")))
                assertEquals(versionsA, versionsB)

                // Idempotent: re-syncing does not duplicate conflict versions.
                val beforeCount = dbA.readingDao().versions("note-conflict").size
                mgrA.restoreJson(exportB, synchronize = true)
                assertEquals(beforeCount, dbA.readingDao().versions("note-conflict").size)
            }
        }
    }

    @Test fun readingStatusesMergeByHashAndVersionWithoutReplacingOtherFields() = withDb { db ->
        runBlocking {
            val original = book("local-book", "/offline/book.epub").copy(
                favorite = true, readingStatus = ReadingStatus.FINISHED)
            db.bookDao().insert(original)
            val manager = BackupManager(db, "0.1.0")
            val base = snapshot()
            val wanted = base.books.single().copy(readingStatus = ReadingStatus.WANT_TO_READ, readingStatusUpdatedAt = 100L)
            manager.restoreJson(BackupCodec.toJson(base.copy(books = listOf(wanted)), "0.1.0", 1), synchronize = true)
            val updated = db.bookDao().findById(original.id)!!
            assertEquals(ReadingStatus.WANT_TO_READ, updated.readingStatus)
            assertEquals(100L, updated.readingStatusUpdatedAt)
            assertEquals(original.localPath, updated.localPath)
            // Independent actions must never write the stale BookEntity captured before sync.
            db.bookDao().setLocalPath(original.id, original.contentHash, "/offline/new.epub")
            db.bookDao().toggleFavorite(original.id)
            db.bookDao().setBibliographicMetadata(original.id, "Título editado", "Autor")
            val edited = db.bookDao().findById(original.id)!!
            assertEquals(ReadingStatus.WANT_TO_READ, edited.readingStatus)
            assertEquals(100L, edited.readingStatusUpdatedAt)
            assertEquals("/offline/new.epub", edited.localPath)
            assertFalse(edited.favorite)
            assertEquals("Título editado", edited.title)
            assertEquals(.75f, edited.progress, 0f)
            assertTrue(updated.favorite)
            assertEquals(.75f, updated.progress, 0f)
            assertEquals(1, db.backupDao().annotationsAll().size)
            // Older or unversioned copies must not replace the new status.
            manager.restoreJson(BackupCodec.toJson(base, "0.1.0", 999), synchronize = true)
            assertEquals(ReadingStatus.WANT_TO_READ, db.bookDao().findById(original.id)!!.readingStatus)
            db.readingDao().markOpened(original.id, 101L)
            assertEquals(ReadingStatus.READING, db.bookDao().findById(original.id)!!.readingStatus)
            assertEquals(101L, db.bookDao().findById(original.id)!!.readingStatusUpdatedAt)
            db.readingDao().setReadingStatus(original.id, "FINISHED", 102L)
            db.readingDao().updateBookProgress(original.id, .5f, 103L)
            assertEquals(ReadingStatus.FINISHED, db.bookDao().findById(original.id)!!.readingStatus)
            assertEquals(102L, db.bookDao().findById(original.id)!!.readingStatusUpdatedAt)
            db.readingDao().setReadingStatus(original.id, "WANT_TO_READ", 104L)
            db.readingDao().updateBookProgress(original.id, .6f, 105L)
            assertEquals(ReadingStatus.READING, db.bookDao().findById(original.id)!!.readingStatus)
            assertEquals(105L, db.bookDao().findById(original.id)!!.readingStatusUpdatedAt)
            // Restore a new, explicit state even from a portable backup, not only peer sync.
            val abandoned = wanted.copy(readingStatus = ReadingStatus.ABANDONED, readingStatusUpdatedAt = 106L)
            manager.restoreJson(BackupCodec.toJson(base.copy(books = listOf(abandoned)), "0.1.0", 1))
            assertEquals(ReadingStatus.ABANDONED, db.bookDao().findById(original.id)!!.readingStatus)
            db.readingDao().markOpened(original.id, 107L)
            assertEquals(106L, db.bookDao().findById(original.id)!!.readingStatusUpdatedAt)
        }
    }

    @Test fun equalTimestampReadingStatusConvergesRegardlessOfOrder() = withDb { dbA ->
        withDb { dbB ->
            runBlocking {
                val snapshot = snapshot()
                val original = snapshot.books.single()
                dbA.bookDao().insert(original.copy(readingStatus = ReadingStatus.FINISHED, readingStatusUpdatedAt = 10L))
                dbB.bookDao().insert(original.copy(readingStatus = ReadingStatus.WANT_TO_READ, readingStatusUpdatedAt = 10L))
                val a = BackupManager(dbA, "0.1.0")
                val b = BackupManager(dbB, "0.1.0")
                val aJson = a.exportJson(20L)
                val bJson = b.exportJson(20L)
                a.restoreJson(bJson, synchronize = true)
                b.restoreJson(aJson, synchronize = true)
                assertEquals(ReadingStatus.WANT_TO_READ, dbA.bookDao().findById(original.id)!!.readingStatus)
                assertEquals(ReadingStatus.WANT_TO_READ, dbB.bookDao().findById(original.id)!!.readingStatus)
            }
        }
    }

    @Test fun migration7To8PreservesHistoricalStatusesAndLocalData() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ctx = instrumentation.targetContext
        val name = "status-migration-" + java.util.UUID.randomUUID() + ".db"
        val schema = org.json.JSONObject(
            instrumentation.context.assets.open("com.javierrb35.bibliotecaia.data.AppDatabase/7.json")
                .bufferedReader().use { it.readText() }).getJSONObject("database")
        val path = ctx.getDatabasePath(name)
        path.parentFile?.mkdirs()
        try {
            android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(path, null).use { sql ->
                val entities = schema.getJSONArray("entities")
                for (i in 0 until entities.length()) {
                    val entity = entities.getJSONObject(i)
                    val table = entity.getString("tableName")
                    sql.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                    val indices = entity.getJSONArray("indices")
                    for (j in 0 until indices.length()) sql.execSQL(
                        indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                }
                val setup = schema.getJSONArray("setupQueries")
                for (i in 0 until setup.length()) sql.execSQL(setup.getString(i))
                for ((i, status) in listOf("PENDING", "READING", "FINISHED", "ABANDONED").withIndex()) {
                    sql.execSQL("INSERT INTO books (id,title,format,fileName,localPath,contentHash,sizeBytes,addedAt,readingStatus,favorite,progress) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                        arrayOf("b$i", "Libro $i", "EPUB", "libro.epub", "/offline/$i", "hash$i", 10L, 1L, status, 1, .25f))
                }
                sql.version = 7
            }
            val migrated = Room.databaseBuilder(ctx, AppDatabase::class.java, name)
                .addMigrations(AppDatabase.MIGRATION_7_8, AppDatabase.MIGRATION_8_9, AppDatabase.MIGRATION_9_10, AppDatabase.MIGRATION_10_11).build()
            try {
                val rows = migrated.backupDao().booksAll().sortedBy { it.id }
                assertEquals(listOf("PENDING","READING","FINISHED","ABANDONED"),
                    rows.map { it.readingStatus.name })
                assertTrue(rows.all { it.readingStatusUpdatedAt == 0L && it.favorite && it.progress == .25f })
                assertTrue(rows.all { it.originalPublicationYear == null && it.publicationYear == null && !it.publicationYearChecked })
                assertEquals(listOf("/offline/0","/offline/1","/offline/2","/offline/3"), rows.map { it.localPath })
                migrated.readingDao().setReadingStatus("b0", "WANT_TO_READ", 200L)
                assertEquals("WANT_TO_READ", migrated.bookDao().findById("b0")!!.readingStatus.name)
            } finally { migrated.close() }
        } finally { ctx.deleteDatabase(name) }
    }

    @Test fun publicationYearsSurviveMetadataSyncAndOldSnapshots() = withDb { db ->
        runBlocking {
            val original = book("local-book", "/offline/book.epub").copy(
                favorite = true, readingStatus = ReadingStatus.FINISHED)
            db.bookDao().insert(original)
            val manager = BackupManager(db, "0.1.0")
            val base = snapshot()
            val dated = base.books.single().copy(originalPublicationYear = 1605,
                publicationYear = 2024, publicationYearChecked = true)
            manager.restoreJson(BackupCodec.toJson(base.copy(books = listOf(dated)), "0.1.0", 1), synchronize = true)
            val updated = db.bookDao().findById(original.id)!!
            assertEquals(1605, updated.originalPublicationYear)
            assertEquals(2024, updated.publicationYear)
            assertTrue(updated.publicationYearChecked)
            manager.restoreJson(BackupCodec.toJson(base, "0.1.0", 2), synchronize = true)
            val restored = db.bookDao().findById(original.id)!!
            assertEquals(1605, restored.originalPublicationYear)
            assertEquals(2024, restored.publicationYear)
            assertEquals(original.localPath, restored.localPath)
            assertEquals(original.readingStatus, restored.readingStatus)
            assertTrue(restored.favorite)
            assertEquals(.75f, restored.progress, 0f)
            assertEquals(1, db.backupDao().annotationsAll().size)
        }
    }

    @Test fun brokenReferenceRollsBackEntireRestore() = withDb { db ->
        runBlocking {
            val incomplete = snapshot().copy(
                categories = emptyList(),
                bookCategories = listOf(BookCategoryCrossRef("remote-book", "unknown-category")),
            )
            val json = BackupCodec.toJson(incomplete, "0.1.0", 22)
            try {
                BackupManager(db, "0.1.0").restoreJson(json)
                fail("Expected all-or-nothing failure")
            } catch (expected: IllegalArgumentException) {
                assertTrue(expected.message!!.contains("categoría"))
            }
            assertTrue(db.backupDao().booksAll().isEmpty())
            assertTrue(db.backupDao().annotationsAll().isEmpty())
            assertTrue(db.backupDao().positionsAll().isEmpty())
        }
    }
}
