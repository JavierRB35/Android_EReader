package com.javierrb35.bibliotecaia.sync

import android.net.Uri
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.backup.BackupManager
import com.javierrb35.bibliotecaia.backup.CentralCatalogue
import com.javierrb35.bibliotecaia.backup.TempReadingCache
import com.javierrb35.bibliotecaia.data.AnnotationEntity
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.BookEntity
import com.javierrb35.bibliotecaia.data.BookFormat
import com.javierrb35.bibliotecaia.data.ReadingPositionEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID

/**
 * Lectura bajo demanda: el mismo código de producción de inventario, fusión de
 * metadatos, extracción verificada y caché temporal, con bases Room
 * independientes y carpeta compartida de prueba. La copia temporal conserva la
 * identidad del libro, jamás lo marca como descargado y «Descargar» la reutiliza
 * sin repetir la transferencia del original.
 */
@RunWith(AndroidJUnit4::class)
class OnDemandReadingJourneyTest {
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
            val target = if (namedOriginals && (name.startsWith("bia-state-") || SharedCoverArt.isName(name) || com.javierrb35.bibliotecaia.backup.ReadingHistoryBlocks.isName(name))) metadata.apply {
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

    @Test fun onDemandReadingKeepsIdentityMergesDataAndReusesVerifiedCopies() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "ondemand-" + UUID.randomUUID()).apply { mkdirs() }
        val cloud = File(root, "cloud").apply { mkdirs() }
        File(cloud, "_Sincronizacion").apply { mkdirs() }
        val ownerFiles = File(root, "owner-books").apply { mkdirs() }
        val readerFiles = File(root, "reader-books").apply { mkdirs() }
        val bytes = InstrumentationRegistry.getInstrumentation().context.assets
            .open("reader-sample.epub").use { it.readBytes() }
        val hash = SharedDocumentStore.hash(bytes)
        var originalReads = 0
        val delegate = TestStore(cloud, namedOriginals = true)
        val store = object : SharedStore by delegate {
            override fun open(item: SharedDocumentStore.Item): InputStream {
                if (item.name == "Libro.epub") originalReads++
                return delegate.open(item)
            }
            // verifiedCopy lee el original a través de extract; su
            // implementación por defecto despacha open sobre el delegado,
            // por lo que el conteo debe hacerse también aquí.
            override fun extract(item: SharedDocumentStore.Item, file: File, hash: String, size: Long) {
                if (item.name == "Libro.epub") originalReads++
                delegate.extract(item, file, hash, size)
            }
        }
        val owner = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val reader = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            // Dispositivo propietario: original local + ficha en Room.
            val original = File(ownerFiles, "Libro.epub").apply { writeBytes(bytes) }
            val id = "book-on-demand"
            owner.bookDao().insert(BookEntity(id, "Bajo demanda", "Autor",
                BookFormat.EPUB, "Libro.epub", original.absolutePath, hash, bytes.size.toLong(), 1L))
            assertTrue(SharedLibrary.syncStore(store, owner, "a".repeat(32)).errors.isEmpty())
            assertTrue(File(cloud, "Libro.epub").isFile)

            // Dispositivo lector: adopta el catálogo; el libro NO está descargado.
            assertTrue(SharedLibrary.syncStore(store, reader, "b".repeat(32)).errors.isEmpty())
            val remote = reader.bookDao().findByHash(hash)!!
            assertEquals("", remote.localPath)
            assertFalse(CentralCatalogue.local(remote))

            // El propietario publica posición y nota DESPUÉS de la adopción.
            withContext(Dispatchers.IO) {
                owner.readingDao().savePosition(ReadingPositionEntity(id, """{"reading":42}""", 0.42f, 2L))
                owner.readingDao().insertAnnotation(AnnotationEntity(
                    "note-ondemand", id, """{"reading":42}""", "Frase", "Mi nota", "NOTE", 0xFFD4B483.toInt(), 2L, 2L))
            }
            assertTrue(SharedLibrary.syncStore(store, owner, "a".repeat(32)).errors.isEmpty())

            // «Leer» bajo demanda: recuperación verificada en la caché temporal.
            SharedLibrary.fetchTempStore(store, context, reader, remote) { }
            val temp = TempReadingCache.fileFor(context.cacheDir, hash)
            assertTrue(temp.isFile)
            assertArrayEquals(bytes, temp.readBytes())
            // Verifica el motor real con la ruta .bin de caché, no solo los bytes.
            val publication = com.javierrb35.bibliotecaia.reader.epub.EpubOpener.open(context, temp)
            try {
                assertEquals("El jardín de las ideas", publication.metadata.title)
                assertEquals(3, publication.readingOrder.size)
            } finally { publication.close() }
            assertEquals(1, originalReads) // exactly one verified remote read
            // La copia temporal jamás convierte el libro en descargado.
            val stillRemote = reader.bookDao().findById(id)!!
            assertEquals("", stillRemote.localPath)
            assertFalse(CentralCatalogue.local(stillRemote))
            // Posición y nota de lectura fusionadas bajo la identidad original.
            assertEquals("""{"reading":42}""", reader.readingDao().position(id)!!.locator)
            val notes = reader.backupDao().annotationsAll()
            assertEquals(1, notes.size)
            assertEquals("note-ondemand", notes.single().id)
            assertEquals(1, reader.backupDao().booksAll().size)

