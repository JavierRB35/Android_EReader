package com.javierrb35.bibliotecaia.sync

import android.net.Uri
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.backup.CatalogueExporter
import com.javierrb35.bibliotecaia.backup.CataloguePages
import com.javierrb35.bibliotecaia.backup.CatalogueReceiptCodec
import com.javierrb35.bibliotecaia.backup.CatalogueReceiptIndex
import com.javierrb35.bibliotecaia.backup.CatalogueRestorer
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.BookEntity
import com.javierrb35.bibliotecaia.data.BookFormat
import com.javierrb35.bibliotecaia.data.AnnotationEntity
import com.javierrb35.bibliotecaia.data.ReadingPositionEntity
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Real Room and filesystem, shared-store protocol only, never the owner's Drive. */
@RunWith(AndroidJUnit4::class)
class SharedPagedCatalogueDeviceTest {
    // ADR-010: these exercise the legacy sync engine until it is removed (step 3).
    @org.junit.Before fun enableLegacyEngine() { com.javierrb35.bibliotecaia.sync.SharedLibrary.legacyEngineForTests = true }
    @org.junit.After fun disableLegacyEngine() { com.javierrb35.bibliotecaia.sync.SharedLibrary.legacyEngineForTests = false }

    private class Store(val dir: File) : SharedStore {
        override val namedOriginals = true
        val created = ArrayList<String>()
        val opened = ArrayList<String>()
        var failPage = false
        var duplicate: String? = null
        override fun list(): List<SharedDocumentStore.Item> {
            val items = dir.listFiles()!!.filter { it.isFile }.map {
                SharedDocumentStore.Item(it.name, Uri.fromFile(it), -1L)
            }
            return items + items.filter { it.name == duplicate }
        }
        override fun open(item: SharedDocumentStore.Item): InputStream {
            opened.add(item.name)
            return File(requireNotNull(item.uri.path)).inputStream()
        }
        override fun create(name: String, mime: String, source: InputStream,
                            hash: String, size: Long): SharedDocumentStore.Item {
            require(SharedPagedCatalogue.isDocumentName(name))
            if (failPage && CataloguePages.isName(name)) throw IOException("Injected interruption")
            val file = File(dir, name)
            check(file.createNewFile())
            source.use { input -> file.outputStream().use { input.copyTo(it) } }
            val item = SharedDocumentStore.Item(name, Uri.fromFile(file), -1L)
            check(verify(item, hash, size))
            created.add(name)
            return item
        }
    }

    private fun book(i: Int): BookEntity = BookEntity("book-$i", "Título $i", "Autor",
        BookFormat.EPUB, "Libro-$i.epub", "", CataloguePages.hash("original-$i".toByteArray()),
        100L + i, 1L)

    private fun receipt(b: BookEntity) = SharedLibrary.Receipt(b.contentHash, b.fileName, b.sizeBytes)
    private fun ordered(receipts: List<SharedLibrary.Receipt>) =
        receipts.sortedBy(CatalogueReceiptCodec::key).asSequence()

