package com.javierrb35.bibliotecaia.backup

import android.os.Debug
import android.os.SystemClock
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.data.*
import com.javierrb35.bibliotecaia.sync.SharedLibrary
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Real Android SQLite/JSON/filesystem, synthetic metadata and receipt claims only. */
@RunWith(AndroidJUnit4::class)
class CatalogueStressDeviceTest {
    // ADR-010: these exercise the legacy sync engine until it is removed (step 3).
    @org.junit.Before fun enableLegacyEngine() { com.javierrb35.bibliotecaia.sync.SharedLibrary.legacyEngineForTests = true }
    @org.junit.After fun disableLegacyEngine() { com.javierrb35.bibliotecaia.sync.SharedLibrary.legacyEngineForTests = false }

    private fun hash(i: Int) = CataloguePages.hash("synthetic-epub-$i".toByteArray())
    private fun id(kind: String, i: Int) = UUID.nameUUIDFromBytes("$kind-$i".toByteArray()).toString()
    private fun book(i: Int) = BookEntity(id("book", i), "Título sintético íntegro $i — 日本語 📚",
        "Autora $i; Segundo autor", BookFormat.EPUB, "Libro $i.epub", "/synthetic/private/$i.epub",
        hash(i), 2_000_000L + i, 100, lastOpenedAt = 200, readingStatus = ReadingStatus.READING,
        favorite = i % 7 == 0, progress = 0.25f, readingStatusUpdatedAt = 300,
        originalPublicationYear = 1800 + i % 200, publicationYear = 2020, publicationYearChecked = true)

