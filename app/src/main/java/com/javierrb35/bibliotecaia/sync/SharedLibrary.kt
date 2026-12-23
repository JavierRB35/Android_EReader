package com.javierrb35.bibliotecaia.sync

import android.content.Context
import android.net.Uri
import com.javierrb35.bibliotecaia.backup.CentralCatalogue
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.BookDeletion
import com.javierrb35.bibliotecaia.data.BookEntity
import com.javierrb35.bibliotecaia.importer.LocalBookCopyRemover
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/**
 * Connection to the library folder (ADR-010, 07/12/2026): every device is
 * independent. The folder holds the originals (`_Libros/NN/MM`) and the
 * read-only catalogue in `_Catalogo/`, read through [PcCatalogue]. Books added
 * on this device are uploaded and listed in its own catalogue file. Nothing
 * personal (positions, notes, collections, history) leaves the device; the
 * separate backup is unchanged.
 *
 * The device-to-device synchronization engine (shared state, paged catalogue,
 * Windows handoffs, per-device containers and the reading-position channel)
 * was removed in ADR-010 step 3. Its old files in Drive are never deleted here.
 */
object SharedLibrary {
    private const val PREFS = "shared_library_v1"
    /** Only a folder connection (mode `named_folder`) is a library. Connections
     * of the removed engine (ZIP containers, legacy folders) must be set up again. */
    private const val MODE_FOLDER = "named_folder"

    val changes = MutableStateFlow(0L)
    val coverChanges = MutableStateFlow(0L)

    data class Result(val verified: Int, val errors: List<String>)
    internal data class DownloadResult(val completed: Int, val failures: List<String>)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun uri(context: Context): Uri? = prefs(context).takeIf { it.getString("mode", null) == MODE_FOLDER }
        ?.getString("tree", null)?.let(Uri::parse)
    fun configured(context: Context) = uri(context) != null
    /** Kept for callers written before ADR-010: a configured library is always a folder. */
    fun namedFolderMode(context: Context): Boolean = configured(context)

    fun hasAccess(context: Context): Boolean {
        val selected = uri(context) ?: return false
        return context.contentResolver.persistedUriPermissions.any {
            it.uri == selected && it.isReadPermission && it.isWritePermission
        }
    }
    // Persisted SAF grants allow local staging even when the provider is offline.
    fun writeAccess(context: Context): SharedWriteAccess =
        SharedWriteAccess.evaluate(configured(context), hasAccess(context))

    /** Books in the library catalogue (Windows catalogue + books added from Android). */
    fun libraryHashes(context: Context): Set<String> = PcCatalogue.hashes(context)

    fun isLibraryDocument(context: Context, candidate: Uri): Boolean = uri(context) == candidate

    fun status(context: Context): String {
        if (!configured(context)) return "Sin carpeta de biblioteca conectada."
        val catalogue = PcCatalogue.status(context).ifBlank { "Catálogo pendiente de leer." }
        val failure = prefs(context).getString("last_error", "").orEmpty()
        return catalogue + if (failure.isBlank()) "" else "\nÚltimo aviso: " + failure.take(600)
    }

    fun recordFailure(context: Context, error: Exception) {
        prefs(context).edit().putString("last_error", error.message ?: error.javaClass.simpleName).apply()
        changes.value += 1
    }

    private fun clearFailure(context: Context) {
        if (prefs(context).contains("last_error")) prefs(context).edit().remove("last_error").apply()
    }

    /** Thumbnail from the catalogue cover shards (never downloads an original). */
    suspend fun readCover(context: Context, hash: String): ByteArray? = withContext(Dispatchers.IO) {
        runCatching { PcCatalogue.readCover(context, hash) }.getOrNull()
    }