    private fun fixture(block: suspend (AppDatabase, AppDatabase, File, Store) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "paged-shared-test-").toFile()
        val a = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val privateParent = File(root, "private").apply { check(mkdir()) }
        val store = Store(File(root, "shared").apply { check(mkdir()) })
        try { runBlocking { block(a, b, privateParent, store) } }
        finally { a.close(); b.close(); root.deleteRecursively() }
    }

    @Test fun perWriterHeadsAreImmutableAndRejectAmbiguousOrCorruptLatest() = fixture { a, b, root, store ->
        val ownerA = "a".repeat(32)
        val ownerB = "b".repeat(32)
        val first = book(1)
        val second = book(2)
        assertTrue(SharedPagedHeads.read(store).isEmpty())
        a.backupDao().insertBooksIgnore(listOf(first))
        b.backupDao().insertBooksIgnore(listOf(second))
        val headA = CatalogueExporter(a).prepareWithReceipts(root, ordered(listOf(receipt(first)))).use {
            val head = SharedPagedHeads.publish(store, ownerA, it, root, emptyList())
            val writes = store.created.toList()
            assertEquals(head, SharedPagedHeads.publish(store, ownerA, it, root, listOf(head)))
            assertEquals(writes, store.created)
            head
        }
        val headB = CatalogueExporter(b).prepareWithReceipts(root, ordered(listOf(receipt(second)))).use {
            SharedPagedHeads.publish(store, ownerB, it, root, listOf(headA))
        }
        assertEquals(listOf(headA, headB), SharedPagedHeads.read(store))
        assertEquals(1L, headA.sequence)
        assertEquals(1L, headB.sequence)
        val priorWrites = store.created.toList()
        CatalogueExporter(a).prepareWithReceipts(root, ordered(listOf(receipt(first)))).use {
            try {
                SharedPagedHeads.publish(store, ownerA, it, root, listOf(headA))
                fail("A changed peer baseline must block stale publication")
            } catch (_: IllegalArgumentException) { }
        }
        assertEquals(priorWrites, store.created)
        val old = store.dir.listFiles()!!.associate { it.name to it.readBytes() }
        SharedPagedCatalogue.restore(store, headB.manifest, a, "test", root)
        val combined = CatalogueExporter(a).prepareWithReceipts(root, ordered(listOf(receipt(first), receipt(second)))).use {
            SharedPagedHeads.publish(store, ownerA, it, root, listOf(headA, headB))
        }
        assertEquals(2L, combined.sequence)
        assertEquals(listOf(combined, headB), SharedPagedHeads.read(store))
        old.forEach { (name, bytes) -> assertArrayEquals(bytes, File(store.dir, name).readBytes()) }
        assertTrue(SharedPagedCatalogue.restore(store, combined.manifest, b, "test", root).booksRestored == 1L)
        assertEquals(2, b.backupDao().booksAll().size)
        val newest = store.dir.listFiles()!!.single { it.name.startsWith("bia-catalog-head-v1-$ownerA-2-") }
        val original = newest.readBytes()
        // Duplicate provider entries are ambiguous even with the same digest.
        store.duplicate = newest.name
        try {
            SharedPagedHeads.read(store)
            fail("Ambiguous writer sequence must fail closed")
        } catch (_: IllegalArgumentException) { }
        store.duplicate = null
        newest.writeBytes(original.copyOf().apply { this[lastIndex] = 0 })
        try {
            SharedPagedHeads.read(store)
            fail("Corrupt latest announcement must not fall back")
        } catch (_: IllegalArgumentException) { }
        newest.writeBytes(original)
        val manifest = File(store.dir, combined.manifest)
        val manifestBytes = manifest.readBytes()
        assertTrue(manifest.delete())
        try {
            SharedPagedHeads.read(store)
            fail("Missing announced manifest must not fall back")
        } catch (_: IllegalArgumentException) { }
        manifest.writeBytes(manifestBytes)
        val future = File(store.dir, "bia-catalog-head-v99-unknown.json").apply { writeText("{}") }
        try {
            SharedPagedHeads.read(store)
            fail("Unknown announcement version must fail closed")
        } catch (_: IllegalArgumentException) { }
        assertTrue(future.delete())
        assertEquals(listOf(combined, headB), SharedPagedHeads.read(store))
        assertTrue(root.listFiles()!!.isEmpty())
    }

    @Test fun interruptedPagedPublishNeverAnnouncesIncompleteGeneration() = fixture { a, _, root, store ->
        val first = book(1)
        val owner = "a".repeat(32)
        a.backupDao().insertBooksIgnore(listOf(first))
        CatalogueExporter(a).prepareWithReceipts(root, ordered(listOf(receipt(first)))).use { prepared ->
            store.failPage = true
            try {
                SharedPagedHeads.publish(store, owner, prepared, root, emptyList())
                fail("An incomplete page publication must not be announced")
            } catch (_: IOException) { }
            assertTrue(SharedPagedHeads.read(store).isEmpty())
            assertTrue(store.created.none { SharedPagedHeads.isName(it) })
            store.failPage = false
            val accepted = SharedPagedHeads.publish(store, owner, prepared, root, emptyList())
            assertEquals(listOf(accepted), SharedPagedHeads.read(store))
        }
    }

    @Test fun remoteRoundTripReceiptsAndNotesManifestLastAndIdempotent() = fixture { a, b, root, store ->
        val books = (0 until 300).map(::book)
        a.backupDao().insertBooksIgnore(books)
        a.backupDao().insertAnnotationsIgnore(listOf(AnnotationEntity("note", books.last().id,
            "chapter:2", "Cita", "Reflexión", "NOTE", 1, 1, 2)))
        a.backupDao().insertPositionReplace(ReadingPositionEntity(books.last().id, "chapter:2", 0.4f, 4L))
        val unicode = receipt(books.first()).copy(name = "界".repeat(220) + ".epub")
        val receipts = books.map(::receipt) + unicode
        CatalogueExporter(a).prepareWithReceipts(root, ordered(receipts)).use { prepared ->
            val receiptPages = prepared.references.filter { it.section == CataloguePages.Section.ORIGINALS }
            assertEquals(301, receiptPages.sumOf { it.count })
            assertTrue(receiptPages.size > 1)
            val manifestName = SharedPagedCatalogue.publish(store, prepared, root)
            assertEquals(manifestName, store.created.last())
            assertEquals(prepared.references.size + 1, store.created.size)
            val writes = store.created.toList()
            assertEquals(manifestName, SharedPagedCatalogue.publish(store, prepared, root))
            assertEquals(writes, store.created) // verified reuse; no duplicate uploads
            val result = SharedPagedCatalogue.restore(store, manifestName, b, "test", root)
            assertEquals(300L, result.booksRestored)
            assertEquals(300, b.backupDao().booksAll().size)
            assertTrue(b.backupDao().booksAll().all { it.localPath.isBlank() })
            assertEquals("Reflexión", b.backupDao().annotationsByIds(listOf("note")).single().body)
            assertEquals("chapter:2", b.backupDao().positionFor(books.last().id)!!.locator)
            SharedPagedCatalogue.stage(store, manifestName, root).use { staged ->
                val decoded = mutableListOf<SharedLibrary.Receipt>()
                staged.replay(setOf(CataloguePages.Section.ORIGINALS)) { _, rows ->
                    decoded.addAll(rows.map(CatalogueReceiptCodec::decode))
                }
                assertEquals(receipts.toSet(), decoded.toSet())
            }
            assertEquals(0L, SharedPagedCatalogue.restore(store, manifestName, b, "test", root).booksRestored)
        }
        assertEquals(0, root.listFiles()!!.size)
    }

    @Test fun interruptionAndCorruptionNeverAnnounceOrApplyIncompleteGeneration() = fixture { a, b, root, store ->
        val incoming = (0 until 20).map(::book)
        a.backupDao().insertBooksIgnore(incoming)
        val local = book(999)
        b.backupDao().insertBooksIgnore(listOf(local))
        CatalogueExporter(a).prepareWithReceipts(root, ordered(incoming.map(::receipt))).use { prepared ->
            store.failPage = true
            try {
                SharedPagedCatalogue.publish(store, prepared, root)
                fail("Incomplete generation must not be announced")
            } catch (_: IOException) { }
            assertTrue(store.created.none { it.startsWith("bia-catalog-manifest") })
            store.failPage = false
            val manifest = SharedPagedCatalogue.publish(store, prepared, root)
            val last = prepared.references.last()
            val file = File(store.dir, last.name)
            val original = file.readBytes()
            file.writeBytes(original.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() })
            try {
                SharedPagedCatalogue.restore(store, manifest, b, "test", root)
                fail("Corrupt late page must be rejected")
            } catch (_: IllegalArgumentException) { }
            assertEquals(listOf(local), b.backupDao().booksAll())
            file.writeBytes(original)
            store.duplicate = last.name
            try {
                SharedPagedCatalogue.restore(store, manifest, b, "test", root)
                fail("Ambiguous page must be rejected")
            } catch (_: IllegalArgumentException) { }
            assertEquals(listOf(local), b.backupDao().booksAll())
            store.duplicate = null
            assertEquals(20L, SharedPagedCatalogue.restore(store, manifest, b, "test", root).booksRestored)
        }
    }

    @Test fun compactPublisherReadsHistoricalV3AndRejectsMisnamedGeneration() = fixture { a, b, root, store ->
        val books = (0 until 8).map(::book)
        a.backupDao().insertBooksIgnore(books)
        CatalogueExporter(a).prepareWithReceipts(root, ordered(books.map(::receipt))).use { prepared ->
            val name = SharedPagedCatalogue.publish(store, prepared, root)
            assertTrue(name.startsWith("bia-catalog-manifest-v4-"))
            val v3 = CataloguePages.encodeManifest(prepared.references)
            val digest = CataloguePages.hash(v3)
            val legacyName = "bia-catalog-manifest-v3-$digest.json"
            File(store.dir, legacyName).writeBytes(v3)
            val selected = books.last()
            assertEquals(listOf(receipt(selected)), SharedPagedCatalogue.receiptClaims(
                store, legacyName, selected.contentHash, selected.sizeBytes))
            assertEquals(8L, SharedPagedCatalogue.restore(store, legacyName, b, "test", root).booksRestored)
            assertEquals(0L, SharedPagedCatalogue.restore(store, name, b, "test", root).booksRestored)
            val wrongName = "bia-catalog-manifest-v4-$digest.json"
            File(store.dir, wrongName).writeBytes(v3)
            try {
                SharedPagedCatalogue.stage(store, wrongName, root).close()
                fail("Manifest version and filename must agree")
            } catch (_: IllegalArgumentException) { }
            try {
                SharedPagedCatalogue.receiptClaims(store, wrongName, selected.contentHash, selected.sizeBytes)
                fail("Selective lookup must reject mislabeled manifest")
            } catch (_: IllegalArgumentException) { }
            assertEquals(8, b.backupDao().booksAll().size)
        }
        assertEquals(0, root.listFiles()!!.size)
    }

    @Test fun receiptIndexKeepsAliasesAndRejectsDuplicateBatchAtomically() = fixture { _, _, root, _ ->
        val original = book(1)
        val aliases = (0 until 130).map { receipt(original).copy(name = "Alias-$it.epub") }
            .sortedBy(CatalogueReceiptCodec::key)
        val different = receipt(book(2))
        CatalogueReceiptIndex.create(root).use { index ->
            index.addBatch(aliases + different)
            assertEquals(131L, index.count())
            assertEquals((aliases + different).sortedBy(CatalogueReceiptCodec::key), index.ordered().toList())
            val first = index.forHash(original.contentHash, limit = 64)
            val second = index.forHash(original.contentHash, CatalogueReceiptCodec.key(first.last()), 64)
            val third = index.forHash(original.contentHash, CatalogueReceiptCodec.key(second.last()), 64)
            assertEquals(aliases, first + second + third)
            assertTrue(index.forHash(original.contentHash, CatalogueReceiptCodec.key(third.last())).isEmpty())
            try {
                index.addBatch(listOf(receipt(book(3)), aliases.first()))
                fail("Duplicate receipt must roll back the entire batch")
            } catch (_: android.database.sqlite.SQLiteConstraintException) { }
            assertEquals(131L, index.count())
            assertTrue(index.forHash(book(3).contentHash).isEmpty())
        }
        assertEquals(0, root.listFiles()!!.size)
    }

    @Test fun selectiveReceiptClaimsSkipUnrelatedPagesAndRejectCorruptRelevantPage() = fixture { a, _, root, store ->
        val books = (0 until 300).map(::book)
        a.backupDao().insertBooksIgnore(books)
        val chosen = books.first()
        val aliases = (0 until 270).map { receipt(chosen).copy(name = "Alias-$it.epub") }
            .sortedBy(CatalogueReceiptCodec::key)
        CatalogueExporter(a).prepareWithReceipts(root, ordered(aliases + books.drop(1).map(::receipt))).use { prepared ->
            val manifest = SharedPagedCatalogue.publish(store, prepared, root)
            val prefix = com.javierrb35.bibliotecaia.backup.CatalogueRows.key(listOf(chosen.contentHash)) + "/"
            val relevant = prepared.references.filter { it.section == CataloguePages.Section.ORIGINALS &&
                it.last >= prefix && it.first < prefix + "~" }
            assertTrue(relevant.size >= 2)
            val unrelated = prepared.references.first { it.section == CataloguePages.Section.ORIGINALS && it !in relevant }
            File(store.dir, unrelated.name).writeText("corrupted unrelated page")
            store.opened.clear()
            val found = mutableListOf<SharedLibrary.Receipt>()
            var after = ""
            while (true) {
                val batch = SharedPagedCatalogue.receiptClaims(store, manifest, chosen.contentHash, chosen.sizeBytes, after, 64)
                if (batch.isEmpty()) break
                assertTrue(batch.size <= 64)
                found.addAll(batch)
                after = CatalogueReceiptCodec.key(batch.last())
            }
            assertEquals(aliases, found)
            assertTrue(store.opened.all { it == manifest || relevant.any { ref -> ref.name == it } })
            assertFalse(store.opened.contains(unrelated.name))
            try {
                SharedPagedCatalogue.receiptClaims(store, manifest, chosen.contentHash, chosen.sizeBytes + 1)
                fail("Wrong expected size must not be accepted")
            } catch (_: IllegalArgumentException) { }
            File(store.dir, relevant.first().name).writeText("corrupted relevant page")
            try {
                SharedPagedCatalogue.receiptClaims(store, manifest, chosen.contentHash, chosen.sizeBytes)
                fail("Corrupt selected page must not be accepted")
            } catch (_: IllegalArgumentException) { }
        }
        assertEquals(0, root.listFiles()!!.size)
    }

    @Test fun forgedReceiptRejectedByExporterAndReceiverBeforeAnyRoomChanges() = fixture { a, b, root, store ->
        val incoming = book(1)
        a.backupDao().insertBooksIgnore(listOf(incoming))
        val wrong = receipt(incoming).copy(bytes = incoming.sizeBytes + 1)
        try {
            CatalogueExporter(a).prepareWithReceipts(root, sequenceOf(wrong)).close()
            fail("Mismatched receipt must be rejected by producer")
        } catch (_: IllegalArgumentException) { }
        assertEquals(0, root.listFiles()!!.size)
        CatalogueExporter(a).prepare(root).use { prepared ->
            val bad = CataloguePages.partition(CataloguePages.Section.ORIGINALS,
                sequenceOf(CatalogueReceiptCodec.row(wrong))).single()
            val refs = prepared.references + bad.reference
            val manifest = CataloguePages.encodeManifest(refs)
            CataloguePages.stage(manifest, CataloguePages.hash(manifest), root) {
                if (it == bad.reference) bad.bytes.inputStream() else prepared.open(it)
            }.use { staged ->
                try {
                    CatalogueRestorer(b, "test").restoreCatalogue(staged, root)
                    fail("Hash-valid but semantically false receipt must be rejected")
                } catch (_: IllegalArgumentException) { }
                assertTrue(b.backupDao().booksAll().isEmpty())
            }
        }
        assertTrue(store.created.isEmpty())
    }
}
