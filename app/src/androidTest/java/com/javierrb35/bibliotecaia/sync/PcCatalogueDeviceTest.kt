package com.javierrb35.bibliotecaia.sync

import android.graphics.Bitmap
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.backup.TempReadingCache
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.DeletedBookEntity
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** ADR-010: an independent device reads the Windows catalogue without writing to the library. */
@RunWith(AndroidJUnit4::class)
class PcCatalogueDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val assets = InstrumentationRegistry.getInstrumentation().context.assets
    private lateinit var root: File
    private lateinit var folder: File
    private lateinit var db: AppDatabase
    private var opened = 0
    private var failOpens = 0
    private var failDeviceOpens = 0

    private inner class DirSource : PcCatalogue.Source {
        override val rootId: String get() = root.absolutePath
        override fun children(parentId: String) = File(parentId).listFiles().orEmpty().map {
            PcCatalogue.Doc(it.name, it.absolutePath, if (it.isDirectory) -1L else it.length(), it.isDirectory)
        }
        override fun open(doc: PcCatalogue.Doc): InputStream {
            opened++
            if (failOpens > 0 && doc.name.startsWith("bia-pack-")) { failOpens--; throw java.io.FileNotFoundException("tnh: Cello error 2") }
            if (failDeviceOpens > 0 && doc.name.startsWith("bia-dispositivo-")) { failDeviceOpens--; throw java.io.FileNotFoundException("tnh: Cello error 2") }
            return File(doc.documentId).inputStream()
        }
        override fun create(parentId: String, name: String, directory: Boolean): PcCatalogue.Doc {
            val file = File(parentId, name)
            check(!file.exists()) { "nunca se sobrescribe" }
            if (directory) check(file.mkdir()) else check(file.createNewFile())
            return PcCatalogue.Doc(name, file.absolutePath, if (directory) -1L else 0L, directory)
        }
        override fun write(doc: PcCatalogue.Doc) = File(doc.documentId).outputStream()
        override fun delete(doc: PcCatalogue.Doc) = File(doc.documentId).delete()
    }

    @Before fun setUp() {
        root = File(context.cacheDir, "pc-catalogue-" + UUID.randomUUID()).apply { mkdirs() }
        folder = File(root, PcCatalogue.FOLDER).apply { mkdirs() }
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        PcCatalogue.testSource = DirSource()
        PcCatalogue.resetForTest(context)
        File(context.cacheDir, "pc-covers").deleteRecursively()
    }

    @After fun tearDown() {
        PcCatalogue.resetForTest(context)
        PcCatalogue.testSource = null
        PcCatalogue.packRetryPausesMs = listOf(3_000L, 10_000L, 30_000L)
        db.close()
        root.deleteRecursively()
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun gzip(bytes: ByteArray) = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.toByteArray()

    private fun write(name: String, bytes: ByteArray) = File(folder, name).writeBytes(bytes)

    private fun pack(vararg books: JSONObject): JSONObject {
        val raw = gzip(JSONObject().put("version", 1).put("books", JSONArray(books.toList())).toString().toByteArray())
        val name = "bia-pack-v1-${sha(raw)}.json.gz"
        write(name, raw)
        return JSONObject().put("name", name).put("sha256", sha(raw)).put("bytes", raw.size).put("books", books.size)
    }

    private fun pointer(seq: Int, books: Int, packs: List<JSONObject>, covers: List<JSONObject> = emptyList()): String {
        val raw = JSONObject().put("version", 1).put("seq", seq).put("books", books)
            .put("packs", JSONArray(packs)).put("covers", JSONArray(covers)).toString().toByteArray()
        val name = "bia-catalogo-v1-$seq-${sha(raw)}.json"
        write(name, raw)
        return name
    }

    private fun entry(bytes: ByteArray, file: String, title: String, extra: JSONObject.() -> Unit = {}) =
        JSONObject().put("h", sha(bytes)).put("s", bytes.size).put("n", file).put("f", "EPUB").put("t", title).put("a", "Autora")
            .apply(extra)

    private fun epub(): ByteArray = assets.open("reader-sample.epub").use { it.readBytes() }

    @Test fun windowsProducedCatalogueIsReadWithoutConversion() = runBlocking {
        java.util.zip.ZipInputStream(assets.open("pc-import-fixture/catalogue.zip")).use { zip ->
            while (true) {
                val item = zip.nextEntry ?: break
                File(root, item.name).apply { parentFile?.mkdirs() }.writeBytes(zip.readBytes())
            }
        }
        val original = assets.open("pc-import-fixture/catalogue-original.epub").use { it.readBytes() }
        assertTrue("original en subcarpeta", File(root, "_Libros").isDirectory && !File(root, "Catálogo.epub").exists())
        val outcome = PcCatalogue.refresh(context, db)
        assertEquals(1, outcome.added)
        val book = requireNotNull(db.bookDao().findByHash(sha(original)))
        assertEquals("Título catálogo", book.title)
        assertEquals("", book.localPath)
        val result = PcCatalogue.downloadBatch(context, db, listOf(book.contentHash))
        assertEquals(listOf<String>(), result.failures)
        assertEquals(sha(original), sha(File(requireNotNull(db.bookDao().findByHash(book.contentHash)).localPath).readBytes()))
    }

    @Test fun refreshAddsRemoteBooksWithMetadataAndAppliesOnlyNewPacks() = runBlocking {
        val first = epub()
        val second = "segundo".toByteArray()
        val deleted = "borrado".toByteArray()
        db.backupDao().saveDeletedBook(DeletedBookEntity(sha(deleted), 1L))
        val stable = pack(entry(first, "Primero.epub", "Primero") {
            put("d", "Argumento del índice"); put("g", JSONArray(listOf("Clásico", "Clásico"))); put("c", JSONArray(listOf("Novela")))
        }, entry(deleted, "Borrado.epub", "Borrado"))
        val firstOutcome = PcCatalogue.refresh(context, db)
        assertNull("sin puntero aún", firstOutcome.pointer)
        val one = pointer(1, 2, listOf(stable))
        assertEquals(1, PcCatalogue.refresh(context, db).added)
        val book = requireNotNull(db.bookDao().findByHash(sha(first)))
        assertEquals("", book.localPath)
        assertEquals("Argumento del índice", db.synopsisDao().byBook(book.id)?.text)
        assertEquals(listOf("Clásico"), db.refsDao().tagNamesForBook(book.id))
        assertEquals(listOf("Novela"), db.refsDao().categoryNamesForBook(book.id))
        assertNull("la baja local se respeta", db.bookDao().findByHash(sha(deleted)))
        assertEquals(one, PcCatalogue.pointer(context))
        assertEquals(setOf(sha(first), sha(deleted)), PcCatalogue.hashes(context))

        // Local edits survive; same pointer is a no-op without reading packs.
        db.bookDao().update(book.copy(title = "Editado en el móvil"))
        opened = 0
        assertEquals(0, PcCatalogue.refresh(context, db).added)
        assertEquals(0, opened)

        val tail = pack(entry(second, "Segundo.epub", "Segundo"))
        pointer(2, 3, listOf(stable, tail))
        opened = 0
        assertEquals(1, PcCatalogue.refresh(context, db).added)
        assertEquals(2, opened) // pointer + new pack only
        assertEquals("Editado en el móvil", db.bookDao().findByHash(sha(first))?.title)
        assertNotNull(db.bookDao().findByHash(sha(second)))
        assertEquals(3, PcCatalogue.hashes(context).size)
        assertTrue("nunca escribe en la biblioteca", root.listFiles().orEmpty().all { it.name == PcCatalogue.FOLDER })
    }

    @Test fun indexFromBeforeAddedBooksIsUpgradedAndYearsAreFilledIn() = runBlocking {
        // Index as created by v0.1.307/308: no `own`/`covers` tables, catalogue already applied.
        PcCatalogue.closeIndexForTest()
        context.deleteDatabase("pc_catalogue_v2.db")
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath("pc_catalogue_v2.db").apply { parentFile?.mkdirs() }, null).use { old ->
            old.execSQL("CREATE TABLE entries(hash TEXT PRIMARY KEY, dir TEXT NOT NULL, file TEXT NOT NULL, size INTEGER NOT NULL, shard INTEGER, pack TEXT NOT NULL)")
            old.execSQL("CREATE TABLE shards(n INTEGER PRIMARY KEY, name TEXT NOT NULL, sha TEXT NOT NULL, bytes INTEGER NOT NULL)")
            old.execSQL("CREATE TABLE docs(parent TEXT NOT NULL, name TEXT NOT NULL, docId TEXT NOT NULL, size INTEGER NOT NULL, folder INTEGER NOT NULL, PRIMARY KEY(parent, name))")
            old.execSQL("CREATE TABLE applied(pack TEXT PRIMARY KEY)")
            old.version = 1
        }
        val first = epub()
        val second = "segundo".toByteArray()
        val third = "tercero".toByteArray()
        val packed = pack(
            entry(first, "Primero.epub", "Primero") {
                put("x", JSONArray().put(JSONArray().put("fecha de publicación").put("1998-05-01")).put(JSONArray().put("idioma").put("es"))
                    .put(JSONArray().put("serie").put("Saga Lunar")).put(JSONArray().put("número de serie").put("2.0")))
                put("g", JSONArray(listOf("Novela, Ciencia ficción", "control mental")))
            },
            entry(second, "Segundo.epub", "Segundo") {
                put("x", JSONArray().put(JSONArray().put("año de publicación").put("1970")).put(JSONArray().put("serie").put("Otra")))
                put("g", JSONArray(listOf("Policial")))
            },
            entry(third, "Tercero.epub", "Tercero") { put("x", JSONArray().put(JSONArray().put("fecha de publicación").put("2001"))) })
        val name = pointer(1, 3, listOf(packed))
        context.getSharedPreferences("pc_catalogue_v2", android.content.Context.MODE_PRIVATE).edit().putString("pointer", name).commit()
        // Already in Room from the earlier catalogue read, without a year.
        db.bookDao().insert(com.javierrb35.bibliotecaia.data.BookEntity(id = "b2", title = "Segundo", authors = null,
            format = com.javierrb35.bibliotecaia.data.BookFormat.EPUB, fileName = "Segundo.epub", localPath = "",
            contentHash = sha(second), sizeBytes = second.size.toLong(), addedAt = 1L))
        db.bookDao().insert(com.javierrb35.bibliotecaia.data.BookEntity(id = "b3", title = "Tercero", authors = null,
            format = com.javierrb35.bibliotecaia.data.BookFormat.EPUB, fileName = "Tercero.epub", localPath = "",
            contentHash = sha(third), sizeBytes = third.size.toLong(), addedAt = 1L, originalPublicationYear = 1890))

        assertNull("las carátulas ya no fallan con el índice antiguo", PcCatalogue.readCover(context, sha(first)))
        assertNull("se vuelve a leer el catálogo una vez", PcCatalogue.pointer(context))
        assertEquals(1, PcCatalogue.refresh(context, db).added)
        val added = requireNotNull(db.bookDao().findByHash(sha(first)))
        assertEquals(1998, added.publicationYear)
        assertEquals("Saga Lunar", added.series)
        assertEquals(2.0, requireNotNull(added.seriesIndex), 0.0)
        assertEquals("géneros del índice como categorías; el resto queda como etiqueta",
            setOf("Novela", "Ciencia ficción"), db.refsDao().categoryNamesForBook(added.id).toSet())
        assertTrue("control mental" in db.refsDao().tagNamesForBook(added.id))
        val completed = requireNotNull(db.bookDao().findByHash(sha(second)))
        assertEquals(1970, completed.publicationYear)
        assertEquals("Otra", completed.series)
        assertEquals(listOf("Policial"), db.refsDao().categoryNamesForBook(completed.id))
        val kept = requireNotNull(db.bookDao().findByHash(sha(third)))
        assertEquals("no se pisa un año ya conocido", 1890, kept.originalPublicationYear)
        assertNull(kept.publicationYear)
        assertEquals(name, PcCatalogue.pointer(context))
        // A second read adds nothing twice.
        PcCatalogue.resetForTest(context)
        PcCatalogue.refresh(context, db)
        assertEquals(listOf("Policial"), db.refsDao().categoryNamesForBook(completed.id))
    }

    @Test fun corruptPointerIsSkippedAndOriginalsAreVerifiedBeforeUse() = runBlocking {
        val bytes = epub()
        pointer(1, 1, listOf(pack(entry(bytes, "Libro.epub", "Libro"))))
        write("bia-catalogo-v1-2-${"0".repeat(64)}.json", "{}".toByteArray())
        assertEquals(1, PcCatalogue.refresh(context, db).added)
        val book = requireNotNull(db.bookDao().findByHash(sha(bytes)))

        val corrupt = bytes.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
        File(root, "Libro.epub").writeBytes(corrupt)
        val failed = PcCatalogue.downloadBatch(context, db, listOf(book.contentHash))
        assertEquals(1, failed.failures.size)
        assertEquals("", db.bookDao().findByHash(book.contentHash)?.localPath)
        assertNull(TempReadingCache.cached(context.cacheDir, book))

        File(root, "Libro.epub").writeBytes(bytes)
        PcCatalogue.fetchTemp(context, book)
        val temp = requireNotNull(TempReadingCache.cached(context.cacheDir, book))
        assertArrayEquals(bytes, temp.readBytes())
        val done = PcCatalogue.downloadBatch(context, db, listOf(book.contentHash))
        assertEquals(1, done.completed)
        val local = File(requireNotNull(db.bookDao().findByHash(book.contentHash)).localPath)
        assertEquals(sha(bytes), sha(local.readBytes()))
    }

    @Test fun packDriveFailsToOpenIsRetriedAndProgressIsKept() = runBlocking {
        PcCatalogue.packRetryPausesMs = listOf(1L, 1L, 1L)
        val first = epub()
        val second = "segundo".toByteArray()
        val a = pack(entry(first, "Primero.epub", "Primero"))
        val b = pack(entry(second, "Segundo.epub", "Segundo"))
        pointer(1, 2, listOf(a, b))
        failOpens = 2 // transient Drive error: retried after listing the folder again
        assertEquals(2, PcCatalogue.refresh(context, db).added)
        assertEquals(0, failOpens)

        PcCatalogue.resetForTest(context)
        db.clearAllTables()
        failOpens = 100 // persistent error: a clear message saying which pack, then a later refresh completes
        val error = runCatching { PcCatalogue.refresh(context, db) }.exceptionOrNull()
        assertTrue(error?.message.orEmpty(), error?.message.orEmpty().contains("paquete 1/2") &&
            error?.message.orEmpty().contains("Cello error 2"))
        failOpens = 0
        assertEquals(2, PcCatalogue.refresh(context, db).added)
    }

    @Test fun partialCloudListingIsNeverTakenAsComplete() {
        val columns = arrayOf("id", "name", "size", "mime")
        fun cursor(loading: Boolean, vararg rows: Array<Any?>) = android.database.MatrixCursor(columns).apply {
            rows.forEach { addRow(it) }
            extras = android.os.Bundle().apply { putBoolean(android.provider.DocumentsContract.EXTRA_LOADING, loading) }
        }
        val folder = arrayOf<Any?>("d1", PcCatalogue.FOLDER, null, android.provider.DocumentsContract.Document.MIME_TYPE_DIR)
        val book = arrayOf<Any?>("b1", "Libro.epub", 10L, "application/epub+zip")
        var calls = 0
        val listing = PcCatalogue.completeListing(pauseMs = 1L) {
            calls++
            if (calls < 3) cursor(true, book) else cursor(false, book, folder)
        }
        assertEquals(3, calls)
        assertEquals(listOf("Libro.epub", PcCatalogue.FOLDER), listing.map { it.name })
        assertTrue(listing.last().directory)
        val failure = runCatching { PcCatalogue.completeListing(attempts = 2, pauseMs = 1L) { cursor(true, book) } }
        assertTrue(failure.exceptionOrNull() is java.io.IOException)
    }

    @Test fun largeDriveRootIsSearchedInItsFirstPageWithoutWaitingForever() {
        val columns = arrayOf("id", "name", "size", "mime")
        fun cursor(loading: Boolean, vararg names: String) = android.database.MatrixCursor(columns).apply {
            names.forEach { addRow(arrayOf<Any?>(it, it, -1L, if (it.startsWith("_")) android.provider.DocumentsContract.Document.MIME_TYPE_DIR else "application/epub+zip")) }
            extras = android.os.Bundle().apply { putBoolean(android.provider.DocumentsContract.EXTRA_LOADING, loading) }
        }
        // Real Drive behaviour: 200 children, folders first, EXTRA_LOADING never clears.
        var calls = 0
        val found = PcCatalogue.findChild(pauseMs = 1L, query = { calls++; cursor(true, "_Catalogo", "_Libros", "A.epub") }, name = "_Libros")
        assertEquals(1, calls)
        assertTrue(requireNotNull(found).directory)
        assertNull(PcCatalogue.findChild(pauseMs = 1L, query = { cursor(false, "A.epub") }, name = "_Catalogo"))
        assertTrue(runCatching { PcCatalogue.findChild(attempts = 2, pauseMs = 1L, query = { cursor(true, "A.epub") }, name = "_Catalogo") }
            .exceptionOrNull() is java.io.IOException)
        assertTrue(PcCatalogue.validDir("_Libros/03/62"))
        assertTrue(listOf("../x", "_Libros/../x", "a/b/c/d", "_Libros//1").none { PcCatalogue.validDir(it) })
    }

    @Test fun coversComeFromVerifiedShards() = runBlocking {
        val bytes = epub()
        val jpeg = ByteArrayOutputStream().also {
            Bitmap.createBitmap(18, 27, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 65, it)
        }.toByteArray()
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z -> z.putNextEntry(ZipEntry(sha(bytes) + ".jpg")); z.write(jpeg); z.closeEntry() }
        }.toByteArray()
        val shardName = "bia-covers-v1-${sha(zip)}.zip"
        write(shardName, zip)
        val shard = JSONObject().put("n", 0).put("name", shardName).put("sha256", sha(zip)).put("bytes", zip.size).put("count", 1)
        pointer(1, 1, listOf(pack(entry(bytes, "Libro.epub", "Libro") { put("cv", 0) })), listOf(shard))
        PcCatalogue.refresh(context, db)
        assertArrayEquals(jpeg, PcCatalogue.readCover(context, sha(bytes)))
        opened = 0
        assertArrayEquals(jpeg, PcCatalogue.readCover(context, sha(bytes)))
        assertEquals("segunda lectura desde caché", 0, opened)
        assertNull(PcCatalogue.readCover(context, "f".repeat(64)))
    }

    private suspend fun localBook(bytes: ByteArray, name: String, title: String): com.javierrb35.bibliotecaia.data.BookEntity {
        val file = File(context.filesDir, "pc-test-" + UUID.randomUUID() + ".epub").apply { writeBytes(bytes) }
        val book = com.javierrb35.bibliotecaia.data.BookEntity(id = UUID.randomUUID().toString(), title = title,
            authors = "Autor local", format = com.javierrb35.bibliotecaia.data.BookFormat.EPUB, fileName = name,
            localPath = file.absolutePath, contentHash = sha(bytes), sizeBytes = bytes.size.toLong(), addedAt = 1L)
        db.bookDao().insert(book)
        return book
    }

    private fun deviceFiles() = File(folder, PcCatalogue.DEVICES).listFiles().orEmpty().filter { it.name.startsWith("bia-dispositivo-v1-") }
    private fun rootDeviceFiles() = folder.listFiles().orEmpty().filter { it.name.startsWith("bia-dispositivo-v1-") }

    @Test fun booksAddedOnAndroidJoinTheLibraryAndOtherDevicesSeeThem() = runBlocking {
        folder.deleteRecursively() // a library without any Windows catalogue yet
        val first = epub()
        val second = "segundo libro añadido en el móvil".toByteArray()
        val one = localBook(first, "Mi libro.epub", "Mi libro")
        // A different book already uses that name in its folder: it is kept.
        val dir = File(root, PcCatalogue.shardDir(one.contentHash)).apply { mkdirs() }
        File(dir, "Mi libro.epub").writeBytes("otro".toByteArray())
        // A file of this device written by an older version straight into `_Catalogo`.
        val legacy = gzip("""{"version":1,"books":[]}""".toByteArray())
        val own = com.javierrb35.bibliotecaia.sync.DeviceIdentity.id(context)
        folder.mkdirs()
        File(folder, "bia-dispositivo-v1-$own-1-${sha(legacy)}.json.gz").writeBytes(legacy)

        val result = PcCatalogue.publishLocal(context, db, setOf(one.contentHash))
        assertEquals(listOf<String>(), result.errors)
        assertEquals(1, result.verified)
        assertArrayEquals("otro".toByteArray(), File(dir, "Mi libro.epub").readBytes())
        assertArrayEquals(first, File(dir, "Mi libro (2).epub").readBytes())
        assertTrue(one.contentHash in PcCatalogue.hashes(context))
        assertEquals(1, deviceFiles().size)
        assertTrue("sustituye al archivo antiguo", deviceFiles().single().name.contains("-$own-2-"))
        assertEquals("nada nuevo junto a los ~200 archivos de Windows", listOf<File>(), rootDeviceFiles())
        assertTrue("el original local se conserva", File(one.localPath).isFile)

        val two = localBook(second, "Segundo.epub", "Segundo")
        assertEquals(1, PcCatalogue.publishLocal(context, db, setOf(two.contentHash)).verified)
        assertArrayEquals(second, File(root, PcCatalogue.shardDir(two.contentHash) + "/Segundo.epub").readBytes())
        val files = deviceFiles()
        assertEquals("solo queda el último archivo de este dispositivo", 1, files.size)
        // Same book again: nothing is uploaded twice.
        assertEquals(0, PcCatalogue.publishLocal(context, db, emptySet()).errors.size)
        assertEquals(1, File(root, PcCatalogue.shardDir(two.contentHash)).listFiles()!!.size)

        // Another device: its own file is read like the Windows catalogue.
        val raw = files.single().readBytes()
        files.single().delete()
        // Written by an older version: still read from `_Catalogo` itself.
        File(folder, "bia-dispositivo-v1-0123456789abcdef0123456789abcdef-7-${sha(raw)}.json.gz").writeBytes(raw)
        db.close()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        PcCatalogue.resetForTest(context)
        assertEquals(2, PcCatalogue.refresh(context, db).added)
        val remote = requireNotNull(db.bookDao().findByHash(one.contentHash))
        assertEquals("Mi libro", remote.title)
        assertEquals("Mi libro (2).epub", remote.fileName)
        assertEquals("", remote.localPath)
        assertEquals(listOf<String>(), PcCatalogue.downloadBatch(context, db, listOf(one.contentHash, two.contentHash)).failures)
        assertEquals(one.contentHash, sha(File(requireNotNull(db.bookDao().findByHash(one.contentHash)).localPath).readBytes()))
        // Unchanged files are not read again.
        opened = 0
        assertEquals(0, PcCatalogue.refresh(context, db).added)
        assertEquals(0, opened)
    }

    // ------------------------------------------- other devices' catalogues (#0.1.370 report)

    private fun deviceFile(device: String, seq: Int, vararg books: JSONObject): File {
        val raw = gzip(JSONObject().put("version", 1).put("device", device).put("books", JSONArray(books.toList())).toString().toByteArray())
        val dir = File(folder, PcCatalogue.DEVICES).apply { mkdirs() }
        return File(dir, "bia-dispositivo-v1-$device-$seq-${sha(raw)}.json.gz").apply { writeBytes(raw) }
    }

    private fun year(value: Int): JSONObject.() -> Unit = {
        put("x", JSONArray().put(JSONArray().put("año de publicación").put(value.toString())))
    }

    private fun hashesFound(q: String, filters: com.javierrb35.bibliotecaia.ui.LibrarySearch.Filters =
        com.javierrb35.bibliotecaia.ui.LibrarySearch.Filters()): Set<String> {
        com.javierrb35.bibliotecaia.ui.LibraryIndex.forget(db)
        com.javierrb35.bibliotecaia.ui.LibraryIndex.ensure(db)
        return com.javierrb35.bibliotecaia.ui.LibraryIndex.window(db,
            com.javierrb35.bibliotecaia.ui.LibraryIndex.Request(q, "ALL", false, "", filters), 0, 1000)
            .map { it.book.contentHash }.toSet()
    }

    @Test fun deviceCatalogueAddedLaterIsReadOnceEvenWithTheWindowsPointerUnchanged() = runBlocking {
        PcCatalogue.packRetryPausesMs = listOf(1L, 1L, 1L)
        // Windows has an earlier edition of the same work, with another hash.
        val variant = "variante anterior de la misma obra".toByteArray()
        pointer(75, 2, listOf(pack(entry("windows".toByteArray(), "Windows.epub", "Windows"),
            entry(variant, "El_novio_Freida_McFadden - Freida McFadden.epub", "El_novio_Freida_McFadden") {
                put("a", "Freida McFadden"); year(2026)() })))
        val earlier = (1..4).map { "anterior $it".toByteArray() }
        deviceFile("440ab" + "0".repeat(27), 1, *earlier.mapIndexed { i, b -> entry(b, "Anterior$i.epub", "Anterior $i") }.toTypedArray())
        val ownBook = "libro de este dispositivo".toByteArray()
        deviceFile(DeviceIdentity.id(context), 3, entry(ownBook, "Propio.epub", "Propio"))

        val first = PcCatalogue.refresh(context, db)
        assertEquals(6, first.added)
        assertEquals(1, first.devices.found)
        assertEquals("el archivo propio se reconoce y no se lee", 1, first.devices.own)
        assertNull(db.bookDao().findByHash(sha(ownBook)))

        // The pilot publishes one book later; the Windows pointer does not change.
        val novio = "el novio, edición nueva".toByteArray()
        deviceFile("78f72" + "0".repeat(27), 1, entry(novio, "El_novio_Freida_McFadden.epub", "El novio") {
            put("a", "Freida McFadden"); put("d", "Argumento"); put("g", JSONArray().put("Novela, Intriga, Psicológico")); year(2024)() })
        val second = PcCatalogue.refresh(context, db)
        assertEquals(1, second.added)
        assertEquals(1, second.devices.read)
        assertEquals(1, second.devices.alreadyRead)
        assertEquals(listOf<String>(), second.devices.failures)
        assertEquals(0, PcCatalogue.refresh(context, db).added)
        PcCatalogue.closeIndexForTest() // the app is closed and opened again
        val reopened = PcCatalogue.refresh(context, db)
        assertEquals(0, reopened.added)
        assertEquals(0, reopened.devices.read)
        assertTrue(sha(novio) in PcCatalogue.hashes(context))
        assertEquals("2 de Windows + 4 + 1; el archivo propio no cuenta", 7, PcCatalogue.hashes(context).size)
        assertEquals("dos ediciones distintas, dos fichas", "El novio", db.bookDao().findByHash(sha(novio))!!.title)
        assertNotNull(db.bookDao().findByHash(sha(variant)))

        // Large-library search: author, both spellings of the title, with filters active and reset.
        assertEquals(setOf(sha(novio), sha(variant)), hashesFound("McFadden"))
        assertEquals(setOf(sha(novio), sha(variant)), hashesFound("El novio"))
        assertEquals(setOf(sha(novio), sha(variant)), hashesFound("El_novio"))
        assertEquals(setOf(sha(novio), sha(variant)), hashesFound("McFadden",
            com.javierrb35.bibliotecaia.ui.LibrarySearch.Filters(decade = "2020-2029")))
        assertEquals(setOf<String>(), hashesFound("McFadden", com.javierrb35.bibliotecaia.ui.LibrarySearch.Filters(decade = "1900-1909")))
        assertEquals("filtros restablecidos", setOf(sha(novio), sha(variant)), hashesFound("McFadden"))
        assertEquals("ficha con sus metadatos", "Argumento", db.synopsisDao().byBook(db.bookDao().findByHash(sha(novio))!!.id)?.text)
    }

    @Test fun deviceCatalogueFailuresAreRetriedReportedAndNeverLoseBooksAlreadyRead() = runBlocking {
        PcCatalogue.packRetryPausesMs = listOf(1L, 1L, 1L)
        pointer(1, 1, listOf(pack(entry("w".toByteArray(), "W.epub", "W"))))
        val device = "abcde" + "0".repeat(27)
        val a = "libro a".toByteArray(); val b = "libro b".toByteArray(); val c = "libro c".toByteArray()
        deviceFile(device, 1, entry(a, "A.epub", "A"))
        assertEquals(2, PcCatalogue.refresh(context, db).added)

        // Drive fails to open a freshly published file twice: retried, read.
        deviceFile(device, 2, entry(a, "A.epub", "A"), entry(b, "B.epub", "B"))
        failDeviceOpens = 2
        val retried = PcCatalogue.refresh(context, db)
        assertEquals(1, retried.added)
        assertEquals(listOf<String>(), retried.devices.failures)

        // Persistent failure: reported (phase and cause), the books already read are kept.
        deviceFile(device, 3, entry(a, "A.epub", "A"), entry(b, "B.epub", "B"), entry(c, "C.epub", "C"))
        failDeviceOpens = 100
        val failed = PcCatalogue.refresh(context, db)
        assertEquals(0, failed.added)
        assertEquals(1, failed.devices.failures.size)
        assertTrue(failed.devices.failures.single(), failed.devices.failures.single().contains("abrir") &&
            failed.devices.failures.single().contains("Cello error 2"))
        assertTrue(PcCatalogue.status(context), PcCatalogue.status(context).contains("avisos"))
        assertTrue(sha(a) in PcCatalogue.hashes(context) && sha(b) in PcCatalogue.hashes(context))
        failDeviceOpens = 0
        assertEquals("se recupera en la siguiente actualización", 1, PcCatalogue.refresh(context, db).added)

        // A damaged file (its content does not match its name) is rejected and reported; nothing is lost.
        File(folder, PcCatalogue.DEVICES + "/bia-dispositivo-v1-$device-4-${"0".repeat(64)}.json.gz").writeBytes(gzip("{}".toByteArray()))
        val rejected = PcCatalogue.refresh(context, db)
        assertEquals(1, rejected.devices.failures.size)
        for (h in listOf(a, b, c)) {
            assertTrue(sha(h) in PcCatalogue.hashes(context))
            assertNotNull(db.bookDao().findByHash(sha(h)))
        }
        File(folder, PcCatalogue.DEVICES).listFiles()!!.filter { "-4-" in it.name }.forEach { it.delete() }

        // `_Dispositivos` temporarily missing from Drive's listing: reported, nothing purged.
        val devices = File(folder, PcCatalogue.DEVICES)
        val hidden = File(root, "oculta").also { check(devices.renameTo(it)) }
        val missing = PcCatalogue.refresh(context, db)
        assertFalse(missing.devices.folderVisible)
        assertTrue(missing.devices.failures.joinToString(), missing.devices.failures.any { it.contains(PcCatalogue.DEVICES) })
        for (h in listOf(a, b, c)) assertTrue(sha(h) in PcCatalogue.hashes(context))
        check(hidden.renameTo(devices))
        val back = PcCatalogue.refresh(context, db)
        assertEquals(listOf<String>(), back.devices.failures)
        assertEquals(1, back.devices.alreadyRead)
        assertEquals(4, PcCatalogue.hashes(context).size)
    }

    @Test fun diagnosisExplainsMissingRecordsAndRecoveryRespectsRemovedBooks() = runBlocking {
        val lost = "ficha perdida".toByteArray(); val removed = "quitada a propósito".toByteArray(); val kept = "presente".toByteArray()
        pointer(1, 3, listOf(pack(entry(lost, "Perdida.epub", "Perdida"), entry(removed, "Quitada.epub", "Quitada"),
            entry(kept, "Presente.epub", "Presente"))))
        val novio = "novio".toByteArray()
        deviceFile("78f72" + "0".repeat(27), 1, entry(novio, "El_novio.epub", "El novio"))
        assertEquals(4, PcCatalogue.refresh(context, db).added)
        // A record lost after an interruption (two sources) and one the user removed on purpose.
        for (h in listOf(lost, novio)) db.openHelper.writableDatabase.execSQL("DELETE FROM books WHERE contentHash=?", arrayOf(sha(h)))
        com.javierrb35.bibliotecaia.data.BookDeletion.remove(db, db.bookDao().findByHash(sha(removed))!!.id)
        // `_Catalogo` at Drive's 200-item listing limit.
        repeat(200 - folder.listFiles()!!.size) { File(folder, "relleno-$it.bin").writeBytes(byteArrayOf(1)) }
        fun count() = db.openHelper.readableDatabase.query("SELECT count(*) FROM books").use { it.moveToFirst(); it.getInt(0) }
        val before = count()

        val report = PcCatalogue.diagnose(context, db, listOf("Perdida", "novio", "Quitada"))
        assertEquals(2, report.missing)
        assertEquals(listOf(sha(removed)), report.removed.map { it.first })
        assertTrue(report.text, report.text.contains("200 elementos") && report.text.contains("como máximo 200"))
        assertTrue(report.text, report.text.contains("78f72 n.º 1") && report.text.contains(": leído"))
        assertTrue(report.text, report.text.contains("sin ficha: ${sha(lost).take(8)}"))
        assertTrue(report.text, report.text.contains("quitado: sí"))
        assertEquals("el diagnóstico no cambia nada", before, count())

        assertEquals(2, PcCatalogue.recoverMissing(context, db, emptySet()).added)
        assertNotNull(db.bookDao().findByHash(sha(lost)))
        assertNotNull(db.bookDao().findByHash(sha(novio)))
        assertNull("un libro quitado no vuelve sin decisión expresa", db.bookDao().findByHash(sha(removed)))
        assertEquals(0, PcCatalogue.diagnose(context, db, emptyList()).missing)
        assertEquals(1, PcCatalogue.recoverMissing(context, db, setOf(sha(removed))).added)
        assertNotNull(db.bookDao().findByHash(sha(removed)))
        assertEquals("nada se duplica", 0, PcCatalogue.recoverMissing(context, db, emptySet()).added)
        assertEquals(4, count())
    }

    @Test fun publishedEntriesGainMetadataAddedLaterAndOtherDevicesFillOnlyEmptyFields() = runBlocking {
        folder.deleteRecursively()
        val bytes = "yesteryear".toByteArray()
        val book = localBook(bytes, "Yesteryear.epub", "Yesteryear")
        assertEquals(1, PcCatalogue.publishLocal(context, db, setOf(book.contentHash)).verified)
        fun published(file: File) = JSONObject(java.util.zip.GZIPInputStream(file.inputStream()).bufferedReader().readText())
            .getJSONArray("books").getJSONObject(0)
        val firstFile = deviceFiles().single()
        val firstRaw = firstFile.readBytes()
        assertFalse(published(firstFile).has("d"))

        // The record is completed later on this device (automatic cataloguing or the user).
        db.synopsisDao().save(com.javierrb35.bibliotecaia.data.BookSynopsisEntity(book.id, "Argumento completo",
            com.javierrb35.bibliotecaia.backup.MetadataReconciler.IMPORTED_SYNOPSIS_PROVIDER, 1L, false))
        db.tagDao().insert(com.javierrb35.bibliotecaia.data.TagEntity("t-intriga", "Intriga"))
        db.refsDao().addBookTag(com.javierrb35.bibliotecaia.data.BookTagCrossRef(book.id, "t-intriga"))
        assertEquals(listOf<String>(), PcCatalogue.publishLocal(context, db, emptySet()).errors)
        val secondFile = deviceFiles().single()
        assertTrue(secondFile.name != firstFile.name)
        assertEquals("Argumento completo", published(secondFile).getString("d"))
        assertEquals("Intriga", published(secondFile).getJSONArray("g").getString(0))
        PcCatalogue.publishLocal(context, db, emptySet())
        assertEquals("sin cambios no se reescribe", secondFile.name, deviceFiles().single().name)
        val secondRaw = secondFile.readBytes()

        // Another device read the first version; it gains the synopsis but keeps its own tags.
        db.close()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        PcCatalogue.resetForTest(context)
        deviceFiles().forEach { it.delete() }
        val other = "0123456789abcdef0123456789abcdef"
        File(folder, PcCatalogue.DEVICES + "/bia-dispositivo-v1-$other-1-${sha(firstRaw)}.json.gz").writeBytes(firstRaw)
        assertEquals(1, PcCatalogue.refresh(context, db).added)
        val remote = db.bookDao().findByHash(book.contentHash)!!
        assertNull(db.synopsisDao().byBook(remote.id))
        db.tagDao().insert(com.javierrb35.bibliotecaia.data.TagEntity("t-mia", "Mía"))
        db.refsDao().addBookTag(com.javierrb35.bibliotecaia.data.BookTagCrossRef(remote.id, "t-mia"))
        File(folder, PcCatalogue.DEVICES + "/bia-dispositivo-v1-$other-2-${sha(secondRaw)}.json.gz").writeBytes(secondRaw)
        assertEquals(0, PcCatalogue.refresh(context, db).added)
        assertEquals("Argumento completo", db.synopsisDao().byBook(remote.id)?.text)
        assertEquals(listOf("Mía"), db.refsDao().tagNamesForBook(remote.id))
    }

    // ------------------------------------------- weekly register of books added by other devices

    @Test fun booksAddedByAnotherDeviceAreRegisteredOnceWithTheirOriginAndFirstSighting() = runBlocking {
        val service = "78f72" + "0".repeat(27)
        pointer(75, 1, listOf(pack(entry("windows".toByteArray(), "Windows.epub", "Windows"))))
        deviceFile(DeviceIdentity.id(context), 1, entry("propio".toByteArray(), "Propio.epub", "Propio"))
        val first = "primer libro del servicio".toByteArray()
        deviceFile(service, 1, entry(first, "Primero.epub", "Primero"))
        val before = System.currentTimeMillis()
        assertEquals(2, PcCatalogue.refresh(context, db).added)

        // Neither the Windows catalogue nor this device's own file is part of the register.
        val seen = PcCatalogue.arrivals(context).single()
        assertEquals(sha(first), seen.hash)
        assertEquals(service, seen.device)
        assertTrue("fecha de la primera lectura", seen.at >= before && seen.at == db.bookDao().findByHash(sha(first))!!.addedAt)

        // The service publishes its next file (cumulative): only the new book is registered, the first keeps its date.
        val second = "segundo libro del servicio".toByteArray()
        deviceFile(service, 2, entry(first, "Primero.epub", "Primero"), entry(second, "Segundo.epub", "Segundo"))
        assertEquals(1, PcCatalogue.refresh(context, db).added)
        val register = PcCatalogue.arrivals(context).associateBy { it.hash }
        assertEquals(setOf(sha(first), sha(second)), register.keys)
        assertEquals(seen, register[sha(first)])
        assertEquals(0, PcCatalogue.refresh(context, db).added)
        PcCatalogue.closeIndexForTest() // the app is closed and opened again
        assertEquals(register.values.toSet(), PcCatalogue.arrivals(context).toSet())
    }

    @Test fun booksAlreadyReadFromOtherDevicesJoinTheRegisterWhenTheIndexIsUpgraded() = runBlocking {
        val service = "78f72" + "0".repeat(27)
        val book = "libro leído antes de existir el registro".toByteArray()
        deviceFile(service, 1, entry(book, "Anterior.epub", "Anterior"))
        assertEquals(1, PcCatalogue.refresh(context, db).added)
        // An index from the previous version: same data, no register yet.
        PcCatalogue.closeIndexForTest()
        android.database.sqlite.SQLiteDatabase.openDatabase(context.getDatabasePath("pc_catalogue_v2.db").path, null,
            android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use { old ->
            old.execSQL("DROP TABLE arrivals")
            old.version = 4
        }
        val upgraded = PcCatalogue.arrivals(context).single()
        assertEquals(sha(book), upgraded.hash)
        assertEquals(service, upgraded.device)
        assertEquals("sin fecha propia: se usa la de la ficha", 0L, upgraded.at)
    }
}