    /**
     * Read-only connection: the Drive provider lists only the first 200
     * children of a large folder, so no full inventory or write probe is made.
     * The previous connection, Room and the backup are not changed until the
     * folder is accessible.
     */
    suspend fun connectNamedFolder(context: Context, db: AppDatabase, tree: Uri,
                                   onProgress: (String) -> Unit = {}): Result =
        withContext(Dispatchers.IO) {
            onProgress("Comprobando el acceso de lectura a la carpeta…")
            try { PcCatalogue.checkAccess(context, tree) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { throw NamedFolderSetupFailure(NamedFolderSetupFailure.Stage.FOLDER_ACCESS, e) }
            check(prefs(context).edit().putString("tree", tree.toString()).putString("mode", MODE_FOLDER)
                .remove("last_error").commit()) { "No se pudo guardar la nueva conexión." }
            changes.value += 1
            onProgress("Leyendo el catálogo de la biblioteca…")
            readCatalogue(context, db)
        }

    /** Read the catalogue (Windows + other devices); nothing is written. */
    private suspend fun readCatalogue(context: Context, db: AppDatabase): Result = try {
        Result(PcCatalogue.refresh(context.applicationContext, db).books, emptyList()).also { clearFailure(context) }
    } catch (e: CancellationException) { throw e }
    catch (e: Exception) {
        recordFailure(context, e)
        Result(0, listOf(com.javierrb35.bibliotecaia.ui.UserMessage.of(e, "No se pudo leer el catálogo de la biblioteca.")))
    }

    suspend fun refreshCatalogue(context: Context, db: AppDatabase, expectedUri: Uri? = null): Result =
        withContext(Dispatchers.IO) {
            if (expectedUri != null) require(uri(context) == expectedUri) { "La ubicación de biblioteca ha cambiado." }
            readCatalogue(context, db)
        }

    /** Books imported on this device join the library: upload and list them. */
    suspend fun publishImports(context: Context, db: AppDatabase, expectedUri: Uri,
                               selected: Set<String>): Result = withContext(Dispatchers.IO) {
        require(uri(context) == expectedUri) { "La biblioteca ha cambiado." }
        PcCatalogue.publishLocal(context, db, selected)
    }

    suspend fun download(context: Context, db: AppDatabase, hash: String,
                         onPhase: suspend (String) -> Unit = {}) {
        val result = downloadBatch(context, db, listOf(hash), expectedUri = uri(context), onPhase = onPhase)
        require(result.completed == 1) { result.failures.firstOrNull() ?: "No se ha confirmado la descarga." }
    }

    internal suspend fun downloadBatch(context: Context, db: AppDatabase, hashes: List<String>,
                                      expectedUri: Uri? = null,
                                      onPhase: suspend (String) -> Unit = {},
                                      onProgress: suspend (Int, Int, String) -> Unit = { _, _, _ -> }): DownloadResult =
        withContext(Dispatchers.IO) {
            require(expectedUri == null || uri(context) == expectedUri) { "La biblioteca ha cambiado." }
            PcCatalogue.downloadBatch(context.applicationContext, db, hashes, onPhase, onProgress)
        }

    /** On-demand reading: verified original in the temporary cache; Room is not touched. */
    internal suspend fun fetchTemp(context: Context, @Suppress("UNUSED_PARAMETER") db: AppDatabase,
                                   book: BookEntity, onPhase: suspend (String) -> Unit = {}) =
        PcCatalogue.fetchTemp(context.applicationContext, book, onPhase)

    /**
     * Delete on THIS device only. The original stays in the library; the local
     * tombstone keeps the catalogue from adding the book again.
     */
    internal suspend fun deletePermanent(context: Context, db: AppDatabase, expectedUri: Uri,
                                         selected: BookEntity, started: () -> Unit) =
        withContext(Dispatchers.IO) {
            require(uri(context) == expectedUri) { "La biblioteca ha cambiado." }
            started()
            deleteFromDevice(context, db, selected.id)
        }

    suspend fun deleteFromDevice(context: Context, db: AppDatabase, id: String) = withContext(Dispatchers.IO) {
        val removed = BookDeletion.remove(db, id)
        if (removed != null && CentralCatalogue.local(removed))
            runCatching { LocalBookCopyRemover.delete(context.filesDir, removed) }
        changes.value += 1
    }

    suspend fun evict(context: Context, db: AppDatabase, id: String) {
        val book = db.bookDao().findById(id) ?: error("Libro no encontrado.")
        evictSelection(context, db, requireNotNull(uri(context)) { "Conecta primero la carpeta de la biblioteca." },
            listOf(book))
    }

    /**
     * Remove the local copies of books whose original is in the library. A book
     * imported here but not yet uploaded is uploaded (and read back) first; any
     * book that cannot be found in the library keeps its local copy. Room keeps
     * notes, positions and the catalogue row.
     */
    internal suspend fun evictSelection(context: Context, db: AppDatabase, expectedUri: Uri,
                                        books: List<BookEntity>,
                                        onProgress: suspend (Int, Int) -> Unit = { _, _ -> },
                                        onVerification: suspend (Int, Int) -> Unit = { _, _ -> },
                                        cancelled: () -> Boolean = { false }): Int {
        require(books.isNotEmpty() && configured(context))
        if (cancelled()) return 0
        return withContext(Dispatchers.IO) {
            require(uri(context) == expectedUri) { "La ubicación de biblioteca ha cambiado." }
            suspend fun current(imported: BookEntity): BookEntity {
                val book = db.bookDao().findById(imported.id) ?: error("No se encuentra el libro seleccionado.")
                require(book.localPath == imported.localPath && book.contentHash == imported.contentHash &&
                    book.sizeBytes == imported.sizeBytes && CentralCatalogue.local(book)) { "El original local ha cambiado." }
                return book
            }
            val latest = books.map { if (cancelled()) return@withContext 0; current(it) }
            val missing = latest.filter { it.contentHash !in PcCatalogue.hashes(context) }
            if (missing.isNotEmpty()) {
                val published = PcCatalogue.publishLocal(context, db, missing.map { it.contentHash }.toSet())
                require(missing.all { it.contentHash in PcCatalogue.hashes(context) }) {
                    "No se pudo guardar el original en la biblioteca; se conserva la copia del dispositivo. " +
                        published.errors.joinToString(" · ").take(600)
                }
            }
            onVerification(0, latest.size)
            for ((index, book) in latest.withIndex()) {
                if (cancelled()) return@withContext 0
                require(runInterruptible { PcCatalogue.listed(context, book) }) {
                    "No se encuentra el original de «${book.title.take(80)}» en la biblioteca; se conserva la copia del dispositivo."
                }
                if ((index + 1) % 8 == 0 || index == latest.lastIndex) onVerification(index + 1, latest.size)
            }
            var removed = 0
            for (book in latest) {
                if (cancelled()) break
                withContext(NonCancellable) {
                    LocalBookCopyRemover.delete(context.filesDir, book)
                    check(db.bookDao().clearLocalPath(book.id, book.localPath) == 1)
                }
                removed++
                onProgress(removed, latest.size)
            }
            changes.value += 1
            removed
        }
    }
}