            // Un lector activo protege su copia de la limpieza.
            TempReadingCache.pin(hash)
            assertEquals(0, TempReadingCache.sweep(context.cacheDir, limitBytes = 1L))
            assertTrue(temp.isFile)
            TempReadingCache.unpin(hash)

            // «Descargar» reutiliza la copia temporal verificada: sin retransferir.
            val readsBeforeDownload = originalReads
            val downloaded = SharedLibrary.downloadBatchStore(store, reader, listOf(hash),
                readerFiles, context.cacheDir)
            assertEquals(emptyList<String>(), downloaded.failures)
            assertEquals(1, downloaded.completed)
            assertEquals(readsBeforeDownload, originalReads) // no second transfer
            val permanent = reader.bookDao().findById(id)!!
            assertTrue(CentralCatalogue.local(permanent))
            assertArrayEquals(bytes, File(permanent.localPath).readBytes())
            // La copia redundante se retira; los datos de lectura permanecen.
            assertFalse(temp.exists())
            assertEquals("""{"reading":42}""", reader.readingDao().position(id)!!.locator)
            assertEquals(1, reader.backupDao().annotationsAll().size)

            // «Retirar del dispositivo» conserva todo y permite releer bajo demanda.
            assertEquals(1, SharedLibrary.evictVerifiedBatch(store, reader, readerFiles, listOf(permanent)))
            val evicted = reader.bookDao().findById(id)!!
            assertEquals("", evicted.localPath)
            assertFalse(CentralCatalogue.local(evicted))
            assertEquals("""{"reading":42}""", reader.readingDao().position(id)!!.locator)
            assertEquals(1, reader.backupDao().annotationsAll().size)
            SharedLibrary.fetchTempStore(store, context, reader, evicted) { }
            assertTrue(TempReadingCache.fileFor(context.cacheDir, hash).isFile)
            assertEquals(2, originalReads) // only the second on-demand read
            assertEquals(1, reader.backupDao().booksAll().size)
        } finally {
            owner.close(); reader.close()
            TempReadingCache.retire(context.cacheDir, setOf(hash))
            root.deleteRecursively()
        }
    }

    @Test fun corruptRemoteOriginalFailsOnDemandFetchWithoutLeftovers() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "ondemand-corrupt-" + UUID.randomUUID()).apply { mkdirs() }
        val cloud = File(root, "cloud").apply { mkdirs() }
        File(cloud, "_Sincronizacion").apply { mkdirs() }
        val ownerFiles = File(root, "owner-books").apply { mkdirs() }
        val bytes = "Original sano".toByteArray()
        val hash = SharedDocumentStore.hash(bytes)
        val store = TestStore(cloud, namedOriginals = true)
        val owner = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val reader = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val original = File(ownerFiles, "Roto.epub").apply { writeBytes(bytes) }
            val id = "book-corrupt"
            owner.bookDao().insert(BookEntity(id, "Roto", null,
                BookFormat.EPUB, "Roto.epub", original.absolutePath, hash, bytes.size.toLong(), 1L))
            assertTrue(SharedLibrary.syncStore(store, owner, "a".repeat(32)).errors.isEmpty())
            assertTrue(SharedLibrary.syncStore(store, reader, "b".repeat(32)).errors.isEmpty())
            // El original remoto se corrompe tras su publicación verificada.
            File(cloud, "Roto.epub").writeBytes(bytes.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() })
            val remote = reader.bookDao().findByHash(hash)!!
            try {
                SharedLibrary.fetchTempStore(store, context, reader, remote) { }
                throw AssertionError("Un original corrupto no puede publicarse")
            } catch (expected: IOException) {
                // Mensaje real y accionable, sin rastro de la descarga fallida.
                assertTrue(expected.message.orEmpty().contains("original central íntegro"))
            }
            assertFalse(TempReadingCache.fileFor(context.cacheDir, hash).exists())
            assertEquals(0, TempReadingCache.directory(context.cacheDir)
                .listFiles().orEmpty().count { it.name.endsWith(".part") })
            // El libro conserva su ficha y sus datos: sólo faltan los bytes.
            assertEquals("", reader.bookDao().findById(id)!!.localPath)
        } finally {
            owner.close(); reader.close()
            TempReadingCache.retire(context.cacheDir, setOf(hash))
            root.deleteRecursively()
        }
    }

    @Test fun centralZipModeFetchPublishesVerifiedTempWithoutPermanentLink() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "ondemand-zip-" + UUID.randomUUID()).apply { mkdirs() }
        val booksDir = File(root, "books").apply { mkdirs() }
        val bytes = "Original sintético de la copia central".toByteArray()
        val hash = SharedDocumentStore.hash(bytes)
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