    private suspend fun seed(db: AppDatabase, count: Int, receipts: CatalogueReceiptIndex) {
        db.withTransaction {
            val dao = db.backupDao()
            dao.insertCategoriesIgnore((0 until 32).map { CategoryEntity("category-$it", "Categoría $it") })
            dao.insertTagsIgnore((0 until 200).map { TagEntity("tag-$it", "Etiqueta $it") })
            dao.insertCollectionsIgnore((0 until 10).map { CollectionEntity("collection-$it", "Colección $it", 1) })
            dao.saveDeletedBook(DeletedBookEntity("f".repeat(64), 100))
            val goal = ReadingGoalSettings(12, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31), 60, emptySet())
            db.readingAnalyticsEditDao().merge(listOf(ReadingAnalyticsEdit("goal", "GOAL", goal.encode(), 1, "stress")))
            for (start in 0 until count step 256) {
                currentCoroutineContext().ensureActive()
                val batch = (start until minOf(start + 256, count)).map { it to book(it) }
                dao.insertBooksIgnore(batch.map { it.second })
                receipts.addBatch(batch.map { (_, b) -> SharedLibrary.Receipt(b.contentHash, b.fileName, b.sizeBytes) })
                dao.insertBookCategoriesIgnore(batch.map { (i, b) -> BookCategoryCrossRef(b.id, "category-${i % 32}") })
                dao.insertBookTagsIgnore(batch.map { (i, b) -> BookTagCrossRef(b.id, "tag-${i % 200}") })
                dao.insertCollectionBooksIgnore(batch.filter { it.first % 4 == 0 }.map { (i, b) ->
                    CollectionBookCrossRef("collection-${i % 10}", b.id) })
                val noted = batch.filter { it.first % 20 == 0 }
                dao.insertAnnotationsIgnore(noted.map { (i, b) -> AnnotationEntity(id("note", i), b.id,
                    "chapter:2", "Cita exacta $i", "Reflexión 日本語 📚 $i. ".repeat(24), "NOTE", 7, 100, 200) })
                dao.insertVersionsIgnore(noted.map { (i, _) -> AnnotationVersionEntity(id("version", i), id("note", i),
                    "Versión anterior $i. ".repeat(16), 9, 150) })
                batch.filter { it.first % 10 == 0 }.forEach { (_, b) ->
                    dao.insertPositionReplace(ReadingPositionEntity(b.id, "chapter:2", 0.25f, 400)) }
                db.synopsisDao().insertIgnore(noted.map { (i, b) -> BookSynopsisEntity(b.id,
                    "Argumento completo $i. ".repeat(32), "metadata", 30, true) })
                db.classificationDao().insertIgnore(batch.map { (_, b) -> BookClassificationEntity(b.id,
                    BookClassificationEntity.STATUS_REVIEW, BookClassificationEntity.BASIS_METADATA, "metadata", 31) })
            }
        }
    }

    @Test fun realRoomRoundTripPreservesAllPagedMetadataAtSelectedVolume() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val count = (InstrumentationRegistry.getArguments().getString("catalogueVolume") ?: "100").toInt()
        require(count in setOf(100, 1000, 10000, 50000, 160000, 200000))
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "catalogue-stress-").toFile()
        val source = Room.databaseBuilder(context, AppDatabase::class.java, File(root, "source.sqlite").absolutePath).build()
        val target = Room.databaseBuilder(context, AppDatabase::class.java, File(root, "target.sqlite").absolutePath).build()
        val evidence = File(context.filesDir, "catalogue-stress.json")
        val result = JSONObject().put("volume", count).put("scope", "synthetic Android Room metadata and indexed original receipt claims; no original bytes, SAF or Drive")
            .put("sdk", android.os.Build.VERSION.SDK_INT).put("device", android.os.Build.MODEL)
            .put("heapLimitBytes", Runtime.getRuntime().maxMemory()).put("status", "running")
        val peakHeap = AtomicLong()
        val peakPss = AtomicLong()
        val samples = AtomicLong()
        fun persist() { evidence.writeText(result.toString(2)) }
        persist()
        try {
            runBlocking {
                val sampler = launch(Dispatchers.IO) {
                    while (isActive) {
                        val runtime = Runtime.getRuntime()
                        peakHeap.updateAndGet { maxOf(it, runtime.totalMemory() - runtime.freeMemory()) }
                        val memory = Debug.MemoryInfo()
                        Debug.getMemoryInfo(memory)
                        peakPss.updateAndGet { maxOf(it, memory.totalPss.toLong()) }
                        samples.incrementAndGet()
                        delay(1000)
                    }
                }
                try { withTimeout(60 * 60 * 1000L) {
                    suspend fun <T> phase(name: String, action: suspend () -> T): T {
                        result.put("phase", name); persist()
                        val start = SystemClock.elapsedRealtime()
                        return action().also {
                            result.put(name + "Ms", SystemClock.elapsedRealtime() - start)
                            persist()
                        }
                    }
                    CatalogueReceiptIndex.create(root).use { sourceReceipts ->
                    phase("seed") { seed(source, count, sourceReceipts) }
                    assertEquals(count.toLong(), sourceReceipts.count())
                    phase("export") { CatalogueExporter(source).prepareWithReceipts(root, sourceReceipts.ordered()) }.use { prepared ->
                        val manifest = CataloguePages.encodeCompactManifest(prepared.references)
                        assertEquals(4, CataloguePages.decodeManifest(manifest, CataloguePages.hash(manifest)).version)
                        result.put("manifestVersion", 4)
                        result.put("pages", prepared.references.size).put("manifestBytes", manifest.size)
                            .put("pageBytes", prepared.references.sumOf { it.bytes.toLong() })
                            .put("rows", prepared.references.sumOf { it.count.toLong() })
                            .put("manifestSha256", CataloguePages.hash(manifest))
                        result.put("sectionRows", JSONObject().apply {
                            CataloguePages.Section.entries.forEach { section ->
                                put(section.wire, prepared.references.filter { it.section == section }.sumOf { it.count.toLong() })
                            }
                        })
                        assertEquals(count.toLong(), prepared.references.filter { it.section == CataloguePages.Section.BOOKS }.sumOf { it.count.toLong() })
                        assertEquals(count.toLong(), prepared.references.filter { it.section == CataloguePages.Section.ORIGINALS }.sumOf { it.count.toLong() })
                        phase("stage") { CataloguePages.stage(manifest, CataloguePages.hash(manifest), root, prepared::open) }.use { staged ->
                            phase("receiptIndex") { CatalogueReceiptIndex.fromStaged(staged, root) }.use { received ->
                            assertEquals(count.toLong(), received.count())
                            phase("receiptLookup") {
                                // Compare EVERY sorted receipt without allocating a list of the whole library.
                                val expected = sourceReceipts.ordered().iterator()
                                val actual = received.ordered().iterator()
                                while (expected.hasNext()) {
                                    assertTrue(actual.hasNext())
                                    assertEquals(expected.next(), actual.next())
                                }
                                assertFalse(actual.hasNext())
                                for (i in listOf(0, count / 2, count - 1)) {
                                    val b = book(i)
                                    assertEquals(listOf(SharedLibrary.Receipt(b.contentHash, b.fileName, b.sizeBytes)), received.forHash(b.contentHash))
                                }
                                assertTrue(received.forHash("f".repeat(64)).isEmpty())
                            }
                            val restored = phase("restore") {
                                CatalogueRestorer(target, "stress").restoreCatalogue(staged, root)
                            }
                            assertEquals(count.toLong(), restored.booksRestored)
                            // Re-export and compare ALL section/range/count/byte/SHA references.
                            // No all-record JSON snapshot or 200k DTO list in this verifier.
                            phase("verify") { CatalogueExporter(target).prepareWithReceipts(root, received.ordered()) }.use { actual ->
                                assertEquals(prepared.references, actual.references)
                            }
                            phase("repeat") {
                                assertEquals(0L, CatalogueRestorer(target, "stress").restoreCatalogue(staged, root).booksRestored)
                            }
                            phase("verifyRepeat") { CatalogueExporter(target).prepareWithReceipts(root, received.ordered()) }.use { actual ->
                                assertEquals(prepared.references, actual.references)
                            }
                            } // received receipt index
                        }
                    }
                    } // source receipt index
                    result.put("status", "passed")
                } } finally { sampler.cancelAndJoin() }
            }
        } catch (failure: Throwable) {
            result.put("status", "failed").put("failure", failure.javaClass.name + ": " + failure.message)
            throw failure
        } finally {
            result.put("sampledPeakJavaHeapBytes", peakHeap.get()).put("sampledPeakPssKiB", peakPss.get())
                .put("memorySamples", samples.get())
                .put("remainingDatabaseBytes", root.walkTopDown().filter { it.isFile }.sumOf { it.length() })
            persist()
            android.util.Log.i("BiaCatalogueStress", result.toString())
            source.close(); target.close()
            root.deleteRecursively() // Only this test's nonce directory.
        }
    }
}
