package com.javierrb35.bibliotecaia.backup

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.data.AnnotationEntity
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.BookEntity
import com.javierrb35.bibliotecaia.data.BookFormat
import com.javierrb35.bibliotecaia.data.ReadingPositionEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

/** Actual SQLite transaction and a portable ZIP with a real local original. */
@RunWith(AndroidJUnit4::class)
class CompleteBackupRestoreInstrumentedTest {
    @Test fun stagedHistoryRestoresMultipageAndRollsBackOnLateCollision() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(ctx.cacheDir, "staged-history-" + System.nanoTime()).apply { mkdirs() }
        val a = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).build()
        try {
            val count = ReadingHistoryBlocks.MAX_ROWS * 2 + 3
            val rows = (0 until count).map { n ->
                com.javierrb35.bibliotecaia.data.ReadingActivityEntity(
                    "event-%06d".format(n), "s", "a".repeat(64), "device-a",
                    1000L + n * 1000L, 2000L + n * 1000L, "UTC", "VISUAL_ESTIMATED")
            }
            a.readingActivityDao().record(rows)
            val original = File(dir, "portable.epub").apply { writeText("verified original") }
            val digest = MessageDigest.getInstance("SHA-256").digest(original.readBytes())
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            val book = BookEntity("portable", "Libro", null, BookFormat.EPUB,
                original.name, original.absolutePath, digest, original.length(), 1)
            a.bookDao().insert(book)
            val json = BackupManager(a, "test").exportJson(0, includeReadingActivity = false)
            val blocks = a.withTransaction {
                CompleteBackupArchive.stageHistory(File(dir, "export")) { after, limit ->
                    a.readingActivityDao().pageAfter(after, limit)
                }
            }
            val zip = File(dir, "complete.zip")
            zip.outputStream().use { CompleteBackupArchive.writeStaged(it, json, listOf(book), blocks) }
            val stage = File(dir, "import").apply { mkdirs() }
            val content = zip.inputStream().use { CompleteBackupArchive.readStaged(it, stage) }
            assertTrue("Partitioned history must not be materialized as one list", content.readingActivity.isEmpty())
            assertEquals(3, content.stagedHistory.size)
            assertEquals(count, content.stagedHistory.sumOf { it.count })
            assertArrayEquals(original.readBytes(), content.staged.getValue(CompleteBackupArchive.entryName(book.id)).readBytes())

            // A collision in the final page must roll back earlier pages and
            // all metadata, not merely reject the last batch.
            val collision = rows.last().copy(endMs = rows.last().endMs + 1)
            b.readingActivityDao().record(listOf(collision))
            val manager = BackupManager(b, "test")
            try {
                manager.restoreArchive(content)
                fail("Late conflicting event must abort the complete restore")
            } catch (_: IllegalStateException) {}
            assertEquals(listOf(collision), b.readingActivityDao().all())
            assertTrue(b.backupDao().booksAll().isEmpty())
            b.openHelper.writableDatabase.execSQL("DELETE FROM reading_activity WHERE id = ?", arrayOf(collision.id))
            // A changed staged file must also roll back everything.
            val last = content.stagedHistory.last()
            val verifiedBytes = last.file.readBytes()
            last.file.appendText("corrupt")
            try {
                manager.restoreArchive(content)
                fail("Damaged staging must abort the complete restore")
            } catch (_: IllegalArgumentException) {}
            assertTrue(b.readingActivityDao().all().isEmpty())
            assertTrue(b.backupDao().booksAll().isEmpty())
            last.file.writeBytes(verifiedBytes)
            repeat(2) { manager.restoreArchive(content) }
            assertEquals(rows.toSet(), b.readingActivityDao().all().toSet())
            assertEquals(digest, b.backupDao().booksAll().single().contentHash)
        } finally { a.close(); b.close(); dir.deleteRecursively() }
    }

    @Test fun replacementZipPreservesPreviousMultipageHistoryAndOriginalOnCollision() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        // Use the existing restricted update FileProvider solely as a local
        // content-URI transport in this test. Never expand its exposed paths.
        val dir = File(ctx.cacheDir, "updates/backup-replace-" + java.util.UUID.randomUUID()).apply {
            check(mkdirs())
        }
        val a = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).build()
        val fresh = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).build()
        val manager = CompleteBackupManager(ctx, b, "test")
        try {
            assertFalse("Do not touch an existing recovery snapshot", manager.hasPendingRecovery())
            val original = File(dir, "portable.epub").apply { writeText("original to preserve") }
            val digest = MessageDigest.getInstance("SHA-256").digest(original.readBytes())
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            val book = BookEntity("portable", "Libro", null, BookFormat.EPUB,
                original.name, original.absolutePath, digest, original.length(), 1)
            a.bookDao().insert(book)
            b.bookDao().insert(book.copy(localPath = ""))
            val rows = (0 until ReadingHistoryBlocks.MAX_ROWS + 3).map { n ->
                com.javierrb35.bibliotecaia.data.ReadingActivityEntity(
                    "prior-%06d".format(n), "s", digest, "device-a",
                    1000L + n * 1000L, 2000L + n * 1000L, "UTC", "VISUAL_ESTIMATED")
            }
            val legacy = rows.first().copy(id = "legacy-inline")
            val local = rows.first().copy(id = "local-offline", deviceKey = "device-b")
            a.readingActivityDao().record(rows)
            val snapshot = BackupCodec.fromJson(BackupManager(a, "test")
                .exportJson(0, includeReadingActivity = false))
            val json = BackupCodec.toJson(snapshot.copy(readingActivity = listOf(legacy)), "test", 0)
            val blocks = a.withTransaction {
                CompleteBackupArchive.stageHistory(File(dir, "export")) { after, limit ->
                    a.readingActivityDao().pageAfter(after, limit)
                }
            }
            val zip = File(dir, "backup.zip")
            zip.outputStream().use { CompleteBackupArchive.writeStaged(it, json, listOf(book), blocks) }
            val priorBytes = zip.readBytes()
            val uri = androidx.core.content.FileProvider.getUriForFile(
                ctx, ctx.packageName + ".updates.fileprovider", zip)
            val collision = rows.last().copy(endMs = rows.last().endMs + 1)
            b.readingActivityDao().record(listOf(local, collision))
            try {
                manager.exportTo(uri, replaceExisting = true)
                fail("A late collision must not overwrite the valid backup")
            } catch (_: IllegalStateException) {}
            assertArrayEquals(priorBytes, zip.readBytes())
            assertEquals(setOf(local, collision), b.readingActivityDao().all().toSet())
            assertFalse(manager.hasPendingRecovery())

            b.openHelper.writableDatabase.execSQL("DELETE FROM reading_activity WHERE id = ?", arrayOf(collision.id))
            val expected = (rows + legacy + local).toSet()
            repeat(2) {
                val result = manager.exportTo(uri, replaceExisting = true)
                assertEquals(1, result.books)
                assertTrue(result.missingTitles.isEmpty())
                assertEquals(expected, b.readingActivityDao().all().toSet())
                assertFalse(manager.hasPendingRecovery())
            }
            val stage = File(dir, "restored").apply { check(mkdirs()) }
            val read = zip.inputStream().use { CompleteBackupArchive.readStaged(it, stage) }
            assertTrue(read.readingActivity.isEmpty())
            assertTrue(read.stagedHistory.size >= 2)
            assertArrayEquals(original.readBytes(), read.staged
                .getValue(CompleteBackupArchive.entryName(book.id)).readBytes())
            BackupManager(fresh, "test").restoreArchive(read)
            assertEquals(expected, fresh.readingActivityDao().all().toSet())
            assertEquals(digest, fresh.backupDao().booksAll().single().contentHash)
        } finally { a.close(); b.close(); fresh.close(); dir.deleteRecursively() }
    }

    @Test fun fullZipPreservesActivityWithoutCatalogueAndRestoresAdditively() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(ctx.cacheDir, "history-backup-" + System.nanoTime()).apply { mkdirs() }
        val a = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).build()
        try {
            val first = com.javierrb35.bibliotecaia.data.ReadingActivityEntity("first", "session",
                "a".repeat(64), "device-a", 1000, 2000, "Europe/Madrid", "VISUAL_ESTIMATED")
            val second = first.copy(id = "second", deviceKey = "device-b", startMs = 3000, endMs = 4000)
            a.readingActivityDao().record(listOf(first))
            b.readingActivityDao().record(listOf(second))
            val json = BackupManager(a, "test").exportJson(0, includeReadingActivity = false)
            val zip = File(dir, "history.zip")
            zip.outputStream().use { CompleteBackupArchive.write(it, json, emptyList(), a.readingActivityDao().all()) }
            val stage = File(dir, "stage").apply { mkdirs() }
            val read = zip.inputStream().use { CompleteBackupArchive.read(it, stage) }
            assertTrue(BackupCodec.fromJson(read.json).readingActivity.isEmpty())
            assertEquals(listOf(first), read.readingActivity)
            repeat(2) { BackupManager(b, "test").restoreJson(read.json, additionalReadingActivity = read.readingActivity) }
            assertEquals(setOf(first, second), b.readingActivityDao().all().toSet())
            assertTrue(b.backupDao().booksAll().isEmpty())
        } finally { a.close(); b.close(); dir.deleteRecursively() }
    }

    @Test fun fullZipRestoresPhysicalBookAndMarksToExistingHashIdentity() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(ctx.cacheDir, "complete-device-" + System.nanoTime())
        assertTrue(dir.mkdirs())
        val db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).build()
        try {
            val original = File(dir, "novela.epub").apply { writeText("ebook original íntegro") }
            val digest = MessageDigest.getInstance("SHA-256").digest(original.readBytes())
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            val imported = BookEntity("backup-id", "Novela", null, BookFormat.EPUB,
                original.name, original.absolutePath, digest, original.length(), 1)
            val local = imported.copy(id = "local-id", localPath = "")
            db.bookDao().insert(local)

            val snapshot = LibrarySnapshot(
                books = listOf(imported),
                categories = emptyList(), tags = emptyList(), collections = emptyList(),
                bookCategories = emptyList(), bookTags = emptyList(), collectionBooks = emptyList(),
                annotations = listOf(AnnotationEntity("a1", "backup-id", "chapter:1",
                    "Frase", "Nota", "NOTE", 0, 10, 11)),
                versions = emptyList(),
                positions = listOf(ReadingPositionEntity("backup-id", "chapter:2", 0.8f, 12))
            )
            val json = BackupCodec.toJson(snapshot, "0.1.0", 1)
            val zip = File(dir, "portable.zip")
            zip.outputStream().use { CompleteBackupArchive.write(it, json, listOf(imported)) }
            val stage = File(dir, "stage").apply { mkdirs() }
            val read = zip.inputStream().use { CompleteBackupArchive.read(it, stage) }
            assertArrayEquals(original.readBytes(),
                read.staged.getValue(CompleteBackupArchive.entryName(imported.id)).readBytes())
            val finalOriginal = File(dir, "restored-original.epub")
            original.copyTo(finalOriginal)
            val report = BackupManager(db, "0.1.0")
                .restoreJson(read.json, mapOf(digest to finalOriginal.absolutePath))

            assertEquals(0, report.booksRestored)
            assertEquals(1, report.annotationsRestored)
            assertEquals(1, report.positionsUpdated)
            assertEquals(finalOriginal.absolutePath, db.bookDao().findById("local-id")?.localPath)
            assertEquals("local-id", db.backupDao().annotationsAll().single().bookId)
            assertEquals("local-id", db.backupDao().positionsAll().single().bookId)
            assertEquals(0, BackupManager(db, "0.1.0")
                .restoreJson(read.json, mapOf(digest to finalOriginal.absolutePath)).annotationsRestored)
        } finally {
            db.close()
            dir.deleteRecursively()
        }
    }
}
