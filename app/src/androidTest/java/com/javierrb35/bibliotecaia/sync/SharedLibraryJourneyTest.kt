package com.javierrb35.bibliotecaia.sync

import android.net.Uri
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.data.*
import com.javierrb35.bibliotecaia.importer.BatchImport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitAll
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.InputStream
import java.util.UUID

/** Same production journal, inventory, integrity and merge code; independent
 * Room databases and a shared test folder. Does not assert Google Drive support. */
@RunWith(AndroidJUnit4::class)
class SharedLibraryJourneyTest {
    // ADR-010: these exercise the legacy sync engine until it is removed (step 3).
    @org.junit.Before fun enableLegacyEngine() { com.javierrb35.bibliotecaia.sync.SharedLibrary.legacyEngineForTests = true }
    @org.junit.After fun disableLegacyEngine() { com.javierrb35.bibliotecaia.sync.SharedLibrary.legacyEngineForTests = false }

    private class TestStore(private val dir: File, override val namedOriginals: Boolean = false) : SharedStore {
        private val metadata get() = File(dir, "_Sincronizacion")
        override fun list() = (dir.listFiles().orEmpty().toList() +
            if (namedOriginals) metadata.listFiles().orEmpty().toList() else emptyList()).filter { it.isFile }.map {
            SharedDocumentStore.Item(it.name, Uri.fromFile(it), it.length(), modifiedAt = it.lastModified().takeIf { t -> t > 0 })
        }
        override fun open(item: SharedDocumentStore.Item): InputStream = File(item.uri.path!!).inputStream()
        override fun canDeleteOriginal(item: SharedDocumentStore.Item): Boolean =
            namedOriginals && File(item.uri.path!!).parentFile == dir && !item.directory
        override fun deleteVerifiedOriginal(item: SharedDocumentStore.Item, hash: String, size: Long): Boolean {
            require(canDeleteOriginal(item) && verify(item, hash, size))
            return File(item.uri.path!!).delete()
        }
        override fun retireManagedState(item: SharedDocumentStore.Item, owner: String): Boolean {
            val state = SharedStateRetention.parse(item.name) ?: return false
            val file = File(item.uri.path!!)
            return namedOriginals && state.owner == owner && file.parentFile == metadata &&
                file.name == item.name && SharedDocumentStore.hash(file.readBytes()) == state.hash && file.delete()
        }
        override fun create(name: String, mime: String, source: InputStream, hash: String, size: Long): SharedDocumentStore.Item {
            val target = if (namedOriginals && (name.startsWith("bia-state-") || SharedCoverArt.isName(name) || com.javierrb35.bibliotecaia.backup.ReadingHistoryBlocks.isName(name) || SharedPagedCatalogue.isDocumentName(name))) metadata.apply {
                check(isDirectory || mkdirs())
            } else dir
            val file = File(target, name)
            check(file.createNewFile())
            source.use { input -> file.outputStream().use { input.copyTo(it) } }
            val item = SharedDocumentStore.Item(name, Uri.fromFile(file), file.length(),
                modifiedAt = file.lastModified().takeIf { it > 0 })
            check(verify(item, hash, size))
            return item
        }
    }
    @Test fun pagedWindowsReceiverDrains66PackagesIntoOneGenerationAndRoom() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "paged-windows-batch-" + UUID.randomUUID()).apply { mkdirs() }
        val cloud = File(root, "cloud").apply { mkdirs() }
        val tech = File(cloud, "_Sincronizacion").apply { mkdirs() }
        val staging = File(root, "private").apply { mkdirs() }
        val delegate = TestStore(cloud, namedOriginals = true)
        var verified = 0
        val store = object : SharedStore by delegate {
            override fun list() = delegate.list().map {
                if (it.name.endsWith(".epub")) it.copy(size = -1L) else it
            }
            override fun pcImports(): List<SharedDocumentStore.Item> = delegate.list()
                .filter { SharedPcImports.hash(it.name) != null }.map { it.copy(size = -1L) }
            override fun verify(item: SharedDocumentStore.Item, hash: String, size: Long): Boolean {
                if (item.name.startsWith("Libro-")) verified++
                return delegate.verify(item, hash, size)
            }
        }
        val a = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val ownerA = "a".repeat(32)
        val ownerB = "b".repeat(32)
        try {
            val existing = File(cloud, "Anterior.epub").apply { writeText("Original anterior") }
            val old = BookEntity("old", "Título anterior", "Autor anterior", BookFormat.EPUB,
                existing.name, "", SharedDocumentStore.hash(existing.readBytes()), existing.length(), 1L)
            a.bookDao().insert(old)
            a.readingDao().savePosition(ReadingPositionEntity(old.id, "chapter:3", .3f, 20L))
            assertTrue(SharedLibrary.syncStore(store, a, ownerA).errors.isEmpty())
            b.bookDao().insert(old)
            b.readingDao().savePosition(ReadingPositionEntity(old.id, "chapter:5", .5f, 50L))
            assertNull(SharedLibrary.receivePagedWindowsCandidate(context, store, b, ownerB, staging))
            val books = (1..526).map { index ->
                val name = "Libro-%04d.epub".format(java.util.Locale.ROOT, index)
                val bytes = "Original sintético verificable $index".toByteArray()
                File(cloud, name).writeBytes(bytes)
                BookEntity("pc-$index", "Título $index", "Autor $index", BookFormat.EPUB,
                    name, "", SharedDocumentStore.hash(bytes), bytes.size.toLong(), index.toLong())
            }
            for (batch in books.chunked(8)) {
                val snapshot = com.javierrb35.bibliotecaia.backup.LibrarySnapshot(
                    books = batch, categories = emptyList(), tags = emptyList(),
                    collections = emptyList(), bookCategories = emptyList(), bookTags = emptyList(),
                    collectionBooks = emptyList(), annotations = emptyList(), versions = emptyList(),
                    positions = emptyList(), synopses = emptyList())
                val json = com.javierrb35.bibliotecaia.backup.CompleteBackupArchive.withMissingOriginals(
                    com.javierrb35.bibliotecaia.backup.BackupCodec.toJson(snapshot, "WindowsImporter-1", 1L),
                    batch.map { it.contentHash }.toSet())
                val output = java.io.ByteArrayOutputStream()
                java.util.zip.ZipOutputStream(output).use { zip ->
                    zip.putNextEntry(java.util.zip.ZipEntry("biblioteca.json"))
                    zip.write(json.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
                val bytes = output.toByteArray()
                File(tech, "bia-pc-import-v1-" + SharedDocumentStore.hash(bytes) + ".zip").writeBytes(bytes)
            }
            val packages = store.pcImports()
            assertEquals(66, packages.size)
            val last = File(packages.maxByOrNull { it.name }!!.uri.path!!)
            val intact = last.readBytes()
            last.writeBytes(intact.copyOf().apply { this[0] = 0 })
            try {
                SharedLibrary.receivePagedWindowsCandidate(context, store, b, ownerB, staging)
                fail("A corrupt last request must not publish a partial catalogue")
            } catch (_: IllegalArgumentException) { }
            assertTrue(SharedPagedHeads.read(store).isEmpty())
            assertEquals(1, b.backupDao().booksAll().size)
            assertTrue(staging.listFiles()!!.isEmpty())
            last.writeBytes(intact)
            verified = 0
            val head = requireNotNull(SharedLibrary.receivePagedWindowsCandidate(context, store, b, ownerB, staging))
            assertEquals(1L, head.sequence)
            assertEquals(listOf(head), SharedPagedHeads.read(store))
            assertEquals(526, verified)
            assertEquals((books.map { it.contentHash } + old.contentHash).toSet(),
                b.backupDao().booksAll().map { it.contentHash }.toSet())
            assertEquals("chapter:5", b.readingDao().position(old.id)?.locator)
            assertTrue(b.backupDao().booksAll().all { it.localPath.isBlank() })
            assertEquals(66, store.pcImports().size)
            verified = 0
            requireNotNull(SharedLibrary.receivePagedWindowsCandidate(context, store, b, ownerB, staging))
            assertEquals(0, verified)
            assertEquals(527, b.backupDao().booksAll().size)
            assertEquals("chapter:5", b.readingDao().position(old.id)?.locator)
            assertEquals(66, store.pcImports().size)
            assertTrue(staging.listFiles()!!.isEmpty())
        } finally { a.close(); b.close(); root.deleteRecursively() }
    }

    @Test fun pagedWindowsBatchWithKnownSizesListsBooksWithoutDownloadingOriginals() = runBlocking {
        // #193: 160k imports must not stream every original through the phone.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "pc-known-" + UUID.randomUUID()).apply { mkdirs() }
        val cloud = File(root, "cloud").apply { mkdirs() }
        val tech = File(cloud, "_Sincronizacion").apply { mkdirs() }
        val staging = File(root, "private").apply { mkdirs() }
        val delegate = TestStore(cloud, namedOriginals = true)
        var originalReads = 0
        val store = object : SharedStore by delegate {
            override fun pcImports(): List<SharedDocumentStore.Item> = delegate.list()
                .filter { SharedPcImports.hash(it.name) != null }
            override fun verify(item: SharedDocumentStore.Item, hash: String, size: Long): Boolean {
                if (item.name.startsWith("Libro-")) originalReads++
                return delegate.verify(item, hash, size)
            }
        }
        val a = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val existing = File(cloud, "Anterior.epub").apply { writeText("Original anterior") }
            val old = BookEntity("old", "Título anterior", "Autor anterior", BookFormat.EPUB,
                existing.name, "", SharedDocumentStore.hash(existing.readBytes()), existing.length(), 1L)
            a.bookDao().insert(old)
            assertTrue(SharedLibrary.syncStore(store, a, "a".repeat(32)).errors.isEmpty())
            b.bookDao().insert(old)
            val books = (1..40).map { index ->
                val name = "Libro-%04d.epub".format(java.util.Locale.ROOT, index)
                val bytes = "Original Windows ya verificado $index".toByteArray()
                File(cloud, name).writeBytes(bytes)
                BookEntity("pc-$index", "Título $index", "Autor $index", BookFormat.EPUB,
                    name, "", SharedDocumentStore.hash(bytes), bytes.size.toLong(), index.toLong())
            }
            for (batch in books.chunked(8)) {
                val snapshot = com.javierrb35.bibliotecaia.backup.LibrarySnapshot(
                    books = batch, categories = emptyList(), tags = emptyList(),
                    collections = emptyList(), bookCategories = emptyList(), bookTags = emptyList(),
                    collectionBooks = emptyList(), annotations = emptyList(), versions = emptyList(),
                    positions = emptyList(), synopses = emptyList())
                val json = com.javierrb35.bibliotecaia.backup.CompleteBackupArchive.withMissingOriginals(
                    com.javierrb35.bibliotecaia.backup.BackupCodec.toJson(snapshot, "WindowsImporter-1", 1L),
                    batch.map { it.contentHash }.toSet())
                val output = java.io.ByteArrayOutputStream()
                java.util.zip.ZipOutputStream(output).use { zip ->
                    zip.putNextEntry(java.util.zip.ZipEntry("biblioteca.json"))
                    zip.write(json.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
                val bytes = output.toByteArray()
                File(tech, "bia-pc-import-v1-" + SharedDocumentStore.hash(bytes) + ".zip").writeBytes(bytes)
            }
            // A different size is never trusted: the whole batch stays pending.
            val first = File(cloud, books.first().fileName)
            val intact = first.readBytes()
            first.writeBytes(intact + 0)
            try {
                SharedLibrary.receivePagedWindowsCandidate(context, store, b, "b".repeat(32), staging)
                fail("A Windows original of different size must keep the batch pending")
            } catch (_: IllegalArgumentException) { }
            assertTrue(SharedPagedHeads.read(store).isEmpty())
            first.writeBytes(intact)
            originalReads = 0
            requireNotNull(SharedLibrary.receivePagedWindowsCandidate(context, store, b, "b".repeat(32), staging))
            assertEquals(0, originalReads)
            assertEquals((books.map { it.contentHash } + old.contentHash).toSet(),
                b.backupDao().booksAll().map { it.contentHash }.toSet())
            assertTrue(b.backupDao().booksAll().filter { it.id != old.id }.all { it.localPath.isBlank() })
            // Downloading one book still verifies its bytes.
            val item = store.list().single { it.name == books.first().fileName }
            val sink = File(root, "download")
            first.writeBytes(ByteArray(intact.size))
            try {
                store.extract(item, sink, books.first().contentHash, books.first().sizeBytes)
                fail("Download must reject an equal-sized corrupt original")
            } catch (_: IllegalArgumentException) { }
            first.writeBytes(intact)
            store.extract(item, sink, books.first().contentHash, books.first().sizeBytes)
            assertArrayEquals(intact, sink.readBytes())
        } finally { a.close(); b.close(); root.deleteRecursively() }
    }

    @Test fun productionPagedSyncPublishesLocalChangesAdoptsWindowsAndSkipsWhenUnchanged() = runBlocking {
        // #193 activation: routine cycle used by syncMetadata on every device.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "paged-sync-" + UUID.randomUUID()).apply { mkdirs() }
        val cloud = File(root, "cloud").apply { mkdirs() }
        val tech = File(cloud, "_Sincronizacion").apply { mkdirs() }
        val staging = File(root, "private").apply { mkdirs() }
        val delegate = TestStore(cloud, namedOriginals = true)
        var originalReads = 0
        val store = object : SharedStore by delegate {
            override fun pcImports(): List<SharedDocumentStore.Item> = delegate.list()
                .filter { SharedPcImports.hash(it.name) != null }
            override fun retirePcImport(item: SharedDocumentStore.Item): Boolean =
                SharedPcImports.hash(item.name) != null && File(item.uri.path!!).delete()
            override fun verify(item: SharedDocumentStore.Item, hash: String, size: Long): Boolean {
                if (item.name.endsWith(".epub")) originalReads++
                return delegate.verify(item, hash, size)
            }
        }
        val a = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val ownerA = "a".repeat(32)
        val ownerB = "b".repeat(32)
        try {
            val existing = File(cloud, "Anterior.epub").apply { writeText("Original anterior") }
            val old = BookEntity("old", "Título anterior", "Autor anterior", BookFormat.EPUB,
                existing.name, "", SharedDocumentStore.hash(existing.readBytes()), existing.length(), 1L)
            a.bookDao().insert(old)
            assertTrue(SharedLibrary.syncStore(store, a, ownerA).errors.isEmpty())
            // First cycle publishes A's head from its live Room.
            val first = SharedLibrary.syncPagedStore(context, store, a, ownerA, staging, 1L, null)
            assertTrue(first.ran)
            assertEquals(listOf(ownerA), SharedPagedHeads.read(store).map { it.owner })
            // Nothing changed: no reconciliation, no publication.
            val heads = SharedPagedHeads.read(store)
            assertFalse(SharedLibrary.syncPagedStore(context, store, a, ownerA, staging, 1L, first.fingerprint).ran)
            assertEquals(heads, SharedPagedHeads.read(store))
            // A local note, a position and a book first published by A reach B.
            val note = AnnotationEntity("paged-note", old.id, "chapter:2", "Cita", "Nota local A", "NOTE", 1, 1L, 30L)
            a.backupDao().insertAnnotationsIgnore(listOf(note))
            a.readingDao().savePosition(ReadingPositionEntity(old.id, "chapter:2", .2f, 30L))
            val localBytes = "Libro publicado por A".toByteArray()
            File(cloud, "Local A.epub").writeBytes(localBytes)
            val local = BookEntity("local-a", "Local A", "Autor A", BookFormat.EPUB, "Local A.epub", "",
                SharedDocumentStore.hash(localBytes), localBytes.size.toLong(), 2L)
            a.bookDao().insert(local)
            val second = SharedLibrary.syncPagedStore(context, store, a, ownerA, staging, 2L, first.fingerprint)
            assertTrue(second.ran)
            b.bookDao().insert(old)
            assertTrue(SharedLibrary.syncPagedStore(context, store, b, ownerB, staging, 1L, null).ran)
            assertEquals(note.copy(bookId = b.bookDao().findByHash(old.contentHash)!!.id),
                b.readingDao().annotation(note.id))
            assertEquals("chapter:2", b.readingDao().position(b.bookDao().findByHash(old.contentHash)!!.id)?.locator)
            assertNotNull(b.bookDao().findByHash(local.contentHash))
            // A Windows request is adopted by B without reading originals and retired.
            val books = (1..8).map { index ->
                val name = "Win-%02d.epub".format(java.util.Locale.ROOT, index)
                val bytes = "Original Windows $index".toByteArray()
                File(cloud, name).writeBytes(bytes)
                BookEntity("w-$index", "Windows $index", "Autor W", BookFormat.EPUB,
                    name, "", SharedDocumentStore.hash(bytes), bytes.size.toLong(), index.toLong())
            }
            val snapshot = com.javierrb35.bibliotecaia.backup.LibrarySnapshot(
                books = books, categories = emptyList(), tags = emptyList(),
                collections = emptyList(), bookCategories = emptyList(), bookTags = emptyList(),
                collectionBooks = emptyList(), annotations = emptyList(), versions = emptyList(),
                positions = emptyList(), synopses = emptyList())
            val json = com.javierrb35.bibliotecaia.backup.CompleteBackupArchive.withMissingOriginals(
                com.javierrb35.bibliotecaia.backup.BackupCodec.toJson(snapshot, "WindowsImporter-1", 1L),
                books.map { it.contentHash }.toSet())
            val output = java.io.ByteArrayOutputStream()
            java.util.zip.ZipOutputStream(output).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("biblioteca.json"))
                zip.write(json.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            val payload = output.toByteArray()
            File(tech, "bia-pc-import-v1-" + SharedDocumentStore.hash(payload) + ".zip").writeBytes(payload)
            originalReads = 0
            val windows = SharedLibrary.syncPagedStore(context, store, b, ownerB, staging, 1L, null)
            assertEquals(1 to 1, windows.adopted to windows.retired)
            assertEquals(0, originalReads)
            assertTrue(store.pcImports().isEmpty())
            assertTrue(books.all { b.bookDao().findByHash(it.contentHash) != null })
            assertTrue(b.backupDao().booksAll().all { it.localPath.isBlank() })
            // A converges from B's head and keeps its own note.
            assertTrue(SharedLibrary.syncPagedStore(context, store, a, ownerA, staging, 3L, second.fingerprint).ran)
            assertTrue(books.all { a.bookDao().findByHash(it.contentHash) != null })
            assertEquals(note, a.readingDao().annotation(note.id))
            assertEquals(setOf(ownerA, ownerB), SharedPagedHeads.read(store).map { it.owner }.toSet())
            // All originals preserved.
            assertEquals(10, cloud.listFiles()!!.count { it.extension == "epub" })
        } finally { a.close(); b.close(); root.deleteRecursively() }
    }

    @Test fun pagedSyncReusesVerifiedPageCacheAndOnlyDownloadsChangedPages() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "page-cache-" + UUID.randomUUID()).apply { mkdirs() }
        val cloud = File(root, "cloud").apply { mkdirs() }
        val staging = File(root, "private").apply { mkdirs() }
        val cacheA = File(root, "cache-a")
        val cacheB = File(root, "cache-b")
        val store = TestStore(cloud, namedOriginals = true)
        val a = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val previousCache = SharedPagedCatalogue.pageCache
        fun reads(cache: File, action: suspend () -> Unit): Long = runBlocking {
            SharedPagedCatalogue.pageCache = cache
            val before = SharedPagedCatalogue.remotePageReads
            action()
            SharedPagedCatalogue.remotePageReads - before
        }
        try {
            val books = (1..120).map { i ->
                val bytes = "Original $i".toByteArray()
                File(cloud, "Libro $i.epub").writeBytes(bytes)
                BookEntity("p$i", "Título $i", "Autor $i", BookFormat.EPUB, "Libro $i.epub", "",
                    SharedDocumentStore.hash(bytes), bytes.size.toLong(), i.toLong())
            }
            a.backupDao().insertBooksIgnore(books)
            assertTrue(SharedLibrary.syncStore(store, a, "a".repeat(32)).errors.isEmpty())
            // First publication: only the remote read-back of the pages just uploaded;
            // own pages are seeded, so the replay itself downloads nothing more.
            val published = reads(cacheA) { SharedLibrary.syncPagedStore(context, store, a, "a".repeat(32), staging, 1L, null) }
            val pages = cloud.walkTopDown().count { it.name.startsWith("bia-catalog-page-v1-") }.toLong()
            assertEquals(pages, published)
            // Republishing unchanged content uploads and downloads nothing.
            assertEquals(0L, reads(cacheA) { SharedLibrary.syncPagedStore(context, store, a, "a".repeat(32), staging, 5L, null) })
            // A second device downloads A's generation once.
            val first = reads(cacheB) { SharedLibrary.syncPagedStore(context, store, b, "b".repeat(32), staging, 1L, null) }
            assertTrue("first=$first", first > 0)
            assertEquals(120, b.backupDao().booksAll().size)
            // A adds one note (titles are never overwritten by peers: MetadataReconciler).
            // B fetches only the pages that changed.
            val note = AnnotationEntity("cache-note", "p7", "chapter:1", "Cita", "Nota nueva", "NOTE", 1, 1L, 5L)
            a.backupDao().insertAnnotationsIgnore(listOf(note))
            reads(cacheA) { SharedLibrary.syncPagedStore(context, store, a, "a".repeat(32), staging, 2L, null) }
            val delta = reads(cacheB) { SharedLibrary.syncPagedStore(context, store, b, "b".repeat(32), staging, 2L, null) }
            assertTrue("delta=$delta first=$first", delta in 1 until first)
            assertEquals(note, b.readingDao().annotation(note.id))
            // A damaged cached copy (same size) is ignored, re-downloaded and replaced.
            val victim = cacheB.listFiles()!!.first { it.name.startsWith("bia-catalog-page-v1-") }
            victim.writeBytes(ByteArray(victim.length().toInt()))
            val repaired = reads(cacheB) { SharedLibrary.syncPagedStore(context, store, b, "b".repeat(32), staging, 3L, null) }
            assertTrue("repaired=$repaired", repaired >= 1)
            assertEquals(victim.name.removePrefix("bia-catalog-page-v1-").removeSuffix(".json"),
                SharedDocumentStore.hash(victim.readBytes()))
            // Bounded size: least recently used pages are evicted.
            SharedPagedCatalogue.pageCache = cacheB
            SharedPagedCatalogue.trimPageCache(limit = 4096)
            assertTrue(cacheB.listFiles()!!.sumOf { it.length() } <= 4096)
        } finally {
            SharedPagedCatalogue.pageCache = previousCache
            a.close(); b.close(); root.deleteRecursively()
        }
    }

    @Test fun migrationAndReconciliationAdvanceByHashAcrossMultipleBookPages() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "paged-hash-cursor-" + UUID.randomUUID()).apply { mkdirs() }
        val cloud = File(root, "cloud").apply { mkdirs() }
        val staging = File(root, "private").apply { mkdirs() }
        val store = TestStore(cloud, namedOriginals = true)
        val a = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val c = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            // Deliberately put UUIDs outside the SHA lexical ordering; neither
            // stopping prematurely nor repeating a receipt can pass this test.
            val books = (0 until 70).map { i ->
                val file = File(cloud, "Libro-$i.epub").apply { writeText("Original sintético $i") }
                val id = if (i % 2 == 0) "!id-$i" else "z-id-$i"
                BookEntity(id, "Título $i", "Autor", BookFormat.EPUB, file.name, "",
                    SharedDocumentStore.hash(file.readBytes()), file.length(), 1L)
            }
            a.backupDao().insertBooksIgnore(books)
            assertTrue(SharedLibrary.syncStore(store, a, "a".repeat(32)).errors.isEmpty())
            val manifest = SharedLibrary.publishLegacyMigrationCandidate(context, store, staging)
            assertEquals(70L, SharedPagedCatalogue.restore(store, manifest, b, "test", staging).booksRestored)
            val head = SharedLibrary.reconcilePagedCandidate(context, store, "b".repeat(32), staging)
            assertEquals(70L, SharedPagedCatalogue.restore(store, head.manifest, c, "test", staging).booksRestored)
            val expected = books.map { it.contentHash }.toSet()
            assertEquals(expected, b.backupDao().booksAll().map { it.contentHash }.toSet())
            assertEquals(expected, c.backupDao().booksAll().map { it.contentHash }.toSet())
            for (book in books) {
                val receipt = SharedLibrary.Receipt(book.contentHash, book.fileName, book.sizeBytes)
                assertEquals(listOf(receipt), SharedPagedCatalogue.receiptClaims(store, manifest, book.contentHash, book.sizeBytes))
                assertEquals(listOf(receipt), SharedPagedCatalogue.receiptClaims(store, head.manifest, book.contentHash, book.sizeBytes))
            }
            assertTrue(staging.listFiles()!!.isEmpty())
        } finally { a.close(); b.close(); c.close(); root.deleteRecursively() }
    }

    @Test fun pagedWindowsHandoffAddsVerifiedBookWithoutReplacingExistingData() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val assets = instrumentation.context.assets
        val root = File(context.cacheDir, "paged-windows-" + UUID.randomUUID()).apply { mkdirs() }
        val cloud = File(root, "cloud").apply { mkdirs() }
        val tech = File(cloud, "_Sincronizacion").apply { mkdirs() }
        val staging = File(root, "private").apply { mkdirs() }
        val unpack = File(root, "unpack").apply { mkdirs() }
        val store = TestStore(cloud, namedOriginals = true)
        val a = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val ownerA = "a".repeat(32)
        val ownerB = "b".repeat(32)
        try {
            val existing = File(cloud, "Anterior.epub").apply { writeText("Original anterior") }
            val old = BookEntity("old", "Título anterior", "Autor anterior", BookFormat.EPUB,
                existing.name, "", SharedDocumentStore.hash(existing.readBytes()), existing.length(), 1L)
            a.bookDao().insert(old)
            a.synopsisDao().save(BookSynopsisEntity(old.id, "Argumento anterior", "user", 50L, true))
            a.readingDao().savePosition(ReadingPositionEntity(old.id, "chapter:4", .4f, 20L))
            val note = AnnotationEntity("old-note", old.id, "chapter:4", "Cita", "Nota anterior", "NOTE", 1, 1L, 10L)
            a.backupDao().insertAnnotationsIgnore(listOf(note))
            val bitmap = android.graphics.Bitmap.createBitmap(20, 30, android.graphics.Bitmap.Config.ARGB_8888)
            val cover = try { requireNotNull(com.javierrb35.bibliotecaia.ui.BookCoverLoader.jpeg(bitmap)) }
                finally { bitmap.recycle() }
            assertTrue(SharedCoverArt.publish(store, old.contentHash, cover))
            assertTrue(SharedLibrary.syncStore(store, a, ownerA).errors.isEmpty())
            val fixture = "pc-import-fixture/"
            val name = assets.open(fixture + "name.txt").bufferedReader().use { it.readText().trim() }
            val payload = assets.open(fixture + "handoff.zip").use { it.readBytes() }
            val bytes = assets.open(fixture + "original.epub").use { it.readBytes() }
            val handoff = File(tech, name).apply { writeBytes(payload) }
            val content = SharedPcImports.read(store, SharedDocumentStore.Item(name, Uri.fromFile(handoff), handoff.length()), unpack)
            val incoming = com.javierrb35.bibliotecaia.backup.BackupCodec.fromJson(content.json)
            val newBook = incoming.books.single()
            assertEquals(SharedDocumentStore.hash(bytes), newBook.contentHash)
            val before = store.list().associate { it.name to SharedDocumentStore.hash(File(it.uri.path!!).readBytes()) }
            try {
                SharedLibrary.reconcilePagedCandidate(context, store, ownerB, staging, pcHandoff = content)
                fail("A Windows handoff without its original must remain pending")
            } catch (_: IllegalArgumentException) { }
            assertTrue(SharedPagedHeads.read(store).isEmpty())
            // #193: an exact name with known identical size is listed without
            // download; a different size never is. Downloads verify SHA-256.
            val file = File(cloud, newBook.fileName).apply { writeBytes(ByteArray(bytes.size + 1)) }
            try {
                SharedLibrary.reconcilePagedCandidate(context, store, ownerB, staging, pcHandoff = content)
                fail("A Windows original of different size must remain pending")
            } catch (_: IllegalArgumentException) { }
            assertTrue(SharedPagedHeads.read(store).isEmpty())
            file.writeBytes(bytes)
            val coverFile = File(root, "new-cover.jpg").apply { writeBytes(cover) }
            val withCover = content.copy(coverFiles = mapOf(newBook.contentHash to coverFile))
            val head = SharedLibrary.reconcilePagedCandidate(context, store, ownerB, staging, pcHandoff = withCover)
            assertEquals(2L, SharedPagedCatalogue.restore(store, head.manifest, b, "test", staging).booksRestored)
            val retained = requireNotNull(b.bookDao().findByHash(old.contentHash))
            val added = requireNotNull(b.bookDao().findByHash(newBook.contentHash))
            assertEquals(old.title, retained.title)
            assertEquals("Argumento anterior", b.synopsisDao().byBook(retained.id)?.text)
            assertEquals("chapter:4", b.readingDao().position(retained.id)?.locator)
            assertEquals(note.copy(bookId = retained.id), b.readingDao().annotation(note.id))
            assertEquals("Argumento", b.synopsisDao().byBook(added.id)?.text)
            assertTrue(b.refsDao().tagNamesForBook(added.id).contains("Historia"))
            assertTrue(added.localPath.isBlank())
            assertArrayEquals(cover, SharedCoverArt.read(store, store.list(), old.contentHash))
            assertNotNull(SharedCoverArt.read(store, store.list(), added.contentHash))
            assertEquals(listOf(SharedLibrary.Receipt(added.contentHash, file.name, file.length())),
                SharedPagedCatalogue.receiptClaims(store, head.manifest, added.contentHash, added.sizeBytes))
            val repeated = SharedLibrary.reconcilePagedCandidate(context, store, ownerB, staging, pcHandoff = withCover)
            assertEquals(0L, SharedPagedCatalogue.restore(store, repeated.manifest, b, "test", staging).booksRestored)
            assertEquals(2, b.backupDao().booksAll().size)
            assertArrayEquals(payload, handoff.readBytes())
            assertArrayEquals(bytes, file.readBytes())
            val after = store.list().associate { it.name to SharedDocumentStore.hash(File(it.uri.path!!).readBytes()) }
            before.forEach { (key, hash) -> assertEquals("Preserve " + key, hash, after[key]) }
            assertEquals(1, a.backupDao().booksAll().size)
            assertTrue(staging.listFiles()!!.isEmpty())
        } finally { a.close(); b.close(); root.deleteRecursively() }
    }

    @Test fun pagedReconciliationRetainsLegacyAndPeerBooksAndRefusesCorruptGeneration() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "paged-reconciliation-" + UUID.randomUUID()).apply { mkdirs() }
        val cloud = File(root, "cloud").apply { mkdirs() }
        val staging = File(root, "private").apply { mkdirs() }
        val store = TestStore(cloud, namedOriginals = true)
        val a = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val recovered = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val ownerA = "a".repeat(32)
        val ownerB = "b".repeat(32)
        val ownerC = "c".repeat(32)
        try {
            fun original(id: String): BookEntity {
                val file = File(cloud, id + ".epub").apply { writeText("Original sintético " + id) }
                return BookEntity(id, "Título " + id, "Autor", BookFormat.EPUB, file.name, "",
                    SharedDocumentStore.hash(file.readBytes()), file.length(), 1L)
            }
            val first = original("legacy-first")
            val second = original("paged-second")
            a.bookDao().insert(first)
            a.synopsisDao().save(BookSynopsisEntity(first.id, "Argumento anterior", "user", 50L, true))
            val note = AnnotationEntity("legacy-note", first.id, "chapter:3", "Cita", "Nota anterior", "NOTE", 1, 1L, 10L)
            a.backupDao().insertAnnotationsIgnore(listOf(note))
            a.readingDao().savePosition(ReadingPositionEntity(first.id, "chapter:3", .3f, 20L))
            assertTrue(SharedLibrary.syncStore(store, a, ownerA).errors.isEmpty())
            // The upgraded writer has a new book plus a copy of the old claim.
            b.bookDao().insert(first)
            b.bookDao().insert(second)
            val claims = listOf(first, second).map { SharedLibrary.Receipt(it.contentHash, it.fileName, it.sizeBytes) }
                .sortedBy(com.javierrb35.bibliotecaia.backup.CatalogueReceiptCodec::key)
            val headB = com.javierrb35.bibliotecaia.backup.CatalogueExporter(b)
                .prepareWithReceipts(staging, claims.asSequence()).use {
                    SharedPagedHeads.publish(store, ownerB, it, staging, emptyList())
                }
            val before = store.list().associate { it.name to SharedDocumentStore.hash(File(it.uri.path!!).readBytes()) }
            val combined = SharedLibrary.reconcilePagedCandidate(context, store, ownerC, staging)
            assertEquals(listOf(headB, combined), SharedPagedHeads.read(store))
            assertEquals(2L, SharedPagedCatalogue.restore(store, combined.manifest, recovered, "test", staging).booksRestored)
            assertEquals(setOf(first.contentHash, second.contentHash),
                recovered.backupDao().booksAll().map { it.contentHash }.toSet())
            val old = requireNotNull(recovered.bookDao().findByHash(first.contentHash))
            assertEquals("Argumento anterior", recovered.synopsisDao().byBook(old.id)?.text)
            assertEquals("chapter:3", recovered.readingDao().position(old.id)?.locator)
            assertEquals(note.copy(bookId = old.id), recovered.readingDao().annotation(note.id))
            for (book in listOf(first, second)) {
                assertEquals(listOf(SharedLibrary.Receipt(book.contentHash, book.fileName, book.sizeBytes)),
                    SharedPagedCatalogue.receiptClaims(store, combined.manifest, book.contentHash, book.sizeBytes))
            }
            val after = store.list().associate { it.name to SharedDocumentStore.hash(File(it.uri.path!!).readBytes()) }
            before.forEach { (name, hash) -> assertEquals("Preserve " + name, hash, after[name]) }
            // Replaying the same generations cannot duplicate a book or receipt.
            val repeated = SharedLibrary.reconcilePagedCandidate(context, store, ownerC, staging)
            assertEquals(0L, SharedPagedCatalogue.restore(store, repeated.manifest, recovered, "test", staging).booksRestored)
            assertEquals(2, recovered.backupDao().booksAll().size)
            val manifest = store.catalogueDocuments().single { it.name == headB.manifest }
            val file = File(manifest.uri.path!!)
            val bytes = file.readBytes()
            file.writeBytes(bytes.copyOf().apply { this[lastIndex] = 0 })
            val priorHeads = store.catalogueDocuments().filter { SharedPagedHeads.isName(it.name) }.map { it.name }.toSet()
            try {
                SharedLibrary.reconcilePagedCandidate(context, store, ownerC, staging)
                fail("A corrupt peer manifest must block reconciliation")
            } catch (_: IllegalArgumentException) { }
            assertEquals(priorHeads, store.catalogueDocuments().filter { SharedPagedHeads.isName(it.name) }.map { it.name }.toSet())
            file.writeBytes(bytes)
            assertTrue(staging.listFiles()!!.isEmpty())
            assertEquals(2, recovered.backupDao().booksAll().size)
        } finally { a.close(); b.close(); recovered.close(); root.deleteRecursively() }
    }

    @Test fun legacyMigrationCandidatePreservesTwoWritersOriginalsAndHistory() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "legacy-paged-migration-" + UUID.randomUUID()).apply { mkdirs() }
        val cloud = File(root, "cloud").apply { mkdirs() }
        val staging = File(root, "private").apply { mkdirs() }
        val store = TestStore(cloud, namedOriginals = true)
        val a = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val recovered = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val ownerA = "a".repeat(32)
        val ownerB = "b".repeat(32)
        try {
            val epub = File(cloud, "Anterior.epub").apply { writeText("Original EPUB sintético anterior") }
            val mobi = File(cloud, "Anterior.mobi").apply { writeText("Original MOBI sintético anterior") }
            fun book(id: String, file: File, format: BookFormat) = BookEntity(id, "Título " + id, "Autor",
                format, file.name, "", SharedDocumentStore.hash(file.readBytes()), file.length(), 1L)
            val first = book("existing-epub", epub, BookFormat.EPUB)
            val second = book("existing-mobi", mobi, BookFormat.MOBI)
            a.bookDao().insert(first)
            b.bookDao().insert(second)
            val synopsis = BookSynopsisEntity(first.id, "Argumento escrito por el propietario", "user", 50L, true)
            a.synopsisDao().save(synopsis)
            val annotation = AnnotationEntity("old-note", first.id, "chapter:2", "Cita", "Nota", "NOTE", 1, 1L, 10L)
            a.backupDao().insertAnnotationsIgnore(listOf(annotation))
            a.readingDao().savePosition(ReadingPositionEntity(first.id, "chapter:4", .4f, 20L))
            val history = ReadingActivityEntity("old-event", "old-session", second.contentHash, ownerB, 1000L, 3000L,
                "Europe/Madrid", "VISUAL_ESTIMATED")
            b.readingActivityDao().record(listOf(history))
            assertTrue(SharedLibrary.syncStore(store, a, ownerA).errors.isEmpty())
            assertTrue(SharedLibrary.syncStore(store, b, ownerB).errors.isEmpty())
            val before = store.list().associate { it.name to SharedDocumentStore.hash(File(it.uri.path!!).readBytes()) }
            assertTrue(before.keys.any { it.startsWith("bia-state-" + ownerA) })
            assertTrue(before.keys.any { it.startsWith("bia-state-" + ownerB) })
            assertTrue(before.keys.any { it.startsWith("bia-history-") })
            val oldBytes = epub.readBytes()
            // An equal-sized corrupt source must block the candidate before
            // any catalogue pages are published.
            epub.writeBytes(ByteArray(oldBytes.size))
            try {
                SharedLibrary.publishLegacyMigrationCandidate(context, store, staging)
                fail("A corrupt previous original must block migration")
            } catch (_: IllegalArgumentException) { }
            assertTrue(store.catalogueDocuments().isEmpty())
            assertTrue(staging.listFiles()!!.isEmpty())
            epub.writeBytes(oldBytes)
            // A second observation of the original listing cannot be treated
            // as a distributed lock. Detect visible source changes and stop.
            var changed = false
            val unstable = object : SharedStore by store {
                override fun verify(item: SharedDocumentStore.Item, hash: String, size: Long): Boolean {
                    if (item.name == epub.name) changed = true
                    return store.verify(item, hash, size)
                }
                override fun list(): List<SharedDocumentStore.Item> = store.list().map {
                    if (changed && it.name.startsWith("bia-state-")) it.copy(modifiedAt = (it.modifiedAt ?: 0L) + 1L)
                    else it
                }
            }
            try {
                SharedLibrary.publishLegacyMigrationCandidate(context, unstable, staging)
                fail("A changing legacy listing must block migration")
            } catch (_: IllegalArgumentException) { }
            assertTrue(changed)
            assertTrue(store.catalogueDocuments().isEmpty())
            assertTrue(staging.listFiles()!!.isEmpty())
            val name = SharedLibrary.publishLegacyMigrationCandidate(context, store, staging)
            assertTrue(name.startsWith("bia-catalog-manifest-v4-"))
            assertTrue(staging.listFiles()!!.isEmpty())
            val after = store.list().associate { it.name to SharedDocumentStore.hash(File(it.uri.path!!).readBytes()) }
            before.forEach { (file, hash) -> assertEquals("Preserve " + file, hash, after[file]) }
            assertEquals(2L, SharedPagedCatalogue.restore(store, name, recovered, "test", staging).booksRestored)
            assertEquals(setOf(first.contentHash, second.contentHash), recovered.backupDao().booksAll().map { it.contentHash }.toSet())
            val restored = requireNotNull(recovered.bookDao().findByHash(first.contentHash))
            assertEquals(synopsis.text, recovered.synopsisDao().byBook(restored.id)?.text)
            assertEquals("chapter:4", recovered.readingDao().position(restored.id)?.locator)
            assertEquals(annotation.copy(bookId = restored.id), recovered.readingDao().annotation(annotation.id))
            assertEquals(listOf(SharedLibrary.Receipt(first.contentHash, epub.name, epub.length())),
                SharedPagedCatalogue.receiptClaims(store, name, first.contentHash, first.sizeBytes))
            assertEquals(listOf(SharedLibrary.Receipt(second.contentHash, mobi.name, mobi.length())),
                SharedPagedCatalogue.receiptClaims(store, name, second.contentHash, second.sizeBytes))
            assertTrue(SharedReadingHistory.reconcile(store, recovered, store.list()))
            assertEquals(listOf(history), recovered.readingActivityDao().all())
            assertEquals(0L, SharedPagedCatalogue.restore(store, name, recovered, "test", staging).booksRestored)
            // Legacy readers still see both originals and recover their data;
            // this candidate has not activated a new catalogue format.
            assertTrue(SharedLibrary.syncStore(store, a, ownerA).errors.isEmpty())
            assertEquals(2, a.backupDao().booksAll().size)
            assertEquals(synopsis.text, a.synopsisDao().byBook(first.id)?.text)
            assertTrue(staging.listFiles()!!.isEmpty())
        } finally { a.close(); b.close(); recovered.close(); root.deleteRecursively() }
    }

    @Test fun windowsMassImportDrains66HandoffsWithUnknownOriginalSizes() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "pc-bulk-" + UUID.randomUUID()).apply { mkdirs() }
        val cloud = File(root, "cloud").apply { mkdirs() }
        val tech = File(cloud, "_Sincronizacion").apply { mkdirs() }
        val delegate = TestStore(cloud, namedOriginals = true)
        var originalReads = 0
        val store = object : SharedStore by delegate {
            override fun list() = delegate.list().map {
                if (it.name.endsWith(".epub")) it.copy(size = -1L) else it
            }
            override fun verify(item: SharedDocumentStore.Item, hash: String, size: Long): Boolean {
                if (item.name.endsWith(".epub")) originalReads++
                return delegate.verify(item, hash, size)
            }
        }
        val a = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val books = (1..526).map { index ->
                val name = "Libro-%04d.epub".format(java.util.Locale.ROOT, index)
                val bytes = "Original sintético verificable $index".toByteArray()
                File(cloud, name).writeBytes(bytes)
                BookEntity("pc-$index", "Título $index", "Autor $index", BookFormat.EPUB,
                    name, "", SharedDocumentStore.hash(bytes), bytes.size.toLong(), index.toLong())
            }
            val batches = books.chunked(8)
            assertEquals(66, batches.size)
            assertEquals(SharedLibrary.CatalogRepairOutcome.RETRY,
                SharedLibrary.pcImportContinuation(pending = true, progressed = false))
            for ((index, batch) in batches.withIndex()) {
                val snapshot = com.javierrb35.bibliotecaia.backup.LibrarySnapshot(
                    books = batch, categories = emptyList(), tags = emptyList(),
                    collections = emptyList(), bookCategories = emptyList(), bookTags = emptyList(),
                    collectionBooks = emptyList(), annotations = emptyList(), versions = emptyList(),
                    positions = emptyList(), synopses = emptyList())
                val json = com.javierrb35.bibliotecaia.backup.CompleteBackupArchive.withMissingOriginals(
                    com.javierrb35.bibliotecaia.backup.BackupCodec.toJson(snapshot, "WindowsImporter-1", 1L),
                    batch.map { it.contentHash }.toSet())
                val output = java.io.ByteArrayOutputStream()
                java.util.zip.ZipOutputStream(output).use { zip ->
                    zip.putNextEntry(java.util.zip.ZipEntry("biblioteca.json"))
                    zip.write(json.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
                val bytes = output.toByteArray()
                val handoff = File(tech, "bia-pc-import-v1-" + SharedDocumentStore.hash(bytes) + ".zip")
                    .apply { writeBytes(bytes) }
                val stage = File(root, "stage-$index").apply { mkdirs() }
                try {
                    val item = SharedDocumentStore.Item(handoff.name, Uri.fromFile(handoff), -1L)
                    val content = SharedPcImports.read(store, item, stage)
                    val result = SharedLibrary.migrateZipStore(store, a, "a".repeat(32), content, strictExternal = true)
                    assertTrue(result.errors.toString(), result.errors.isEmpty())
                    assertEquals(batch.map { it.contentHash }.toSet(), result.verifiedNow)
                    assertTrue(handoff.delete())
                    assertEquals(
                        if (index == batches.lastIndex) SharedLibrary.CatalogRepairOutcome.DONE else SharedLibrary.CatalogRepairOutcome.CONTINUE,
                        SharedLibrary.pcImportContinuation(index != batches.lastIndex, true))
                } finally { stage.deleteRecursively() }
            }
            assertEquals(526, originalReads) // exact filename avoids a scan of 526 unknown-size streams per book
            assertEquals(526, a.backupDao().booksAll().size)
            val peer = SharedLibrary.readCatalogueStore(store, b)
            assertTrue(peer.errors.toString(), peer.errors.isEmpty())
            assertEquals(books.map { it.contentHash }.toSet(), peer.hashes)
            assertEquals(books.map { it.title to it.authors }.toSet(),
                b.backupDao().booksAll().map { it.title to it.authors }.toSet())
            assertEquals(526, cloud.listFiles()!!.count { it.extension == "epub" })
            assertEquals(0, tech.listFiles()!!.count { it.name.startsWith("bia-pc-import-") })
            assertEquals(526, originalReads) // catalogue read on second device never downloads originals
        } finally { a.close(); b.close(); root.deleteRecursively() }
    }

    @Test fun windowsHandoffKeepsRequestUntilClassificationIsDurablyQueued() = runBlocking {
        var queued = false
        var attempts = 0
        var retireCalls = 0
        try {
            SharedPcImports.finish(queued, enqueue = {
                attempts++
                error("Queue unavailable")
            }, markQueued = { queued = true }, retire = { retireCalls++; true })
            fail("A failed enqueue must propagate")
        } catch (_: IllegalStateException) { }
        assertFalse(queued)
        assertEquals(0, retireCalls)
        assertFalse(SharedPcImports.finish(queued, enqueue = { attempts++ },
            markQueued = { queued = true }, retire = { retireCalls++; false }))
        assertTrue(queued)
        assertEquals(2, attempts)
        assertTrue(SharedPcImports.finish(queued, enqueue = { attempts++ },
            markQueued = { queued = true }, retire = { retireCalls++; true }))
        assertEquals(2, attempts)
        assertEquals(2, retireCalls)
    }

    @Test fun windowsProducerFixtureIsAcceptedByAndroidWithoutConversion() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val assets = instrumentation.context.assets
        val fixture = "pc-import-fixture/"
        val root = File(context.cacheDir, "pc-cross-" + UUID.randomUUID()).apply { mkdirs() }
        val cloud = File(root, "cloud").apply { mkdirs() }
        val technical = File(cloud, "_Sincronizacion").apply { mkdirs() }
        val store = TestStore(cloud, namedOriginals = true)
        val a = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val name = assets.open(fixture + "name.txt").bufferedReader().use { it.readText().trim() }
            val payload = assets.open(fixture + "handoff.zip").use { it.readBytes() }
            val bytes = assets.open(fixture + "original.epub").use { it.readBytes() }
            val hash = SharedDocumentStore.hash(bytes)
            assertEquals(SharedPcImports.hash(name), SharedDocumentStore.hash(payload))
            val handoff = File(technical, name).apply { writeBytes(payload) }
            val stage = File(root, "stage").apply { mkdirs() }
            val item = SharedDocumentStore.Item(name, Uri.fromFile(handoff), handoff.length())
            val content = SharedPcImports.read(store, item, stage)
            // Cloud DocumentsProvider may omit COLUMN_SIZE although the
            // immutable handoff is fully available. Exact hash remains required.
            val noSize = File(root, "no-size").apply { mkdirs() }
            val unknown = SharedPcImports.read(store, item.copy(size = -1L), noSize)
            assertEquals(content.json, unknown.json)
            val bad = File(root, "bad-size").apply { mkdirs() }
            try {
                SharedPcImports.read(store, item.copy(size = item.size + 1), bad)
                fail("A wrong advertised size must not be accepted")
            } catch (_: IllegalArgumentException) { }
            val corrupt = File(root, "corrupt-handoff").apply { writeBytes(payload.copyOf().also {
                it[0] = (it[0].toInt() xor 1).toByte()
            }) }
            val corruptStage = File(root, "corrupt-stage").apply { mkdirs() }
            try {
                SharedPcImports.read(store, item.copy(uri = Uri.fromFile(corrupt), size = -1L), corruptStage)
                fail("An unknown-size corrupt handoff must not be accepted")
            } catch (_: IllegalArgumentException) { }
            assertTrue(SharedPcImports.matchesVerifiedSize(-1L, item.size))
            assertFalse(SharedPcImports.matchesVerifiedSize(item.size + 1, item.size))
            assertFalse(SharedPcImports.matchesVerifiedSize(-1L, 0L))
            assertFalse(SharedPcImports.matchesVerifiedSize(-1L, SharedPcImports.MAX_BYTES + 1))
            assertEquals(setOf(hash), content.missingHashes)
            assertEquals("a".repeat(32), SharedPcImports.catalogOwner(content))
            assertTrue(SharedPcImports.shouldEnqueue(content, "a".repeat(32)))
            assertFalse(SharedPcImports.shouldEnqueue(content, "b".repeat(32)))
            assertTrue(SharedPcImports.mayRetire(content, "a".repeat(32)))
            assertFalse(SharedPcImports.mayRetire(content, "b".repeat(32)))
            // #193: without indice.csv every incoming book is queued for IA;
            // a verified index match is not. Foreign or malformed hashes are refused.
            assertEquals(setOf(hash), SharedPcImports.classificationHashes(content))
            fun withIndexed(vararg hashes: String) = content.copy(json = org.json.JSONObject(content.json).apply {
                getJSONObject("manifest").put("pcIndexedHashes", org.json.JSONArray(hashes.toList()))
            }.toString())
            val indexed = withIndexed(hash)
            SharedPcImports.validate(indexed)
            assertEquals(setOf(hash), SharedPcImports.indexedHashes(indexed))
            assertTrue(SharedPcImports.classificationHashes(indexed).isEmpty())
            for (bad in listOf(withIndexed("f".repeat(64)), withIndexed(hash, hash), withIndexed("X"))) {
                try {
                    SharedPcImports.validate(bad)
                    fail("A PC index declaration must only name the handoff's own books")
                } catch (_: IllegalArgumentException) { }
            }
            val original = File(cloud, "Libro.epub").apply { writeBytes(bytes) }
            // Non-recipient B can publish first, even with A offline.
            val result = SharedLibrary.migrateZipStore(store, b, "b".repeat(32), content, strictExternal = true)
            assertTrue(result.errors.toString(), result.errors.isEmpty())
            // #193: the real Windows producer declares the installed name; Android
            // lists it by exact name+size without downloading (verified on download).
            assertTrue(hash in result.hashes)
            assertFalse(hash in result.verifiedNow)
            assertTrue(SharedLibrary.syncStore(store, a, "a".repeat(32)).errors.isEmpty())
            val accepted = SharedLibrary.migrateZipStore(store, a, "a".repeat(32), content, strictExternal = true)
            assertTrue(accepted.errors.toString(), accepted.errors.isEmpty())
            assertEquals(1, a.backupDao().booksAll().size)
            val book = b.backupDao().booksAll().single()
            assertEquals(hash, book.contentHash)
            assertEquals("Título PC", book.title)
            assertEquals("Autor PC", book.authors)
            assertEquals("", book.localPath)
            assertEquals("Argumento", b.synopsisDao().byBook(book.id)?.text)
            assertTrue(b.refsDao().tagNamesForBook(book.id).contains("Historia"))
            assertEquals(hash, SharedDocumentStore.hash(original.readBytes()))
            assertEquals(1, cloud.listFiles()!!.count { it.extension == "epub" })
        } finally { a.close(); b.close(); root.deleteRecursively() }
    }

    @Test fun windowsHandoffPublishesOnlyVerifiedNativeOriginalsAndConverges() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "pc-import-182-" + UUID.randomUUID()).apply { mkdirs() }
        val cloud = File(root, "cloud").apply { mkdirs() }
        val tech = File(cloud, "_Sincronizacion").apply { mkdirs() }
        val store = TestStore(cloud, namedOriginals = true)
        val a = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val existing = File(cloud, "existing.epub").apply { writeText("Existing user original") }
            val old = BookEntity("existing", "Edición del usuario", "Autor", BookFormat.EPUB, existing.name, "",
                SharedDocumentStore.hash(existing.readBytes()), existing.length(), 1L)
            a.bookDao().insert(old)
            a.readingDao().savePosition(ReadingPositionEntity(old.id, "chapter:5", .4f, 20L))
            val savedSynopsis = BookSynopsisEntity(old.id, "Argumento del usuario", "gemini", 50L, true)
            a.synopsisDao().save(savedSynopsis)
            val baselineOriginal = existing.readBytes()
            val category = CategoryEntity("old-category", "Categoría previa")
            val tag = TagEntity("old-tag", "Etiqueta previa")
            val collection = CollectionEntity("old-collection", "Colección previa", 1L)
            val dao = a.backupDao()
            dao.insertCategoriesIgnore(listOf(category))
            dao.insertTagsIgnore(listOf(tag))
            dao.insertCollectionsIgnore(listOf(collection))
            dao.insertBookCategoriesIgnore(listOf(BookCategoryCrossRef(old.id, category.id)))
            dao.insertBookTagsIgnore(listOf(BookTagCrossRef(old.id, tag.id)))
            dao.insertCollectionBooksIgnore(listOf(CollectionBookCrossRef(collection.id, old.id)))
            val marks = listOf(
                AnnotationEntity("old-note", old.id, "chapter:5", "Texto de nota", "Nota anterior", "NOTE", 1, 1L, 10L),
                AnnotationEntity("old-highlight", old.id, "chapter:6", "Texto subrayado", "", "HIGHLIGHT", 2, 1L, 10L),
                AnnotationEntity("old-bookmark", old.id, "chapter:7", "", "", "BOOKMARK", 0, 1L, 10L))
            val version = AnnotationVersionEntity("old-version", "old-note", "Versión anterior", 2, 5L)
            dao.insertAnnotationsIgnore(marks)
            dao.insertVersionsIgnore(listOf(version))
            val bitmap = android.graphics.Bitmap.createBitmap(20, 30, android.graphics.Bitmap.Config.ARGB_8888)
            val oldCover = try { requireNotNull(com.javierrb35.bibliotecaia.ui.BookCoverLoader.jpeg(bitmap)) }
                finally { bitmap.recycle() }
            assertTrue(SharedCoverArt.publish(store, old.contentHash, oldCover))
            suspend fun assertPreserved(db: AppDatabase, position: String = "chapter:5") {
                val prior = requireNotNull(db.bookDao().findByHash(old.contentHash))
                assertEquals(old.title, prior.title)
                assertEquals(savedSynopsis.text, db.synopsisDao().byBook(prior.id)?.text)
                assertEquals(position, db.readingDao().position(prior.id)?.locator)
                assertTrue(db.backupDao().bookCategoryPairs().any { it.bookId == prior.id && it.categoryId == category.id })
                assertTrue(db.backupDao().bookTagPairs().any { it.bookId == prior.id && it.tagId == tag.id })
                assertTrue(db.backupDao().collectionBookPairs().any { it.bookId == prior.id && it.collectionId == collection.id })
                marks.forEach { original ->
                    assertEquals(original.copy(bookId = prior.id), db.readingDao().annotation(original.id))
                }
                assertTrue(db.backupDao().versionsAll().contains(version))
                assertArrayEquals(baselineOriginal, existing.readBytes())
                assertArrayEquals(oldCover, SharedCoverArt.read(store, store.list(), old.contentHash))
            }
            assertTrue(SharedLibrary.syncStore(store, a, "a".repeat(32)).errors.isEmpty())
            assertTrue(SharedLibrary.syncStore(store, b, "b".repeat(32)).errors.isEmpty())
            assertPreserved(a)
            assertPreserved(b)
            val bytes = "Verified new PC original".toByteArray()
            val hash = SharedDocumentStore.hash(bytes)
            val book = BookEntity("pc-id", "Título PC", "Autor PC", BookFormat.EPUB,
                "pc.epub", "", hash, bytes.size.toLong(), 2L)
            val snapshot = com.javierrb35.bibliotecaia.backup.LibrarySnapshot(
                books = listOf(book), categories = emptyList(),
                tags = listOf(TagEntity("pc-tag", "Historia")), collections = emptyList(),
                bookCategories = emptyList(), bookTags = listOf(BookTagCrossRef(book.id, "pc-tag")),
                collectionBooks = emptyList(), annotations = emptyList(), versions = emptyList(),
                positions = emptyList(), synopses = listOf(BookSynopsisEntity(book.id, "Argumento PC", "calibre", 2L, false)))
            val json = com.javierrb35.bibliotecaia.backup.CompleteBackupArchive.withMissingOriginals(
                com.javierrb35.bibliotecaia.backup.BackupCodec.toJson(snapshot, "WindowsImporter-1", 2L), setOf(hash))
            val output = java.io.ByteArrayOutputStream()
            java.util.zip.ZipOutputStream(output).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("biblioteca.json"))
                zip.write(json.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            val payload = output.toByteArray()
            val handoff = File(tech, "bia-pc-import-v1-" + SharedDocumentStore.hash(payload) + ".zip")
                .apply { writeBytes(payload) }
            val stage = File(root, "stage").apply { mkdirs() }
            val item = SharedDocumentStore.Item(handoff.name, Uri.fromFile(handoff), handoff.length())
            val content = SharedPcImports.read(store, item, stage)
            assertEquals(setOf(hash), content.missingHashes)
            // A PC handoff must not import history through the expanded archive schema.
            val injected = com.javierrb35.bibliotecaia.data.ReadingActivityEntity(
                "pc-injected", "pc-session", hash, "pc", 1L, 2L, "UTC", "MANUAL")
            val invalidHandoffs = listOf(content.copy(readingActivity = listOf(injected)),
                content.copy(json = com.javierrb35.bibliotecaia.backup.BackupCodec.toJson(
                    snapshot.copy(readingActivity = listOf(injected)), "WindowsImporter-1", 2L)))
            for (invalid in invalidHandoffs) {
                try {
                    SharedLibrary.migrateZipStore(store, a, "a".repeat(32), invalid, strictExternal = true)
                    fail("A PC handoff must never inject reading activity")
                } catch (_: IllegalArgumentException) { }
            }
            assertTrue(a.readingActivityDao().all().isEmpty())
            // Metadata can arrive before Drive's original: no phantom catalogue entry.
            try {
                SharedLibrary.migrateZipStore(store, a, "a".repeat(32), content, strictExternal = true)
                fail("An absent original must not be accepted")
            } catch (_: IllegalArgumentException) { }
            assertEquals(1, a.backupDao().booksAll().size)
            val original = File(cloud, "pc.epub").apply { writeBytes(ByteArray(bytes.size + 1) { 0 }) }
            try {
                SharedLibrary.migrateZipStore(store, a, "a".repeat(32), content, strictExternal = true)
                fail("An original of different size must not be accepted")
            } catch (_: IllegalArgumentException) { }
            assertEquals(1, a.backupDao().booksAll().size)
            original.writeBytes(bytes)
            val result = SharedLibrary.migrateZipStore(store, a, "a".repeat(32), content, strictExternal = true)
            assertTrue(result.errors.toString(), result.errors.isEmpty())
            // #193: listed by exact name and size without downloading it;
            // never reported as byte-verified, and a download still verifies.
            assertTrue(hash in result.hashes)
            assertFalse(hash in result.verifiedNow)
            val listedItem = store.list().single { it.name == "pc.epub" }
            original.writeBytes(ByteArray(bytes.size) { 1 })
            val sink = File(root, "download-check")
            try {
                store.extract(listedItem, sink, hash, bytes.size.toLong())
                fail("A download must verify the listed Windows original")
            } catch (_: IllegalArgumentException) { }
            original.writeBytes(bytes)
            store.extract(listedItem, sink, hash, bytes.size.toLong())
            assertArrayEquals(bytes, sink.readBytes())
            sink.delete()
            assertEquals(2, cloud.listFiles()!!.count { it.extension == "epub" })
            assertEquals("chapter:5", a.readingDao().position(old.id)?.locator)
            assertEquals("Argumento del usuario", a.synopsisDao().byBook(old.id)?.text)
            assertEquals("Título PC", a.backupDao().booksAll().single { it.contentHash == hash }.title)
            assertTrue(SharedLibrary.syncStore(store, b, "b".repeat(32)).errors.isEmpty())
            val peer = b.backupDao().booksAll().single { it.contentHash == hash }
            assertEquals("Autor PC", peer.authors)
            assertEquals("", peer.localPath)
            assertEquals("Argumento PC", b.synopsisDao().byBook(peer.id)?.text)
            assertTrue(b.refsDao().tagNamesForBook(peer.id).contains("Historia"))
            assertPreserved(a)
            assertPreserved(b)
            // Submit the already-present original under another id with conflicting
            // bibliographic metadata: a PC import is not a user metadata edit.
            val duplicate = old.copy(id = "pc-duplicate-old", title = "No sustituir", authors = "Otro autor", addedAt = 999L)
            val duplicateTag = TagEntity("duplicate-pc-tag", "No incorporar")
            val duplicateSnapshot = snapshot.copy(books = listOf(duplicate),
                tags = listOf(duplicateTag), bookTags = listOf(BookTagCrossRef(duplicate.id, duplicateTag.id)),
                synopses = listOf(BookSynopsisEntity(duplicate.id, "Argumento no autorizado", "calibre", 999L, false)))
            val duplicateHandoff = content.copy(json = com.javierrb35.bibliotecaia.backup.CompleteBackupArchive.withMissingOriginals(
                com.javierrb35.bibliotecaia.backup.BackupCodec.toJson(duplicateSnapshot, "WindowsImporter-1", 999L),
                setOf(old.contentHash)), missingHashes = setOf(old.contentHash))
            assertTrue(SharedLibrary.migrateZipStore(store, b, "b".repeat(32), duplicateHandoff, strictExternal = true).errors.isEmpty())
            assertEquals(2, b.backupDao().booksAll().size)
            assertFalse(b.refsDao().tagNamesForBook(old.id).contains(duplicateTag.name))
            assertPreserved(b)
            assertTrue(SharedLibrary.syncStore(store, a, "a".repeat(32)).errors.isEmpty())
            assertPreserved(a)
            // A stale PC package must not reintroduce removed tags or change
            // an existing synopsis, reading position or successful IA marker.
            b.synopsisDao().save(BookSynopsisEntity(peer.id, "Argumento editado", "gemini", 100L, true))
            b.readingDao().savePosition(ReadingPositionEntity(peer.id, "chapter:3", .3f, 100L))
            val classified = BookClassificationEntity(peer.id, BookClassificationEntity.STATUS_CLASSIFIED,
                BookClassificationEntity.BASIS_AI, "gemini", 100L)
            b.classificationDao().save(classified)
            val staleTag = TagEntity("late-pc-tag", "Etiqueta PC tardía")
            val stale = content.copy(json = com.javierrb35.bibliotecaia.backup.CompleteBackupArchive.withMissingOriginals(
                com.javierrb35.bibliotecaia.backup.BackupCodec.toJson(snapshot.copy(
                    tags = listOf(staleTag), bookTags = listOf(BookTagCrossRef(book.id, staleTag.id))),
                    "WindowsImporter-1", 200L), setOf(hash)))
            val retry = SharedLibrary.migrateZipStore(store, b, "b".repeat(32), stale, strictExternal = true)
            assertTrue(retry.errors.toString(), retry.errors.isEmpty())
            assertEquals(2, b.backupDao().booksAll().size)
            assertFalse(b.refsDao().tagNamesForBook(peer.id).contains(staleTag.name))
            assertEquals("Argumento editado", b.synopsisDao().byBook(peer.id)?.text)
            assertEquals("chapter:3", b.readingDao().position(peer.id)?.locator)
            assertEquals(classified, b.classificationDao().byBook(peer.id))
            assertEquals(hash, SharedDocumentStore.hash(original.readBytes()))
            assertEquals(2, cloud.listFiles()!!.count { it.extension == "epub" })
            assertPreserved(b)
            // The PC may have been offline through a permanent deletion.
            // A late verified original must not resurrect the deleted hash.
            assertNotNull(BookDeletion.remove(b, peer.id))
            assertTrue(SharedLibrary.syncStore(store, b, "b".repeat(32)).errors.isEmpty())
            val late = SharedLibrary.migrateZipStore(store, a, "a".repeat(32), content, strictExternal = true)
            assertTrue(late.errors.toString(), late.errors.isEmpty())
            assertNull(a.bookDao().findByHash(hash))
            assertTrue(a.backupDao().deletedBooksAll().any { it.contentHash == hash })
            // Restrict the handoff contract: no backup/reading state from a PC.
            val modified = content.copy(json = com.javierrb35.bibliotecaia.backup.CompleteBackupArchive.withMissingOriginals(
                com.javierrb35.bibliotecaia.backup.BackupCodec.toJson(snapshot.copy(positions =
                    listOf(ReadingPositionEntity(book.id, "chapter:9", .9f, 200L))), "WindowsImporter-1", 2L), setOf(hash)))
            try {
                SharedPcImports.validate(modified)
                fail("Reading state is not allowed in a PC handoff")
            } catch (_: IllegalArgumentException) { }
        } finally { a.close(); b.close(); root.deleteRecursively() }
    }

    @Test fun readingStatusReconcilesAcrossExistingDevicesAndOfflineEdits() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "status-sync-" + UUID.randomUUID()).apply { mkdirs() }
        val cloud = File(root, "cloud").apply { mkdirs() }
        val store = TestStore(cloud, namedOriginals = true)
        val a = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val original = File(cloud, "fixture.epub").apply { writeText("Original fixture") }
            val hash = SharedDocumentStore.hash(original.readBytes())
            val base = BookEntity("book-a", "Libro", null, BookFormat.EPUB, original.name, "",
                hash, original.length(), 1L)
            a.bookDao().insert(base)
            b.bookDao().insert(base.copy(id = "book-b", favorite = true))
            suspend fun sync(db: AppDatabase, owner: String) {
                val result = SharedLibrary.syncStore(store, db, owner.repeat(32))
                assertTrue(result.errors.toString(), result.errors.isEmpty())
            }
            sync(a, "a")
            sync(b, "b")
            a.readingDao().setReadingStatus("book-a", "WANT_TO_READ", 100L)
            sync(a, "a")
            sync(b, "b")
            assertEquals(ReadingStatus.WANT_TO_READ, b.bookDao().findById("book-b")!!.readingStatus)
            assertTrue(b.bookDao().findById("book-b")!!.favorite)
            // Both devices modify their own copy while disconnected.
            a.readingDao().setReadingStatus("book-a", "ABANDONED", 200L)
            b.readingDao().setReadingStatus("book-b", "FINISHED", 300L)
            sync(a, "a")
            sync(b, "b")
            sync(a, "a")
            assertEquals(ReadingStatus.FINISHED, a.bookDao().findById("book-a")!!.readingStatus)
            assertEquals(ReadingStatus.FINISHED, b.bookDao().findById("book-b")!!.readingStatus)
            // Explicitly resetting to library is a newer choice, not a legacy default.
            b.readingDao().setReadingStatus("book-b", "PENDING", 400L)
            sync(b, "b")
            sync(a, "a")
            assertEquals(ReadingStatus.PENDING, a.bookDao().findById("book-a")!!.readingStatus)
            assertEquals(400L, a.bookDao().findById("book-a")!!.readingStatusUpdatedAt)
            assertEquals(hash, SharedDocumentStore.hash(original.readBytes()))
            assertEquals(1, a.backupDao().booksAll().size)
            assertEquals(1, b.backupDao().booksAll().size)
        } finally { a.close(); b.close(); root.deleteRecursively() }
    }

    @Test fun readingHistoryConvergesAfterOfflineReadingWithoutNewFilesPerEvent() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "history-sync-" + UUID.randomUUID()).apply { mkdirs() }
        val store = TestStore(root, namedOriginals = true)
        val a = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val hash = "c".repeat(64)
        val first = ReadingActivityEntity("event-a", "session-a", hash, "a", 1000, 3000,
            "Europe/Madrid", "VISUAL_ESTIMATED", com.javierrb35.bibliotecaia.data.ReadingAdvanceEvidence("b".repeat(64), 100, 200).encode())
        val second = ReadingActivityEntity("event-b", "session-b", hash, "b", 2000, 4000,
            "Europe/Madrid", "VISUAL_ESTIMATED")
        val ownerA = "a".repeat(32)
        val ownerB = "b".repeat(32)
        try {
            // Both devices have offline activity before either publishes.
            // No catalogue row: history must survive even a removed book.
            a.readingActivityDao().record(listOf(first))
            b.readingActivityDao().record(listOf(second))
            assertTrue(SharedLibrary.syncStore(store, a, ownerA).errors.isEmpty())
            assertTrue(SharedLibrary.syncStore(store, b, ownerB).errors.isEmpty())
            assertTrue(SharedLibrary.syncStore(store, a, ownerA).errors.isEmpty())
            val expected = setOf(first, second)
            assertEquals(expected, a.readingActivityDao().all().toSet())
            assertEquals(expected, b.readingActivityDao().all().toSet())
            assertEquals(3000L, com.javierrb35.bibliotecaia.analytics.ReadingTimeAnalytics.totalMs(
                a.readingActivityDao().all().map { it.interval() }, 0, 5000))
            val previous = store.list().map { it.name }.toSet()
            repeat(3) {
                assertTrue(SharedLibrary.syncStore(store, a, ownerA).errors.isEmpty())
                assertTrue(SharedLibrary.syncStore(store, b, ownerB).errors.isEmpty())
            }
            assertEquals(previous, store.list().map { it.name }.toSet())
            var historyReads = 0
            val counted = object : SharedStore by store {
                override fun open(item: SharedDocumentStore.Item): java.io.InputStream {
                    if (item.name.startsWith("bia-history-")) historyReads++
                    return store.open(item)
                }
            }
            assertTrue(SharedLibrary.syncStore(counted, a, ownerA).errors.isEmpty())
            assertEquals("Unchanged verified history must not be downloaded again", 0, historyReads)
            // Simulate a restore that removes a local row while retaining the
            // same Room instance. Verified cached bytes must replay it, not
            // merely mark its ID as already synchronized.
            a.openHelper.writableDatabase.execSQL("DELETE FROM reading_activity WHERE id = ?", arrayOf(first.id))
            assertNull(a.readingActivityDao().find(first.id))
            assertTrue(SharedLibrary.syncStore(counted, a, ownerA).errors.isEmpty())
            assertEquals(expected, a.readingActivityDao().all().toSet())
            assertEquals("Verified cached rows must replay without remote reads", 0, historyReads)
            val damaged = File(root, "_Sincronizacion").listFiles()!!.first { it.name.startsWith("bia-history-") }
            val original = damaged.readBytes()
            damaged.appendText("damaged")
            assertTrue(SharedLibrary.syncStore(counted, a, ownerA).errors.isNotEmpty())
            assertTrue(historyReads > 0)
            assertEquals(expected, a.readingActivityDao().all().toSet())
            damaged.writeBytes(original)
            assertTrue(SharedLibrary.syncStore(counted, a, ownerA).errors.isEmpty())
            assertTrue(previous.all { it.startsWith("bia-state-") || it.startsWith("bia-history-") })
            assertEquals(2, previous.count { it.startsWith("bia-history-") })
            assertTrue(previous.size <= 6)
            // An installation using the old catalogue format sees no history in the
            // state itself. A fresh new installation recovers it from technical blocks.
            val fresh = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
            try {
                assertTrue(SharedLibrary.syncStore(store, fresh, "c".repeat(32)).errors.isEmpty())
                assertEquals(expected, fresh.readingActivityDao().all().toSet())
                assertTrue(File(root, "_Sincronizacion").listFiles()!!.any { it.name.startsWith("bia-history-") })
            } finally { fresh.close() }
        } finally { a.close(); b.close(); root.deleteRecursively() }
    }

    @Test fun multipageHistoryReconcilesAndConflictPreventsUnverifiedPublication() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "history-volume-" + UUID.randomUUID()).apply { mkdirs() }
        val store = TestStore(root, namedOriginals = true)
        val a = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val fresh = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val hash = "d".repeat(64)
        val ownerA = "a".repeat(32)
        val ownerB = "b".repeat(32)
        val ownerC = "c".repeat(32)
        val count = com.javierrb35.bibliotecaia.backup.ReadingHistoryBlocks.MAX_ROWS + 1
        fun event(owner: String, n: Int) = ReadingActivityEntity(
            owner + "-" + n.toString().padStart(6, '0'), "session-" + owner, hash, owner,
            1_000L + n * 2_000L, 2_000L + n * 2_000L, "UTC", "VISUAL_ESTIMATED")
        val left = (0 until count).map { event(ownerA, it) }
        val right = (0 until count).map { event(ownerB, it) }
        val expected = (left + right).toSet()
        fun blocks() = store.list().filter {
            com.javierrb35.bibliotecaia.backup.ReadingHistoryBlocks.isName(it.name)
        }.map { it.name }.toSet()
        suspend fun sync(db: AppDatabase, owner: String) {
            val result = SharedLibrary.syncStore(store, db, owner)
            assertTrue(result.errors.toString(), result.errors.isEmpty())
        }
        try {
            a.readingActivityDao().record(left)
            b.readingActivityDao().record(right)
            sync(a, ownerA)
            sync(b, ownerB)
            sync(a, ownerA)
            assertEquals(expected, a.readingActivityDao().all().toSet())
            assertEquals(expected, b.readingActivityDao().all().toSet())
            assertEquals(count * 1_000L, com.javierrb35.bibliotecaia.analytics.ReadingTimeAnalytics.totalMs(
                a.readingActivityDao().all().map { it.interval() }, 0, Long.MAX_VALUE))
            val published = blocks()
            assertTrue("History spans multiple bounded blocks, not one file per event", published.size in 3..6)
            sync(a, ownerA)
            sync(b, ownerB)
            assertEquals(published, blocks())

            // A valid content-addressed block can still conflict with a stable
            // ID in Room. Keep its remote bytes and local original, and do not
            // publish unrelated pending history until verification is complete.
            val collision = left.first().copy(endMs = left.first().endMs + 1)
            val bad = com.javierrb35.bibliotecaia.backup.ReadingHistoryBlocks.partition(listOf(collision)).single()
            val badItem = store.create(bad.name, "application/json", bad.bytes.inputStream(),
                SharedDocumentStore.hash(bad.bytes), bad.bytes.size.toLong())
            val pending = event(ownerB, count)
            b.readingActivityDao().record(listOf(pending))
            val beforeConflict = blocks()
            val failure = SharedLibrary.syncStore(store, b, ownerB)
            assertTrue("Conflict must be reported", failure.errors.isNotEmpty())
            assertEquals("No history publication with incomplete remote proof", beforeConflict, blocks())
            assertEquals(expected + pending, b.readingActivityDao().all().toSet())
            assertArrayEquals(bad.bytes, store.open(badItem).use { it.readBytes() })

            // Test fixture only: remove the injected conflicting remote block.
            // Production does not silently delete conflicting history.
            assertTrue(File(badItem.uri.path!!).delete())
            sync(b, ownerB)
            sync(a, ownerA)
            sync(fresh, ownerC)
            assertEquals(expected + pending, a.readingActivityDao().all().toSet())
            assertEquals(expected + pending, fresh.readingActivityDao().all().toSet())
            val recovered = blocks()
            sync(fresh, ownerC)
            assertEquals(recovered, blocks())
        } finally { a.close(); b.close(); fresh.close(); root.deleteRecursively() }
    }

    @Test fun analyticEditsConvergeAndPreserveRawHistory() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "analytic-edits-" + UUID.randomUUID()).apply { mkdirs() }
        val store = TestStore(root, namedOriginals = true)
        val a = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val ownerA = "a".repeat(32)
        val ownerB = "b".repeat(32)
        try {
            val event = ReadingActivityEntity("event-a", "session-a", "a".repeat(64), ownerA,
                1000, 2000, "UTC", "VISUAL_ESTIMATED")
            a.readingActivityDao().record(listOf(event))
            val day = java.time.LocalDate.of(2026, 11, 30)
            val goal = ReadingGoalSettings(300, day, day.plusDays(7), 150, setOf(day.minusWeeks(1)))
            val edit = a.readingAnalyticsEditDao().change("goal", "GOAL", goal.encode(), ownerA, null)
            val relation = ReadingBookRelation.between("a".repeat(64), "b".repeat(64), "Historia")
            a.readingAnalyticsEditDao().change(relation.id, "BOOK_RELATION", relation.encode(), ownerA, null)
            val n1 = AnnotationEntity("note-a", null, null, "", "Reflexión A", "NOTE", 0, 1, 1)
            val n2 = n1.copy(id = "note-b", body = "Reflexión B")
            a.readingDao().insertAnnotation(n1); a.readingDao().insertAnnotation(n2)
            val link = AnnotationRelation.between(n1.id, n2.id, "Tema común")
            val linkEdit = a.readingAnalyticsEditDao().change(link.id, "ANNOTATION_RELATION", link.encode(), ownerA, null)
            val profile = com.javierrb35.bibliotecaia.data.ReadingBibliographicProfile(event.bookHash, "Español", "Siglo XIX")
            val profileEdit = a.readingAnalyticsEditDao().change(profile.id, "BOOK_PROFILE", profile.encode(), ownerA, null)
            val memory = HistoricalReading("12345678-1234-1234-1234-123456789abc", event.bookHash, null, "Recuerdo sin fecha")
            val memoryEdit = a.readingAnalyticsEditDao().change(memory.id, "HISTORICAL", memory.encode(), ownerA, null)
            assertTrue(SharedLibrary.syncStore(store, a, ownerA).errors.isEmpty())
            assertTrue(SharedLibrary.syncStore(store, b, ownerB).errors.isEmpty())
            assertEquals(edit, b.readingAnalyticsEditDao().find("goal"))
            assertEquals(goal.confirmed, ReadingGoalSettings.decode(edit.payload).confirmed)
            assertEquals(event, b.readingActivityDao().find(event.id))
            assertEquals(memoryEdit, b.readingAnalyticsEditDao().find(memory.id))
            assertEquals(null, HistoricalReading.decode(memoryEdit.payload).date)
            assertEquals(listOf(event), b.readingActivityDao().all())
            val datedMemory = memory.copy(date = day, note = "Fecha confirmada")
            val datedEdit = b.readingAnalyticsEditDao().change(memory.id, "HISTORICAL",
                datedMemory.encode(), ownerB, memoryEdit)
            val manualStart = java.time.LocalDateTime.of(2026, 11, 29, 12, 0)
            val manualZone = java.time.ZoneId.of("UTC")
            val manual = com.javierrb35.bibliotecaia.analytics.ManualReading.event("manual-fixture", event.bookHash,
                ownerB, manualStart, 17, manualZone,
                manualStart.toInstant(java.time.ZoneOffset.UTC).toEpochMilli() + 18 * 60_000L)
            b.readingActivityDao().record(listOf(manual))
            assertEquals(profileEdit, b.readingAnalyticsEditDao().find(profile.id))
            val profileDeleted = b.readingAnalyticsEditDao().change(profile.id, "BOOK_PROFILE",
                profile.copy(deleted = true).encode(), ownerB, profileEdit)
            assertEquals(linkEdit, b.readingAnalyticsEditDao().find(link.id))
            assertTrue(link.visible(b.readingDao().allNotes().map { it.id }.toSet()))
            b.readingDao().updateAnnotation(n1.copy(deletedAt = 2, updatedAt = 2))
            assertFalse(link.visible(b.readingDao().allNotes().map { it.id }.toSet()))
            b.readingDao().updateAnnotation(n1.copy(updatedAt = 3))
            assertTrue(link.visible(b.readingDao().allNotes().map { it.id }.toSet()))
            val correction = ReadingActivityCorrection(ReadingActivityCorrection.Action.REPLACE, 5000, 7000, "UTC")
            b.readingAnalyticsEditDao().change("event:" + event.id, "CORRECTION", correction.encode(), ownerB, null)
            val revisedGoal = goal.copy(target = 420, pace = 90, confirmed = goal.confirmed + day.minusWeeks(2))
            val updatedGoal = b.readingAnalyticsEditDao().change("goal", "GOAL", revisedGoal.encode(), ownerB, edit)
            assertTrue(SharedLibrary.syncStore(store, b, ownerB).errors.isEmpty())
            assertTrue(SharedLibrary.syncStore(store, a, ownerA).errors.isEmpty())
            assertEquals(updatedGoal, a.readingAnalyticsEditDao().find("goal"))
            assertEquals(revisedGoal, ReadingGoalSettings.decode(updatedGoal.payload))
            assertEquals(profileDeleted, a.readingAnalyticsEditDao().find(profile.id))
            assertEquals(datedEdit, a.readingAnalyticsEditDao().find(memory.id))
            assertEquals(datedMemory, HistoricalReading.decode(datedEdit.payload))
            assertEquals(manual, a.readingActivityDao().find(manual.id))
            assertEquals(17 * 60_000L, manual.endMs - manual.startMs)
            assertEquals(a.readingAnalyticsEditDao().all(), b.readingAnalyticsEditDao().all())
            assertEquals(event, a.readingActivityDao().find(event.id))
            assertTrue(com.javierrb35.bibliotecaia.analytics.EffectiveReadingHistory.between(a, 0, 3000).isEmpty())
            assertEquals(5000L, com.javierrb35.bibliotecaia.analytics.EffectiveReadingHistory.between(a, 5000, 7000).single().startMs)
            val deleted = a.readingAnalyticsEditDao().change("goal", "GOAL", revisedGoal.copy(deleted = true).encode(), ownerA, updatedGoal)
            assertTrue(SharedLibrary.syncStore(store, a, ownerA).errors.isEmpty())
            assertTrue(SharedLibrary.syncStore(store, b, ownerB).errors.isEmpty())
            assertEquals(deleted, b.readingAnalyticsEditDao().find("goal"))
            assertTrue(ReadingGoalSettings.decode(deleted.payload).deleted)
            try {
                a.readingAnalyticsEditDao().change("goal", "GOAL", goal.encode(), ownerA, edit)
                fail("Stale goal must not overwrite tombstone")
            } catch (_: IllegalStateException) {}
            assertEquals(deleted, a.readingAnalyticsEditDao().find("goal"))
            val memoryDeleted = a.readingAnalyticsEditDao().change(memory.id, "HISTORICAL",
                datedMemory.copy(deleted = true).encode(), ownerA, datedEdit)
            assertTrue(SharedLibrary.syncStore(store, a, ownerA).errors.isEmpty())
            assertTrue(SharedLibrary.syncStore(store, b, ownerB).errors.isEmpty())
            assertEquals(memoryDeleted, b.readingAnalyticsEditDao().find(memory.id))
            assertTrue(HistoricalReading.decode(memoryDeleted.payload).deleted)
            try {
                b.readingAnalyticsEditDao().change(memory.id, "HISTORICAL", memory.encode(), ownerB, memoryEdit)
                fail("A stale recollection must not resurrect its tombstone")
            } catch (_: IllegalStateException) {}
            assertTrue(SharedLibrary.syncStore(store, b, ownerB).errors.isEmpty())
            assertTrue(SharedLibrary.syncStore(store, a, ownerA).errors.isEmpty())
            assertEquals(memoryDeleted, a.readingAnalyticsEditDao().find(memory.id))
            assertEquals(setOf(event, manual), a.readingActivityDao().all().toSet())
            assertEquals(setOf(event, manual), b.readingActivityDao().all().toSet())
        } finally { a.close(); b.close(); root.deleteRecursively() }
    }

    @Test fun largeNamedCatalogueReusesInventoryAndAuditsEachOriginalOnce() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "setup-progress-" + UUID.randomUUID()).apply { mkdirs() }
        val folder = File(root, "cloud").apply { mkdirs() }
        val base = TestStore(folder, namedOriginals = true)
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        var lists = 0
        var originalReads = 0
        val store = object : SharedStore by base {
            override fun list(): List<SharedDocumentStore.Item> {
                lists++
                return base.list()
            }
            override fun verify(item: SharedDocumentStore.Item, hash: String, size: Long): Boolean {
                if (item.name.endsWith(".epub")) originalReads++
                return base.verify(item, hash, size)
            }
        }
        val progress = mutableListOf<String>()
        try {
            val books = (1..40).map { n ->
                val bytes = "original $n ".repeat(n).toByteArray()
                val file = File(folder, "original-$n.epub").apply { writeBytes(bytes) }
                BookEntity("book-$n", "Libro $n", null, BookFormat.EPUB, file.name,
                    "", SharedDocumentStore.hash(bytes), file.length(), n.toLong())
            }
            books.forEach { db.bookDao().insert(it) }
            val result = SharedLibrary.syncStore(store, db, "a".repeat(32), onProgress = { progress.add(it) })
            assertTrue(result.errors.toString(), result.errors.isEmpty())
            assertEquals(40, result.hashes.size)
            assertTrue("Repeated remote listings: $lists", lists <= 4)
            assertEquals(40, originalReads)
            assertTrue(progress.contains("Originales procesados: 40/40 · 40 confirmados"))
            assertTrue(progress.contains("Publicando el catálogo de 40 libros…"))
            val before = originalReads
            SharedLibrary.verifyNamedCatalogue(store, books) { progress.add(it) }
            assertEquals(40, originalReads - before)
            assertEquals("Originales verificados: 40/40", progress.last())
            // Never cache an earlier success across the independent final audit.
            val broken = File(folder, books.last().fileName)
            broken.writeBytes(ByteArray(broken.length().toInt()) { 0 })
            var rejected = false
            try { SharedLibrary.verifyNamedCatalogue(store, books) }
            catch (_: IllegalArgumentException) { rejected = true }
            assertTrue("Same-size corruption must block setup", rejected)
            assertEquals(40, folder.listFiles()!!.count { it.name.endsWith(".epub") })
        } finally { db.close(); root.deleteRecursively() }
    }

    @Test fun routineMetadataAndDownloadAvoidRepeatedOriginalReads() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "metadata-fast-" + UUID.randomUUID()).apply { mkdirs() }
        val cloud = File(root, "cloud").apply { mkdirs() }
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val base = TestStore(cloud, namedOriginals = true)
        val file = File(cloud, "fixture.epub").apply { writeText("Verified original") }
        val book = BookEntity("test-book", "Otro título", "Autor", BookFormat.EPUB, file.name,
            "", SharedDocumentStore.hash(file.readBytes()), file.length(), 1L)
        var reads = 0
        val store = object : SharedStore by base {
            override fun open(item: SharedDocumentStore.Item): InputStream {
                if (item.name == file.name) reads++
                return base.open(item)
            }
            override fun verify(item: SharedDocumentStore.Item, hash: String, size: Long): Boolean =
                open(item).use { SharedDocumentStore.digest(it, size) } == (hash to size)
            override fun extract(item: SharedDocumentStore.Item, target: File, hash: String, size: Long) {
                open(item).use { input -> target.outputStream().use { input.copyTo(it) } }
                require(target.length() == size && SharedDocumentStore.hash(target.readBytes()) == hash)
            }
        }
        try {
            db.bookDao().insert(book)
            assertEquals(setOf(book.contentHash), SharedLibrary.syncStore(store, db, "a".repeat(32)).hashes)
            reads = 0
            db.readingDao().savePosition(ReadingPositionEntity(book.id, "chapter:1", .1f, 10L))
            val result = SharedLibrary.syncStore(store, db, "a".repeat(32), verifyOriginals = false)
            assertTrue(result.errors.toString(), result.errors.isEmpty())
            assertEquals(setOf(book.contentHash), result.hashes)
            assertEquals("Routine metadata sync must not open original bytes", 0, reads)
            val target = File(root, "download.epub")
            SharedLibrary.stageFromStore(store, book, target)
            assertEquals(1, reads)
            assertEquals(book.contentHash, SharedDocumentStore.hash(target.readBytes()))
            file.writeBytes(ByteArray(file.length().toInt()))
            var rejected = false
            try { SharedLibrary.stageFromStore(store, book, target) }
            catch (_: java.io.IOException) { rejected = true }
            assertTrue("Same-size corruption must be rejected", rejected)
            assertFalse(target.exists())
        } finally { db.close(); root.deleteRecursively() }
    }

    @Test fun downloadSelectionCopiesBothFormatsOnceAndRetainsSuccessfulBooksOnFailure() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "download-batch-" + UUID.randomUUID()).apply { mkdirs() }
        val cloud = File(root, "cloud").apply { mkdirs() }
        val local = File(root, "local").apply { mkdirs() }
        val cache = File(root, "cache").apply { mkdirs() }
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val base = TestStore(cloud, namedOriginals = true)
        val books = listOf(BookFormat.EPUB, BookFormat.MOBI, BookFormat.EPUB).mapIndexed { i, format ->
            val file = File(cloud, "book-$i.${format.name.lowercase()}").apply { writeText("Original $i") }
            BookEntity("book-$i", "Libro $i", "Autor", format, file.name, "",
                SharedDocumentStore.hash(file.readBytes()), file.length(), i.toLong())
        }
        var lists = 0
        var reads = 0
        val store = object : SharedStore by base {
            override fun list(): List<SharedDocumentStore.Item> { lists++; return base.list() }
            override fun extract(item: SharedDocumentStore.Item, file: File, hash: String, size: Long) {
                reads++
                base.extract(item, file, hash, size)
            }
        }
        try {
            books.forEach { db.bookDao().insert(it) }
            assertEquals(3, SharedLibrary.syncStore(store, db, "a".repeat(32)).hashes.size)
            val third = File(cloud, books.last().fileName)
            third.writeBytes(ByteArray(third.length().toInt()))
            lists = 0; reads = 0
            val result = SharedLibrary.downloadBatchStore(store, db, books.map { it.contentHash }, local, cache)
            assertEquals(2, result.completed)
            assertEquals(1, result.failures.size)
            assertEquals(1, lists)
            assertEquals(3, reads)
            for (book in books.take(2)) {
                val downloaded = requireNotNull(db.bookDao().findById(book.id))
                assertEquals(book.contentHash, SharedDocumentStore.hash(File(downloaded.localPath).readBytes()))
            }
            assertTrue(db.bookDao().findById(books.last().id)!!.localPath.isBlank())
            assertTrue(cache.listFiles()!!.isEmpty())
        } finally { db.close(); root.deleteRecursively() }
    }

    @Test fun singleKnownDownloadMergesSelectedMetadataAndDefersUnrelatedChanges() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "download-selective-" + UUID.randomUUID()).apply { mkdirs() }
        val cloud = File(root, "cloud").apply { mkdirs() }
        val local = File(root, "local").apply { mkdirs() }
        val cache = File(root, "cache").apply { mkdirs() }
        val a = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val base = TestStore(cloud, namedOriginals = true)
        val reads = mutableListOf<String>()
        val phases = mutableListOf<String>()
        val store = object : SharedStore by base {
            override fun open(item: SharedDocumentStore.Item): InputStream {
                if (item.name.endsWith(".epub")) reads.add(item.name)
                return base.open(item)
            }
            override fun extract(item: SharedDocumentStore.Item, file: File, hash: String, size: Long) {
                reads.add(item.name)
                base.extract(item, file, hash, size)
            }
        }
        try {
            val books = (1..100).map { index ->
                val file = File(cloud, "selective-$index.epub").apply { writeText("Original $index") }
                BookEntity("selective-$index", "Libro $index", "Autor", BookFormat.EPUB,
                    file.name, "", SharedDocumentStore.hash(file.readBytes()), file.length(), index.toLong())
            }
            books.forEach { a.bookDao().insert(it) }
            val selected = books.first()
            val unrelated = books.last()
            assertTrue(SharedLibrary.syncStore(base, a, "a".repeat(32), root).errors.isEmpty())
            assertTrue(SharedLibrary.readCatalogueStore(base, b).errors.isEmpty())
            a.readingDao().savePosition(ReadingPositionEntity(selected.id, "chapter:2", .2f, 1000L))
            a.readingDao().savePosition(ReadingPositionEntity(unrelated.id, "chapter:3", .3f, 1000L))
            val note = AnnotationEntity("selected-download-note", selected.id, "chapter:2",
                "quote", "note from A", "NOTE", 0, 1L, 1001L)
            val unrelatedNote = note.copy(id = "unrelated-download-note", bookId = unrelated.id)
            a.readingDao().insertAnnotation(note)
            a.readingDao().insertAnnotation(unrelatedNote)
            assertTrue(SharedLibrary.syncStore(base, a, "a".repeat(32), root, verifyOriginals = false).errors.isEmpty())

            val result = SharedLibrary.downloadBatchStore(store, b, listOf(selected.contentHash), local, cache,
                onPhase = { phases.add(it); Unit })
            assertEquals(1, result.completed)
            assertTrue(result.failures.toString(), result.failures.isEmpty())
            assertEquals(listOf(selected.fileName), reads)
            assertEquals(selected.contentHash, SharedDocumentStore.hash(
                File(b.bookDao().findByHash(selected.contentHash)!!.localPath).readBytes()))
            assertEquals("chapter:2", b.readingDao().position(selected.id)?.locator)
            assertEquals(note.body, b.readingDao().annotation(note.id)?.body)
            assertNull(b.readingDao().position(unrelated.id))
            assertNull(b.readingDao().annotation(unrelatedNote.id))
            assertEquals(100, b.backupDao().booksAll().size)
            assertEquals(listOf("Localizando el original en la biblioteca…", "Actualizando los datos de lectura…",
                "Descargando y verificando el original…", "Guardando el libro en el dispositivo…"), phases)
            assertTrue(cache.listFiles()!!.isEmpty())

            // Normal catalogue reconciliation still retrieves deferred changes;
            // it must not download another original or lose the local link.
            assertTrue(SharedLibrary.readCatalogueStore(store, b, local).errors.isEmpty())
            assertEquals("chapter:3", b.readingDao().position(unrelated.id)?.locator)
            assertEquals(unrelatedNote.body, b.readingDao().annotation(unrelatedNote.id)?.body)
            assertTrue(File(b.bookDao().findByHash(selected.contentHash)!!.localPath).isFile)
            assertEquals(listOf(selected.fileName), reads)
        } finally { a.close(); b.close(); root.deleteRecursively() }
    }

    @Test fun importingOneBookDoesNotReadExistingOriginals() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "import-incremental-" + UUID.randomUUID()).apply { mkdirs() }
        val cloud = File(root, "cloud").apply { mkdirs() }
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val base = TestStore(cloud, namedOriginals = true)
        val reads = mutableListOf<String>()
        val store = object : SharedStore by base {
            override fun verify(item: SharedDocumentStore.Item, hash: String, size: Long): Boolean {
                reads.add(item.name)
                return base.verify(item, hash, size)
            }
        }
        try {
            val existing = (1..40).map { index ->
                val file = File(cloud, "old-$index.epub").apply { writeText("Old original $index") }
                BookEntity("old-$index", "Libro $index", "Autor", BookFormat.EPUB, file.name, "",
                    SharedDocumentStore.hash(file.readBytes()), file.length(), index.toLong())
            }
            existing.forEach { db.bookDao().insert(it) }
            assertEquals(40, SharedLibrary.syncStore(store, db, "a".repeat(32), root).hashes.size)
            // Same size as a previously catalogued book: do not hash its bytes
            // merely because it is a potential filename/size collision.
            val new = File(root, "books/new/new.epub").apply { parentFile!!.mkdirs(); writeText("NEW original 1") }
            val book = BookEntity("new", "Nuevo", "Autor", BookFormat.EPUB, new.name, new.absolutePath,
                SharedDocumentStore.hash(new.readBytes()), new.length(), 41L)
            db.bookDao().insert(book)
            reads.clear()
            val result = SharedLibrary.syncStore(store, db, "a".repeat(32), root,
                verifyOriginals = false, requiredHashes = setOf(book.contentHash))
            assertTrue(result.errors.toString(), result.errors.isEmpty())
            assertEquals(41, result.hashes.size)
            assertEquals(setOf(book.contentHash), result.verifiedNow)
            assertFalse(reads.any { it.startsWith("old-") })
            assertEquals(0, SharedLibrary.evictVerifiedBatch(store, db, root, listOf(book)) { true })
            assertTrue(new.exists())
            assertEquals(1, SharedLibrary.evictVerifiedBatch(store, db, root, listOf(book)))
            assertFalse(reads.any { it.startsWith("old-") })
            assertFalse(new.exists())
            assertTrue(db.bookDao().findById(book.id)!!.localPath.isBlank())
            assertEquals(book.contentHash, SharedDocumentStore.hash(File(cloud, book.fileName).readBytes()))
        } finally { db.close(); root.deleteRecursively() }
    }

    @Test fun restoreZipPublishesIntoDriveWithoutInstallingLocalOriginals() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "restore-drive-" + UUID.randomUUID()).apply { mkdirs() }
        val folder = File(root, "cloud").apply { mkdirs() }
        val stage = File(root, "stage").apply { mkdirs() }
        val files = File(root, "private").apply { mkdirs() }
        val base = TestStore(folder, namedOriginals = true)
        val reads = mutableListOf<String>()
        val store = object : SharedStore by base {
            override fun verify(item: SharedDocumentStore.Item, hash: String, size: Long): Boolean {
                if (item.name.endsWith(".epub")) reads.add(item.name)
                return base.verify(item, hash, size)
            }
        }
        val source = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val a = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val originals = (1..15).map { n ->
            val file = File(root, "restore-$n.epub").apply { writeText("Original $n") }
            BookEntity(UUID.randomUUID().toString(), "Libro $n", null, BookFormat.EPUB,
                file.name, file.absolutePath, SharedDocumentStore.hash(file.readBytes()), file.length(), n.toLong())
        }
        try {
            originals.forEach { source.bookDao().insert(it) }
            val first = originals.first()
            source.readingDao().savePosition(ReadingPositionEntity(first.id, "chapter:2", .2f, 10L))
            val count = com.javierrb35.bibliotecaia.backup.ReadingHistoryBlocks.MAX_ROWS + 3
            val rows = (0 until count).map { n ->
                ReadingActivityEntity("zip-event-" + n.toString().padStart(6, '0'), "s",
                    first.contentHash, "device-a", 1000L + n * 1000L, 2000L + n * 1000L,
                    "UTC", "VISUAL_ESTIMATED")
            }
            val localEvent = rows.first().copy(id = "local-before-zip", deviceKey = "device-b")
            source.readingActivityDao().record(rows)
            a.readingActivityDao().record(listOf(localEvent))
            val expectedHistory = (rows + localEvent).toSet()
            val json = com.javierrb35.bibliotecaia.backup.BackupManager(source, "test")
                .exportJson(includeReadingActivity = false)
            val zip = File(root, "migration.zip")
            val blocks = com.javierrb35.bibliotecaia.backup.CompleteBackupArchive
                .stageHistory(File(root, "history-export")) { after, limit ->
                    source.readingActivityDao().pageAfter(after, limit)
                }
            zip.outputStream().use {
                com.javierrb35.bibliotecaia.backup.CompleteBackupArchive.writeStaged(it, json, originals, blocks)
            }
            val content = zip.inputStream().use {
                com.javierrb35.bibliotecaia.backup.CompleteBackupArchive.readStaged(it, stage)
            }
            assertTrue(content.readingActivity.isEmpty())
            assertTrue(content.stagedHistory.size >= 2)
            assertEquals(count, content.stagedHistory.sumOf { it.count })
            val local = File(files, "books/${first.id}/${first.fileName}").apply {
                parentFile!!.mkdirs()
                writeBytes(File(first.localPath).readBytes())
            }
            a.bookDao().insert(first.copy(localPath = local.absolutePath))
            val result = SharedLibrary.migrateZipStore(store, a, "a".repeat(32), content, files)
            assertTrue(result.errors.toString(), result.errors.isEmpty())
            assertEquals(expectedHistory, a.readingActivityDao().all().toSet())
            assertEquals(15, result.hashes.size)
            assertEquals(15, a.bookDao().count())
            assertEquals(1, a.backupDao().booksAll().count { it.localPath.isNotBlank() })
            assertEquals(local.absolutePath, a.bookDao().findById(first.id)?.localPath)
            assertTrue(local.isFile)
            assertEquals(15, folder.listFiles()!!.count { it.name.endsWith(".epub") })
            assertEquals(result.hashes, result.verifiedNow)
            reads.clear()
            val retry = SharedLibrary.migrateZipStore(store, a, "a".repeat(32), content, files)
            assertEquals(result.hashes, retry.hashes)
            assertTrue(retry.errors.toString(), retry.errors.isEmpty())
            assertTrue("Previously listed originals are not freshly verified", retry.verifiedNow.isEmpty())
            assertTrue("Repeated ZIP must not read remote originals", reads.isEmpty())
            assertEquals(15, folder.listFiles()!!.count { it.name.endsWith(".epub") })
            // Missing registered original is restored from the verified ZIP,
            // without opening any other registered original, even same-size.
            val missing = originals.last()
            assertTrue(File(folder, missing.fileName).delete())
            reads.clear()
            val repaired = SharedLibrary.migrateZipStore(store, a, "a".repeat(32), content, files)
            assertTrue(repaired.errors.toString(), repaired.errors.isEmpty())
            assertEquals(result.hashes, repaired.hashes)
            assertEquals(setOf(missing.contentHash), repaired.verifiedNow)
            assertTrue(reads.isEmpty())
            assertEquals(missing.contentHash, SharedDocumentStore.hash(File(folder, missing.fileName).readBytes()))
            assertEquals(15, folder.listFiles()!!.count { it.name.endsWith(".epub") })
            val remote = SharedLibrary.readCatalogueStore(store, b)
            assertEquals(result.hashes, remote.hashes)
            assertTrue(b.backupDao().booksAll().all { it.localPath.isBlank() })
            assertEquals("chapter:2", b.readingDao().position(first.id)?.locator)
            val recovered = SharedLibrary.syncStore(store, b, "b".repeat(32))
            assertTrue(recovered.errors.toString(), recovered.errors.isEmpty())
            assertEquals(expectedHistory, b.readingActivityDao().all().toSet())
            assertEquals(expectedHistory, a.readingActivityDao().all().toSet())
        } finally { source.close(); a.close(); b.close(); root.deleteRecursively() }
    }

    @Test fun sharedThumbnailIsReusableWithoutOpeningOriginalAndRejectsCorruption() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "cover-share-" + UUID.randomUUID()).apply { mkdirs() }
        try {
            val store = TestStore(root, namedOriginals = true)
            val hash = "a".repeat(64)
            val bmp = android.graphics.Bitmap.createBitmap(20, 30, android.graphics.Bitmap.Config.ARGB_8888)
            val bytes = try { requireNotNull(com.javierrb35.bibliotecaia.ui.BookCoverLoader.jpeg(bmp)) }
                finally { bmp.recycle() }
            assertTrue(SharedCoverArt.publish(store, hash, bytes))
            assertFalse(SharedCoverArt.publish(store, hash, bytes))
            val other = TestStore(root, namedOriginals = true)
            assertArrayEquals(bytes, SharedCoverArt.read(other, other.list(), hash))
            assertNull(SharedCoverArt.read(other, other.list(), "b".repeat(64)))
            assertEquals(1, File(root, "_Sincronizacion").listFiles()!!.size)
            val image = File(root, "_Sincronizacion").listFiles()!!.single()
            image.writeText("corrupted")
            assertNull(SharedCoverArt.read(other, other.list(), hash))
        } finally { root.deleteRecursively() }
    }

    @Test fun localCoverCanBeLoadedAfterRemoteOnlyBookWithoutRestart() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "cover-download-" + UUID.randomUUID()).apply { mkdirs() }
        try {
            val original = File(root, "book.epub")
            val bitmap = android.graphics.Bitmap.createBitmap(20, 30, android.graphics.Bitmap.Config.ARGB_8888)
            val image = try { requireNotNull(com.javierrb35.bibliotecaia.ui.BookCoverLoader.jpeg(bitmap)) }
                finally { bitmap.recycle() }
            java.util.zip.ZipOutputStream(original.outputStream()).use { zip ->
                fun entry(name: String, bytes: ByteArray) {
                    zip.putNextEntry(java.util.zip.ZipEntry(name))
                    zip.write(bytes)
                    zip.closeEntry()
                }
                entry("META-INF/container.xml", """<container><rootfiles><rootfile full-path="book.opf"/></rootfiles></container>""".toByteArray())
                entry("book.opf", """<package><manifest><item id="cover" properties="cover-image" href="cover.jpg" media-type="image/jpeg"/></manifest></package>""".toByteArray())
                entry("cover.jpg", image)
            }
            val hash = SharedDocumentStore.hash(original.readBytes())
            val remote = BookEntity("cover", "Libro", null, BookFormat.EPUB, original.name, "",
                hash, original.length(), 1L)
            val loader = com.javierrb35.bibliotecaia.ui.BookCoverLoader
            assertNull(loader.load(context, remote))
            assertNotNull(loader.load(context, remote.copy(localPath = original.absolutePath)))
            // Clear RAM and remove the original: a persisted derived cache remains usable.
            loader.clearMemoryCache()
            assertTrue(original.delete())
            assertNotNull(loader.load(context, remote))
            File(context.cacheDir, "book-covers-v1/$hash.jpg").delete()
            loader.clearMemoryCache()
        } finally { root.deleteRecursively() }
    }

    @Test fun namedOriginalsKeepReadableNamesAndReuseByHashWithoutOverwriting() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "named-originals-" + UUID.randomUUID()).apply { mkdirs() }
        val folder = File(root, "cloud").apply { mkdirs() }
        val store = TestStore(folder)
        val first = File(root, "Don Quijote.epub").apply { writeText("first bytes") }
        val other = File(root, "different.epub").apply { writeText("other bytes") }
        fun book(id: String, file: File) = BookEntity(id, "Libro", null, BookFormat.EPUB,
            first.name, file.absolutePath, SharedDocumentStore.hash(file.readBytes()), file.length(), 1L)
        try {
            val a = book("a", first)
            val b = book("b", other)
            val item = SharedNamedOriginals.ensure(store, a, first)
            assertEquals(first.name, item.name)
            assertEquals(item, SharedNamedOriginals.ensure(store, a.copy(fileName = "Otro título.epub"), first))
            val distinct = SharedNamedOriginals.ensure(store, b, other)
            assertEquals("Don Quijote (2).epub", distinct.name)
            assertArrayEquals(first.readBytes(), File(folder, first.name).readBytes())
            assertArrayEquals(other.readBytes(), File(folder, distinct.name).readBytes())
            assertEquals(2, store.list().size)
            assertEquals(item, SharedNamedOriginals.ensure(store, a.copy(fileName = "../escape.epub"), first))
            assertThrows(IllegalArgumentException::class.java) {
                SharedNamedOriginals.ensure(store, a, other)
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun duplicateDisplayNamesResolveByContentOnBothDevices() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "collision-" + UUID.randomUUID()).apply { mkdirs() }
        val cloud = File(root, "cloud").apply { mkdirs() }
        val first = File(root, "first.epub").apply { writeText("AAAA") }
        val second = File(root, "second.epub").apply { writeText("BBBB") }
        val base = TestStore(cloud, namedOriginals = true)
        val store = object : SharedStore by base {
            override fun list() = base.list() + listOf(first, second).map {
                SharedDocumentStore.Item("Same.epub", Uri.fromFile(it), it.length())
            }
        }
        val a = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val books = listOf(first, second).mapIndexed { index, file ->
                BookEntity("collision-$index", "Libro $index", null, BookFormat.EPUB,
                    "Same.epub", file.absolutePath, SharedDocumentStore.hash(file.readBytes()), file.length(), 1L)
            }
            books.forEach { a.bookDao().insert(it) }
            val hashes = books.map { it.contentHash }.toSet()
            assertEquals(hashes, SharedLibrary.syncStore(store, a, "a".repeat(32)).hashes)
            assertEquals(hashes, SharedLibrary.syncStore(store, b, "b".repeat(32)).hashes)
            for (book in books) {
                val remote = b.bookDao().findByHash(book.contentHash)!!
                val target = File(root, "restored-" + book.id)
                SharedLibrary.stageFromStore(store, remote, target)
                assertArrayEquals(File(book.localPath).readBytes(), target.readBytes())
            }
            assertTrue(cloud.listFiles()!!.none { it.isFile })
            assertEquals("AAAA", first.readText())
            assertEquals("BBBB", second.readText())
        } finally { a.close(); b.close(); root.deleteRecursively() }
    }

    @Test fun browseCatalogueDoesNotOpenOriginalStreams() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "fast-catalogue-" + UUID.randomUUID()).apply { mkdirs() }
        val cloud = File(root, "cloud").apply { mkdirs() }
        val a = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val original = File(root, "book.epub").apply { writeText("original bytes") }
            val hash = SharedDocumentStore.hash(original.readBytes())
            val book = BookEntity("browse", "Libro", null, BookFormat.EPUB, original.name, original.absolutePath,
                hash, original.length(), 1L)
            a.bookDao().insert(book)
            val base = TestStore(cloud, namedOriginals = true)
            assertTrue(SharedLibrary.syncStore(base, a, "a".repeat(32), root).errors.isEmpty())
            var opens = 0
            val counted = object : SharedStore by base {
                override fun open(item: SharedDocumentStore.Item): InputStream {
                    if (item.name.endsWith(".epub")) opens++
                    return base.open(item)
                }
                override fun verify(item: SharedDocumentStore.Item, hash: String, size: Long): Boolean {
                    if (item.name.endsWith(".epub")) opens++
                    return base.verify(item, hash, size)
                }
            }
            val result = SharedLibrary.readCatalogueStore(counted, b, root)
            assertTrue(result.errors.isEmpty())
            assertTrue(hash in result.hashes)
            assertEquals(0, opens)
            assertNotNull(b.bookDao().findByHash(hash))
            assertTrue(hash in SharedLibrary.pullStore(counted, b, root).hashes)
            assertTrue(opens > 0)
            // Same-size corruption may remain a browse candidate but must fail verification.
            File(cloud, original.name).writeBytes(ByteArray(original.length().toInt()) { 7 })
            assertTrue(hash in SharedLibrary.readCatalogueStore(counted, b, root).hashes)
            assertFalse(hash in SharedLibrary.pullStore(counted, b, root).hashes)
        } finally { a.close(); b.close(); root.deleteRecursively() }
    }

    @Test fun namedFolderTwoDevicesShareReadableOriginalsAndReadingPosition() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "named-sync-" + UUID.randomUUID()).apply { mkdirs() }
        val folder = File(root, "cloud").apply { mkdirs() }
        val a = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val file = File(root, "Mi libro.epub").apply { writeText("original contents") }
        val hash = SharedDocumentStore.hash(file.readBytes())
        val book = BookEntity("a", "Libro", null, BookFormat.EPUB, file.name,
            file.absolutePath, hash, file.length(), 1L)
        val store = TestStore(folder, namedOriginals = true)
        try {
            a.bookDao().insert(book)
            a.readingDao().savePosition(ReadingPositionEntity(book.id, "page:8", .4f, 100L))
            assertTrue(SharedLibrary.syncStore(store, a, "a".repeat(32)).errors.isEmpty())
            assertArrayEquals(file.readBytes(), File(folder, file.name).readBytes())
            assertEquals(listOf(file.name), folder.listFiles()!!.filter { it.isFile }.map { it.name })
            assertTrue(File(folder, "_Sincronizacion").listFiles()!!.any { it.name.endsWith(".json") })
            assertEquals(setOf(hash), SharedLibrary.syncStore(store, b, "b".repeat(32)).hashes)
            val remote = b.bookDao().findByHash(hash)!!
            val staged = File(root, "copy.epub")
            SharedLibrary.stageFromStore(store, remote, staged)
            assertArrayEquals(file.readBytes(), staged.readBytes())
            b.readingDao().savePosition(ReadingPositionEntity(remote.id, "page:3", .1f, 200L))
            assertTrue(SharedLibrary.syncStore(store, b, "b".repeat(32)).errors.isEmpty())
            assertTrue(SharedLibrary.syncStore(store, a, "a".repeat(32)).errors.isEmpty())
            assertEquals("page:3", a.readingDao().position(book.id)!!.locator)
            assertEquals(1, folder.listFiles()!!.count { it.isFile })
        } finally { a.close(); b.close(); root.deleteRecursively() }
    }

    @Test fun repeatedReadingStatesAreBoundedAndRecoverAcrossDevices() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "bounded-state-" + UUID.randomUUID()).apply { mkdirs() }
        val folder = File(root, "cloud").apply { mkdirs() }
        val a = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val recovered = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val file = File(root, "Libro.epub").apply { writeText("original contents") }
        val hash = SharedDocumentStore.hash(file.readBytes())
        val book = BookEntity("bounded-a", "Libro", null, BookFormat.EPUB, file.name,
            file.absolutePath, hash, file.length(), 1L)
        val ownerA = "a".repeat(32)
        val ownerB = "b".repeat(32)
        val store = TestStore(folder, namedOriginals = true)
        fun states(owner: String) = store.list().filter { SharedStateRetention.parse(it.name)?.owner == owner }
        try {
            a.bookDao().insert(book)
            a.readingDao().savePosition(ReadingPositionEntity(book.id, "page:0", 0f, 100L))
            assertTrue(SharedLibrary.syncStore(store, a, ownerA).errors.isEmpty())
            // Simulate an existing pre-upgrade immutable publication.
            val old = File(states(ownerA).single().uri.path!!)
            val nonceStart = old.name.length - 5 - 36
            val legacy = File(old.parentFile, old.name.replaceRange(nonceStart + 14, nonceStart + 15, "4"))
            assertTrue(old.renameTo(legacy))
            assertTrue(SharedLibrary.syncStore(store, b, ownerB).errors.isEmpty())
            val peer = b.bookDao().findByHash(hash)!!
            val note = AnnotationEntity("bounded-note", peer.id, "page:0", "quote", "note from B", "NOTE", 0, 1L, 101L)
            b.readingDao().insertAnnotation(note)
            assertTrue(SharedLibrary.syncStore(store, b, ownerB).errors.isEmpty())
            val peerFiles = states(ownerB).map { it.name }.toSet()
            for (i in 1..12) {
                a.readingDao().savePosition(ReadingPositionEntity(book.id, "page:$i", i / 20f, 100L + i))
                assertTrue(SharedLibrary.syncStore(store, a, ownerA).errors.isEmpty())
                assertTrue(states(ownerA).size <= SharedStateRetention.KEEP)
            }
            assertTrue(legacy.isFile)
            assertEquals(peerFiles, states(ownerB).map { it.name }.toSet())
            assertEquals(3, states(ownerA).size)
            assertEquals("note from B", a.readingDao().annotation(note.id)!!.body)
            assertTrue(SharedLibrary.syncStore(store, b, ownerB).errors.isEmpty())
            assertEquals("page:12", b.readingDao().position(peer.id)!!.locator)
            b.readingDao().savePosition(ReadingPositionEntity(peer.id, "page:2", .1f, 1000L))
            assertTrue(SharedLibrary.syncStore(store, b, ownerB).errors.isEmpty())
            assertTrue(SharedLibrary.syncStore(store, a, ownerA).errors.isEmpty())
            assertEquals("page:2", a.readingDao().position(book.id)!!.locator)
            // B stays offline; only A has these two newer positions.
            a.readingDao().savePosition(ReadingPositionEntity(book.id, "page:3", .15f, 1001L))
            assertTrue(SharedLibrary.syncStore(store, a, ownerA).errors.isEmpty())
            a.readingDao().savePosition(ReadingPositionEntity(book.id, "page:4", .2f, 1002L))
            assertTrue(SharedLibrary.syncStore(store, a, ownerA).errors.isEmpty())
            val newest = states(ownerA).maxByOrNull { SharedStateRetention.parse(it.name)!!.sequence }!!
            File(newest.uri.path!!).writeText("interrupted publication")
            val before = states(ownerA).map { it.name }.toSet()
            SharedLibrary.pullStore(store, recovered, root)
            val recoveredBook = requireNotNull(recovered.bookDao().findByHash(hash))
            assertEquals("page:3", recovered.readingDao().position(recoveredBook.id)!!.locator)
            assertEquals("note from B", recovered.readingDao().annotation(note.id)!!.body)
            assertEquals(before, states(ownerA).map { it.name }.toSet())
            assertTrue(legacy.isFile)
            assertArrayEquals(file.readBytes(), File(folder, file.name).readBytes())
        } finally { a.close(); b.close(); recovered.close(); root.deleteRecursively() }
    }

    @Test fun simultaneousWritersConvergeAndNeverRetirePeerState() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "concurrent-states-" + UUID.randomUUID()).apply { mkdirs() }
        val cloud = File(root, "cloud").apply { mkdirs() }
        val a = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val file = File(root, "Concurrent.epub").apply { writeText("original contents") }
        val hash = SharedDocumentStore.hash(file.readBytes())
        val book = BookEntity("concurrent-a", "Libro", null, BookFormat.EPUB, file.name,
            file.absolutePath, hash, file.length(), 1L)
        val ownerA = "a".repeat(32)
        val ownerB = "b".repeat(32)
        val base = TestStore(cloud, namedOriginals = true)
        fun states(owner: String) = base.list().filter { SharedStateRetention.parse(it.name)?.owner == owner }
        try {
            a.bookDao().insert(book)
            assertTrue(SharedLibrary.syncStore(base, a, ownerA).errors.isEmpty())
            assertTrue(SharedLibrary.syncStore(base, b, ownerB).errors.isEmpty())
            val peer = b.bookDao().findByHash(hash)!!
            // Fill the retention window before making two independent offline edits.
            for (i in 1..4) {
                a.readingDao().savePosition(ReadingPositionEntity(book.id, "page:$i", i / 20f, 100L + i * 2))
                assertTrue(SharedLibrary.syncStore(base, a, ownerA).errors.isEmpty())
                b.readingDao().savePosition(ReadingPositionEntity(peer.id, "page:$i", i / 20f, 101L + i * 2))
                assertTrue(SharedLibrary.syncStore(base, b, ownerB).errors.isEmpty())
            }
            val noteA = AnnotationEntity("concurrent-note-a", book.id, "page:5", "a", "note A", "NOTE", 0, 1L, 500L)
            val noteB = AnnotationEntity("concurrent-note-b", peer.id, "page:2", "b", "note B", "NOTE", 0, 1L, 501L)
            a.readingDao().insertAnnotation(noteA)
            b.readingDao().insertAnnotation(noteB)
            a.readingDao().savePosition(ReadingPositionEntity(book.id, "page:5", .25f, 500L))
            b.readingDao().savePosition(ReadingPositionEntity(peer.id, "page:2", .1f, 501L))
            val barrier = CyclicBarrier(2)
            fun concurrentStore(owner: String) = object : SharedStore by base {
                override fun create(name: String, mime: String, source: InputStream, hash: String, size: Long): SharedDocumentStore.Item {
                    if (SharedStateRetention.parse(name)?.owner == owner)
                        barrier.await(15, TimeUnit.SECONDS)
                    return base.create(name, mime, source, hash, size)
                }
                override fun retireManagedState(item: SharedDocumentStore.Item, writer: String): Boolean {
                    assertEquals(owner, writer)
                    assertEquals(owner, SharedStateRetention.parse(item.name)?.owner)
                    return base.retireManagedState(item, writer)
                }
            }
            val results = listOf(
                async(Dispatchers.IO) { SharedLibrary.syncStore(concurrentStore(ownerA), a, ownerA) },
                async(Dispatchers.IO) { SharedLibrary.syncStore(concurrentStore(ownerB), b, ownerB) }
            ).awaitAll()
            assertTrue(results.all { it.errors.isEmpty() })
            assertEquals(3, states(ownerA).size)
            assertEquals(3, states(ownerB).size)
            assertTrue(SharedLibrary.syncStore(base, a, ownerA).errors.isEmpty())
            assertTrue(SharedLibrary.syncStore(base, b, ownerB).errors.isEmpty())
            for (db in listOf(a, b)) {
                assertEquals("note A", db.readingDao().annotation(noteA.id)!!.body)
                assertEquals("note B", db.readingDao().annotation(noteB.id)!!.body)
                val id = db.bookDao().findByHash(hash)!!.id
                assertEquals("page:2", db.readingDao().position(id)!!.locator)
            }
            assertEquals(3, states(ownerA).size)
            assertEquals(3, states(ownerB).size)
            assertArrayEquals(file.readBytes(), File(cloud, file.name).readBytes())
            // Provider refuses retirement: publish remains recoverable, and no
            // candidate is deleted. A later successful retry cleans the surplus.
            val noDelete = object : SharedStore by base {
                override fun retireManagedState(item: SharedDocumentStore.Item, owner: String) = false
            }
            a.readingDao().savePosition(ReadingPositionEntity(book.id, "page:6", .3f, 600L))
            assertTrue(SharedLibrary.syncStore(noDelete, a, ownerA).errors.any { it.contains("Compactación pendiente") })
            assertEquals(4, states(ownerA).size)
            assertTrue(SharedLibrary.syncStore(base, a, ownerA).errors.isEmpty())
            assertEquals(3, states(ownerA).size)
            assertTrue(SharedLibrary.syncStore(base, b, ownerB).errors.isEmpty())
            assertEquals("page:6", b.readingDao().position(peer.id)!!.locator)
        } finally { a.close(); b.close(); root.deleteRecursively() }
    }

    @Test fun interruptedPublicationReusesVerifiedOriginalWithoutTrustingFilename() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "dedup-retry-" + UUID.randomUUID()).apply { mkdirs() }
        val folder = File(root, "cloud").apply { mkdirs() }
        val store = TestStore(folder)
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val receiver = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val bytes = "valid original bytes".toByteArray()
        val file = File(root, "original.epub").apply { writeBytes(bytes) }
        val hash = SharedDocumentStore.hash(bytes)
        val book = BookEntity("retry", "Libro", null, BookFormat.EPUB, file.name,
            file.absolutePath, hash, file.length(), 1L)
        val wrong = File(folder, "bia-book-" + hash + "-00000000-0000-0000-0000-000000000001.bin")
            .apply { writeBytes(ByteArray(bytes.size) { 0 }) }
        val good = File(folder, "bia-book-" + hash + "-00000000-0000-0000-0000-000000000002.bin")
            .apply { writeBytes(bytes) }
        try {
            db.bookDao().insert(book)
            // Both objects predate the catalogue, as after a crash. The first
            // candidate has the correct name and size but incorrect contents.
            assertEquals(setOf(hash), SharedLibrary.syncStore(store, db, "a".repeat(32)).hashes)
            assertEquals(2, folder.listFiles()!!.count { it.name.startsWith("bia-book-") })
            assertEquals(setOf(hash), SharedLibrary.syncStore(store, receiver, "b".repeat(32)).hashes)
            val restored = File(root, "restored.epub")
            SharedLibrary.stageFromStore(store, book, restored)
            assertArrayEquals(bytes, restored.readBytes())
            assertTrue(wrong.isFile)
            assertTrue(good.isFile)
        } finally { db.close(); receiver.close(); root.deleteRecursively() }
    }

    @Test fun corruptUnpublishedOriginalIsNotAdopted() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "dedup-corrupt-" + UUID.randomUUID()).apply { mkdirs() }
        val folder = File(root, "cloud").apply { mkdirs() }
        val store = TestStore(folder)
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val file = File(root, "original.pdf").apply { writeText("valid original") }
        val hash = SharedDocumentStore.hash(file.readBytes())
        val book = BookEntity("new", "Libro", null, BookFormat.PDF, file.name,
            file.absolutePath, hash, file.length(), 1L)
        File(folder, "bia-book-" + hash + "-00000000-0000-0000-0000-000000000001.bin")
            .writeBytes(ByteArray(file.length().toInt()))
        try {
            db.bookDao().insert(book)
            assertEquals(setOf(hash), SharedLibrary.syncStore(store, db, "a".repeat(32)).hashes)
            assertEquals(2, folder.listFiles()!!.count { it.name.startsWith("bia-book-") })
            val restored = File(root, "restored.pdf")
            SharedLibrary.stageFromStore(store, book, restored)
            assertArrayEquals(file.readBytes(), restored.readBytes())
        } finally { db.close(); root.deleteRecursively() }
    }

    @Test fun emptiedFolderRebuildsFromLocalBooksWithoutResettingDatabase() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "rebuild-" + UUID.randomUUID()).apply { mkdirs() }
        val folder = File(root, "cloud").apply { mkdirs() }
        val store = TestStore(folder)
        val a = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val original = File(root, "original.epub").apply { writeText("book bytes") }
        val book = BookEntity("book", "Libro", null, BookFormat.EPUB, original.name, original.absolutePath,
            SharedDocumentStore.hash(original.readBytes()), original.length(), 1L)
        try {
            a.bookDao().insert(book)
            a.readingDao().savePosition(ReadingPositionEntity(book.id, "page:3", .3f, 100L))
            assertTrue(SharedLibrary.syncStore(store, a, "a".repeat(32)).errors.isEmpty())
            folder.listFiles()!!.forEach { assertTrue(it.delete()) }
            assertTrue(store.list().isEmpty())
            assertEquals(setOf(book.contentHash), SharedLibrary.syncStore(store, a, "a".repeat(32)).hashes)
            assertEquals(setOf(book.contentHash), SharedLibrary.syncStore(store, b, "b".repeat(32)).hashes)
            assertEquals("page:3", b.readingDao().position(book.id)!!.locator)
            val downloaded = File(root, "downloaded.epub")
            SharedLibrary.stageFromStore(store, book, downloaded)
            assertArrayEquals(original.readBytes(), downloaded.readBytes())
            assertEquals(1, folder.listFiles()!!.count { it.name.startsWith("bia-book-") })
        } finally { a.close(); b.close(); root.deleteRecursively() }
    }

    @Test fun independentDevicesKeepBooksAndReconcilePositionsAndNotes() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "shared-journey-" + UUID.randomUUID()).apply { mkdirs() }
        val folder = File(root, "cloud").apply { mkdirs() }
        val store = TestStore(folder)
        val a = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val ownerA = "a".repeat(32)
        val ownerB = "b".repeat(32)
        fun local(id: String, text: String): BookEntity {
            val file = File(root, id + ".epub").apply { writeText(text) }
            return BookEntity(id, id, null, BookFormat.EPUB, file.name, file.absolutePath,
                SharedDocumentStore.hash(file.readBytes()), file.length(), 1L)
        }
        try {
            val first = local("first", "epub original one")
            val second = local("second", "epub original two")
            a.bookDao().insert(first)
            b.bookDao().insert(second)
            a.readingDao().savePosition(ReadingPositionEntity(first.id, "page:10", .5f, 100L))
            val note = AnnotationEntity("note", first.id, "page:10", "text", "original", "NOTE", 0, 1L, 100L)
            a.readingDao().insertAnnotation(note)
            assertTrue(SharedLibrary.syncStore(store, a, ownerA).errors.isEmpty())
            assertEquals(setOf(first.contentHash, second.contentHash), SharedLibrary.syncStore(store, b, ownerB).hashes)
            val remote = b.bookDao().findByHash(first.contentHash)!!
            assertTrue(remote.localPath.isBlank())
            val downloaded = File(root, "downloaded.epub")
            SharedLibrary.stageFromStore(store, remote, downloaded)
            assertArrayEquals(File(first.localPath).readBytes(), downloaded.readBytes())
            b.readingDao().savePosition(ReadingPositionEntity(remote.id, "page:2", .1f, 200L))
            b.readingDao().updateAnnotation(note.copy(bookId = remote.id, deletedAt = 201L, updatedAt = 201L))
            assertTrue(SharedLibrary.syncStore(store, b, ownerB).errors.isEmpty())
            assertEquals(setOf(first.contentHash, second.contentHash), SharedLibrary.syncStore(store, a, ownerA).hashes)
            assertEquals(.1f, a.readingDao().position(first.id)!!.progress, 0f)
            assertEquals(201L, a.readingDao().annotation(note.id)!!.deletedAt)
            assertTrue(File(first.localPath).delete())
            assertEquals(1, a.bookDao().clearLocalPath(first.id, first.localPath))
            assertTrue(SharedLibrary.syncStore(store, a, ownerA).errors.isEmpty())
            val restored = File(root, "restored.epub")
            SharedLibrary.stageFromStore(store, first, restored)
            assertArrayEquals(downloaded.readBytes(), restored.readBytes())
            assertEquals(2, folder.listFiles()!!.count { it.name.startsWith("bia-book-") })
            // An incomplete, unreceipted object must never become downloadable.
            File(folder, "bia-book-" + "f".repeat(64) + "-" + UUID.randomUUID() + ".bin").writeText("partial")
            assertEquals(setOf(first.contentHash, second.contentHash), SharedLibrary.syncStore(store, a, ownerA).hashes)
        } finally { a.close(); b.close(); root.deleteRecursively() }
    }
    @Test fun centralImportWithoutBackupRetainsOfflineOriginalAndReconcilesOnSecondDevice() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "import-no-backup-" + UUID.randomUUID()).apply { mkdirs() }
        val cloud = File(root, "cloud").apply { mkdirs() }
        val store = TestStore(cloud, namedOriginals = true)
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val receiver = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val original = File(root, "books/new/Mi libro.epub").apply {
            parentFile!!.mkdirs()
            writeText("new original")
        }
        val hash = SharedDocumentStore.hash(original.readBytes())
        val book = BookEntity("new", "Libro", null, BookFormat.EPUB, original.name,
            original.absolutePath, hash, original.length(), 1L)
        try {
            assertEquals(SharedWriteAccess.READY, SharedWriteAccess.evaluate(true, true, false))
            val result = BatchImport.run(listOf(book), true,
                importOne = { db.bookDao().insert(it); it },
                publishVerified = { throw java.io.IOException("Sin conexión") },
                removeStaging = { fail("No retirar originales sin verificación") })
            assertEquals("Sin conexión", result.centralError)
            assertTrue(original.isFile)
            assertNotNull(db.bookDao().findByHash(hash))
            // Retry from persisted Room and local bytes; no backup or ZIP configured.
            assertTrue(SharedLibrary.syncStore(store, db, "a".repeat(32), root).errors.isEmpty())
            assertEquals(setOf(hash), SharedLibrary.syncStore(store, receiver, "b".repeat(32)).hashes)
            val copy = File(root, "remote.epub")
            SharedLibrary.stageFromStore(store, receiver.bookDao().findByHash(hash)!!, copy)
            assertArrayEquals(original.readBytes(), copy.readBytes())
            SharedLibrary.evictVerifiedBatch(store, db, root, listOf(book))
            assertFalse(original.exists())
            assertEquals(listOf(book.fileName), cloud.listFiles()!!.filter { it.isFile }.map { it.name })
        } finally { db.close(); receiver.close(); root.deleteRecursively() }
    }

    @Test fun localEvictionChecksOnlySelectionDespiteUnrelatedErrors() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "selected-eviction-" + UUID.randomUUID()).apply { mkdirs() }
        val cloud = File(root, "cloud").apply { mkdirs() }
        val base = TestStore(cloud, namedOriginals = true)
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val owner = "a".repeat(32)
        val verified = mutableListOf<String>()
        var warning = false
        var denyWrites = false
        val store = object : SharedStore by base {
            override val readErrors: List<String>
                get() = if (warning) listOf("Incidencia técnica ajena a los originales") else emptyList()
            override fun verify(item: SharedDocumentStore.Item, hash: String, size: Long): Boolean {
                if (item.name.endsWith(".epub")) {
                    verified.add(item.name)
                    check(item.name != "unselected.epub") { "Original ajeno inaccesible" }
                }
                return base.verify(item, hash, size)
            }
            override fun create(name: String, mime: String, source: InputStream, hash: String, size: Long): SharedDocumentStore.Item {
                check(!denyWrites) { "Escritura no disponible" }
                return base.create(name, mime, source, hash, size)
            }
        }
        fun original(id: String): BookEntity {
            val file = File(root, "books/$id/$id.epub").apply {
                parentFile!!.mkdirs()
                writeText("original $id")
            }
            return BookEntity(id, id, null, BookFormat.EPUB, file.name, file.absolutePath,
                SharedDocumentStore.hash(file.readBytes()), file.length(), 1L)
        }
        try {
            val first = original("first")
            val second = original("second")
            val other = original("unselected")
            listOf(first, second, other).forEach { db.bookDao().insert(it) }
            val savedHistory = ReadingActivityEntity("eviction-history-saved", "session-before-eviction",
                first.contentHash, owner, 1000L, 2000L, "UTC", "VISUAL_ESTIMATED")
            val pendingHistory = savedHistory.copy(id = "eviction-history-offline",
                startMs = 3000L, endMs = 4000L)
            db.readingActivityDao().record(listOf(savedHistory))
            assertTrue(SharedLibrary.syncStore(base, db, owner, root).errors.isEmpty())
            // This event is still offline when the selected original is removed.
            db.readingActivityDao().record(listOf(pendingHistory))
            db.readingDao().savePosition(ReadingPositionEntity(first.id, "chapter:2", .2f, 100L))
            val note = AnnotationEntity("selected-note", first.id, "chapter:2", "quote", "retained note", "NOTE", 0, 1L, 101L)
            db.readingDao().insertAnnotation(note)
            // Even a provider that cannot write metadata may safely release a
            // verified local copy. Other originals must never be opened.
            warning = true
            denyWrites = true
            verified.clear()
            assertEquals(1, SharedLibrary.evictVerifiedBatch(store, db, root, listOf(first), repairOwner = owner))
            assertEquals(listOf(first.fileName), verified)
            assertFalse(File(first.localPath).exists())
            assertTrue(File(second.localPath).isFile)
            assertTrue(File(other.localPath).isFile)
            assertEquals("chapter:2", db.readingDao().position(first.id)!!.locator)
            assertEquals(setOf(savedHistory, pendingHistory),
                db.readingActivityDao().forBook(first.contentHash).toSet())
            assertEquals(first.contentHash, SharedDocumentStore.hash(File(cloud, first.fileName).readBytes()))

            // Missing selected remote original, with no safe publication:
            // the entire selected batch stays on the device.
            val fourth = original("fourth")
            db.bookDao().insert(fourth)
            warning = false
            assertTrue(SharedLibrary.syncStore(base, db, owner, root).errors.isEmpty())
            val remoteFourth = File(cloud, fourth.fileName)
            remoteFourth.writeBytes(ByteArray(fourth.sizeBytes.toInt()))
            try {
                SharedLibrary.evictVerifiedBatch(store, db, root, listOf(second, fourth), repairOwner = owner)
                fail("Same-size selected corruption must prevent local deletion")
            } catch (_: IllegalStateException) {
            } catch (_: IllegalArgumentException) {}
            assertTrue(File(second.localPath).isFile)
            assertTrue(File(fourth.localPath).isFile)
            assertTrue(remoteFourth.delete())
            verified.clear()
            try {
                SharedLibrary.evictVerifiedBatch(store, db, root, listOf(second, fourth), repairOwner = owner)
                fail("Missing selected original must prevent local deletion")
            } catch (_: IllegalStateException) {
            } catch (_: IllegalArgumentException) {}
            assertTrue(File(second.localPath).isFile)
            assertTrue(File(fourth.localPath).isFile)
            assertFalse(verified.contains(other.fileName))

            // Reattempt publishes only the absent selected original and
            // independently verifies the selected batch before removing it.
            denyWrites = false
            verified.clear()
            assertEquals(2, SharedLibrary.evictVerifiedBatch(store, db, root, listOf(second, fourth), repairOwner = owner))
            assertFalse(verified.contains(other.fileName))
            assertTrue(verified.containsAll(listOf(second.fileName, fourth.fileName)))
            assertFalse(File(second.localPath).exists())
            assertFalse(File(fourth.localPath).exists())
            assertTrue(File(other.localPath).isFile)
            assertEquals(fourth.contentHash, SharedDocumentStore.hash(File(cloud, fourth.fileName).readBytes()))
            val recovered = File(root, "recovered.epub")
            SharedLibrary.stageFromStore(base, db.bookDao().findById(first.id)!!, recovered)
            assertEquals(first.contentHash, SharedDocumentStore.hash(recovered.readBytes()))
            assertEquals("chapter:2", db.readingDao().position(first.id)!!.locator)
            assertEquals("retained note", db.readingDao().annotation(note.id)!!.body)
            assertTrue(SharedLibrary.syncStore(base, db, owner, root).errors.isEmpty())
            assertEquals(setOf(savedHistory, pendingHistory),
                db.readingActivityDao().forBook(first.contentHash).toSet())
            val fresh = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
            try {
                assertTrue(SharedLibrary.syncStore(base, fresh, "c".repeat(32)).errors.isEmpty())
                assertEquals("Offline history must survive local eviction and reach another installation",
                    setOf(savedHistory, pendingHistory),
                    fresh.readingActivityDao().forBook(first.contentHash).toSet())
            } finally { fresh.close() }
        } finally { db.close(); root.deleteRecursively() }
    }

    @Test fun batchCentralEvictionVerifiesAllBeforeRemovingAnyLocalOriginal() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "batch-" + UUID.randomUUID()).apply { mkdirs() }
        val cloud = File(root, "cloud").apply { mkdirs() }
        val store = TestStore(cloud)
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        fun original(id: String): BookEntity {
            val file = File(root, "books/$id/$id.pdf").apply { parentFile!!.mkdirs(); writeText(id) }
            return BookEntity(id, id, null, BookFormat.PDF, file.name, file.absolutePath,
                SharedDocumentStore.hash(file.readBytes()), file.length(), 1L)
        }
        try {
            val books = listOf(original("one"), original("two"))
            books.forEach { db.bookDao().insert(it) }
            assertTrue(SharedLibrary.syncStore(store, db, "a".repeat(32), root).errors.isEmpty())
            val missing = cloud.listFiles()!!.first { it.name.startsWith("bia-book-" + books.last().contentHash) }
            assertTrue(missing.delete())
            try {
                SharedLibrary.evictVerifiedBatch(store, db, root, books)
                fail("Missing remote original must block all eviction")
            } catch (_: IllegalArgumentException) {}
            assertTrue(books.all { File(it.localPath).isFile })
            assertTrue(SharedLibrary.syncStore(store, db, "a".repeat(32), root).errors.isEmpty())
            val progress = mutableListOf<Int>()
            val verifiedProgress = mutableListOf<Int>()
            assertEquals(1, SharedLibrary.evictVerifiedBatch(store, db, root, books,
                onProgress = { done, total -> assertEquals(2, total); progress.add(done) },
                onVerification = { checked, total ->
                    assertEquals(2, total)
                    assertTrue(books.all { File(it.localPath).isFile })
                    verifiedProgress.add(checked)
                }, cancelled = { progress.isNotEmpty() }))
            assertEquals(listOf(0, 2), verifiedProgress)
            assertEquals(listOf(1), progress)
            assertFalse(File(books.first().localPath).exists())
            assertTrue(File(books.last().localPath).isFile)
            assertEquals(1, SharedLibrary.evictVerifiedBatch(store, db, root, listOf(books.last())))
            for (book in books) {
                assertFalse(File(book.localPath).exists())
                assertTrue(db.bookDao().findById(book.id)!!.localPath.isBlank())
                val recovered = File(root, "recovered-" + book.id)
                SharedLibrary.stageFromStore(store, book, recovered)
                assertEquals(book.contentHash, SharedDocumentStore.hash(recovered.readBytes()))
            }
        } finally { db.close(); root.deleteRecursively() }
    }

    @Test fun persistentBatchSupportsLargeSelectionAndDoesNotPoisonQueueOnFailure() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val queue = com.javierrb35.bibliotecaia.ui.LibraryBatchQueue
        val action = com.javierrb35.bibliotecaia.ui.LibraryBatchAction.REMOVE
        val manager = androidx.work.WorkManager.getInstance(context)
        val wrongFolder = Uri.parse("content://invalid.test/tree/" + UUID.randomUUID())
        val books = (1..537).map { n ->
            BookEntity("test-" + UUID.randomUUID(), "Libro $n", null, BookFormat.EPUB,
                "$n.epub", "/private/test/$n.epub", n.toString().padStart(64, '0'), n.toLong(), 1L)
        }
        val first = queue.enqueue(context, action, wrongFolder, books)
        val second = queue.enqueue(context, action, wrongFolder, books.take(4))
        try {
            val snapshot = queue.read(context, first)
            assertEquals(537, snapshot.books.size)
            assertEquals(books.map { it.id }, snapshot.books.map { it.id })
            assertEquals(wrongFolder.toString(), snapshot.uri)
             suspend fun awaitResult(id: UUID): androidx.work.WorkInfo {
                repeat(150) {
                    val info = manager.getWorkInfoById(id).get(5, TimeUnit.SECONDS)
                    if (info != null && info.state.isFinished) return info
                    kotlinx.coroutines.delay(200)
                }
                error("WorkManager did not finish the persisted request")
            }
            val one = awaitResult(first)
            val two = awaitResult(second)
            // A changed folder must refuse writes, but must not block the next job.
            assertEquals(androidx.work.WorkInfo.State.SUCCEEDED, one.state)
            assertEquals(androidx.work.WorkInfo.State.SUCCEEDED, two.state)
            assertTrue(one.outputData.getString("summary").orEmpty().contains("0 de 537"))
            assertTrue(two.outputData.getString("summary").orEmpty().contains("0 de 4"))
        } finally {
            queue.clean(context, first)
            queue.clean(context, second)
        }
    }

    @Test fun pendingLocalRemovalHidesOnlyExactCopyAcrossQueueReloadAndPreservesOriginal() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val queue = com.javierrb35.bibliotecaia.ui.LibraryBatchQueue
        val search = com.javierrb35.bibliotecaia.ui.LibrarySearch
        val manager = androidx.work.WorkManager.getInstance(context)
        val root = File(context.cacheDir, "pending-removal-" + UUID.randomUUID()).apply { mkdirs() }
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val file = File(root, "first.epub").apply { writeText("protected original") }
        val book = BookEntity("pending-first", "Protected", null, BookFormat.EPUB,
            file.name, file.absolutePath, SharedDocumentStore.hash(file.readBytes()), file.length(), 1L)
        val otherFile = File(root, "second.epub").apply { writeText("unselected original") }
        val other = book.copy(id = "pending-second", title = "Other", fileName = otherFile.name,
            localPath = otherFile.absolutePath, contentHash = SharedDocumentStore.hash(otherFile.readBytes()),
            sizeBytes = otherFile.length())
        val folder = Uri.parse("content://invalid.test/tree/" + UUID.randomUUID())
        var requestId: UUID? = null
        try {
            db.bookDao().insert(book)
            db.bookDao().insert(other)
            val note = AnnotationEntity("pending-note", book.id, "chapter:2", "quote", "retained", "NOTE", 0, 1L, 101L)
            db.readingDao().insertAnnotation(note)
            val entries = db.bookDao().searchDocuments().first().map {
                search.index(it, true)
            }
            val id = queue.enqueue(context, com.javierrb35.bibliotecaia.ui.LibraryBatchAction.REMOVE,
                folder, listOf(book), initialDelayMillis = 3_600_000L)
            requestId = id
            val info = requireNotNull(manager.getWorkInfoById(id).get(5, TimeUnit.SECONDS))
            assertFalse(info.state.isFinished)
            repeat(2) { // Rebuild projection from persisted WorkManager request (no in-memory selection).
                val pending = queue.pendingRemovals(context, listOf(info))
                assertEquals(setOf(com.javierrb35.bibliotecaia.ui.LibraryBatchQueue.PendingCopy.of(book)), pending)
                val visible = queue.visibleEntries(entries, false, pending)
                assertEquals(listOf(other.id), visible.map { it.book.id })
                assertEquals(entries, queue.visibleEntries(entries, true, pending))
                assertEquals(2, queue.visibleEntries(entries.map {
                    if (it.book.id == book.id) it.copy(book = book.copy(localPath = book.localPath + ".new")) else it
                }, false, pending).size)
                assertTrue(file.isFile)
                assertEquals(book.localPath, db.bookDao().findById(book.id)!!.localPath)
                assertEquals("retained", db.readingDao().annotation(note.id)!!.body)
            }
            manager.cancelWorkById(id).result.get(5, TimeUnit.SECONDS)
            val cancelled = requireNotNull(manager.getWorkInfoById(id).get(5, TimeUnit.SECONDS))
            assertTrue(cancelled.state.isFinished)
            assertEquals(entries, queue.visibleEntries(entries, false, queue.pendingRemovals(context, listOf(cancelled))))
            assertTrue(file.isFile)
        } finally {
            requestId?.let {
                manager.cancelWorkById(it).result.get(5, TimeUnit.SECONDS)
                queue.clean(context, it)
            }
            db.close()
            root.deleteRecursively()
        }
    }

    @Test fun permanentDeletionPublishesTombstoneBeforeDeletingExactOriginalAndCanResume() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "permanent-delete-" + UUID.randomUUID()).apply { mkdirs() }
        val cloud = File(root, "cloud").apply { mkdirs() }
        val base = TestStore(cloud, namedOriginals = true)
        val a = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val original = File(root, "books/one/same.epub").apply { parentFile!!.mkdirs(); writeText("one") }
        val book = BookEntity("one", "One", null, BookFormat.EPUB, "same.epub", original.absolutePath,
            SharedDocumentStore.hash(original.readBytes()), original.length(), 1L)
        val otherFile = File(root, "books/two/same.epub").apply { parentFile!!.mkdirs(); writeText("two") }
        val other = BookEntity("two", "Two", null, BookFormat.EPUB, "same.epub", otherFile.absolutePath,
            SharedDocumentStore.hash(otherFile.readBytes()), otherFile.length(), 1L)
        try {
            a.bookDao().insert(book)
            a.bookDao().insert(other)
            assertTrue(SharedLibrary.syncStore(base, a, "a".repeat(32), root).errors.isEmpty())
            val stale = com.javierrb35.bibliotecaia.backup.BackupManager(a, "test").exportJson()
            com.javierrb35.bibliotecaia.backup.BackupManager(b, "test").restoreJson(stale, synchronize = true)
            val denied = object : SharedStore by base {
                override fun canDeleteOriginal(item: SharedDocumentStore.Item) = false
            }
            try {
                SharedLibrary.deletePermanentStore(denied, a, "a".repeat(32), root, book)
                fail("Provider denial must not commit the deletion")
            } catch (_: IllegalArgumentException) {}
            assertNotNull(a.bookDao().findById(book.id))
            assertTrue(original.exists())
            var began = false
            val failing = object : SharedStore by base {
                override fun deleteVerifiedOriginal(item: SharedDocumentStore.Item, hash: String, size: Long): Boolean {
                    assertTrue(began)
                    // Before the original can disappear the other device must
                    // already be able to read the tombstone.
                    assertTrue(base.list().filter { it.name.startsWith("bia-state-") }.any {
                        base.open(it).bufferedReader().use { reader ->
                            val state = org.json.JSONObject(reader.readText())
                            com.javierrb35.bibliotecaia.backup.BackupCodec.fromJson(state.getString("snapshot"))
                                .deletedBooks.any { deletion -> deletion.contentHash == book.contentHash }
                        }
                    })
                    return false
                }
            }
            try {
                SharedLibrary.deletePermanentStore(failing, a, "a".repeat(32), root, book) { began = true }
                fail("Remote deletion failure must not report completion")
            } catch (_: IllegalArgumentException) {}
            assertTrue(began)
            assertNull(a.bookDao().findById(book.id))
            // A stale peer must not download a deleted generation even if the
            // provider has not yet physically removed its original.
            val peerLocal = File(root, "peer-local").apply { mkdirs() }
            val peerCache = File(root, "peer-cache").apply { mkdirs() }
            val blocked = SharedLibrary.downloadBatchStore(base, b, listOf(book.contentHash), peerLocal, peerCache)
            assertEquals(0, blocked.completed)
            assertEquals(1, blocked.failures.size)
            assertNull(b.bookDao().findByHash(book.contentHash))
            assertTrue(peerCache.listFiles()!!.isEmpty())
            // Resume even though the Room row was already removed.
            SharedLibrary.deletePermanentStore(base, a, "a".repeat(32), root, book)
            assertFalse(original.exists())
            assertTrue(otherFile.exists())
            assertTrue(base.list().filter { it.name.endsWith(".epub") }.none {
                base.verify(it, book.contentHash, book.sizeBytes)
            })
            assertTrue(base.list().filter { it.name.endsWith(".epub") }.any {
                base.verify(it, other.contentHash, other.sizeBytes)
            })
            assertTrue(SharedLibrary.syncStore(base, b, "b".repeat(32)).errors.isEmpty())
            com.javierrb35.bibliotecaia.backup.BackupManager(b, "test").restoreJson(stale, synchronize = true)
            assertNull(b.bookDao().findByHash(book.contentHash))
            assertNotNull(b.bookDao().findByHash(other.contentHash))
            val reimport = book.copy(addedAt = System.currentTimeMillis() + 100000L, localPath = "")
            a.bookDao().insert(reimport)
            try {
                SharedLibrary.deletePermanentStore(base, a, "a".repeat(32), root, book)
                fail("A queued old deletion must not remove a new import")
            } catch (_: SharedLibrary.StaleDeletionSelection) {}
            assertEquals(reimport.addedAt, a.bookDao().findByHash(book.contentHash)!!.addedAt)
        } finally { a.close(); b.close(); root.deleteRecursively() }
    }
}
