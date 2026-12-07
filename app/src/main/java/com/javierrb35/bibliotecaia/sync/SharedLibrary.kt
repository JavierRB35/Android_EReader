package com.javierrb35.bibliotecaia.sync

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.javierrb35.bibliotecaia.data.BookDeletion
import com.javierrb35.bibliotecaia.data.DeletedBookEntity
import androidx.work.*
import com.javierrb35.bibliotecaia.BuildConfig
import com.javierrb35.bibliotecaia.backup.*
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.BookEntity
import com.javierrb35.bibliotecaia.data.BookSynopsisEntity
import com.javierrb35.bibliotecaia.data.BookTagCrossRef
import com.javierrb35.bibliotecaia.data.TagEntity
import com.javierrb35.bibliotecaia.importer.BookRichMetadataParser
import com.javierrb35.bibliotecaia.importer.LocalBookCopyRemover
import com.javierrb35.bibliotecaia.data.BookFormat
import com.javierrb35.bibliotecaia.ui.BookCoverLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import org.json.JSONObject

/**
 * Opt-in central folder. Immutable originals, immutable verified catalogue
 * publications, one local cache per device. ZIP is a separate recovery format.
 * Never trust file names as proof of content; never overwrite a peer's data.
 */
object SharedLibrary {
    /**
     * ADR-010 (07/12/2026): devices are independent. No device-to-device
     * synchronization is scheduled or published; the library folder is read
     * through PcCatalogue (catalogue published by Windows) and originals are
     * downloaded on demand. The legacy engine remains only for tests and for
     * reading existing data until it is removed.
     */
    val SYNC_DISABLED: Boolean get() = !legacyEngineForTests

    /** Instrumented tests of the legacy engine only (removed with it, ADR-010 step 3). */
    @Volatile internal var legacyEngineForTests = false
    private const val PREFS = "shared_library_v1"
    private const val MAX_STATE = 16 * 1024 * 1024
    private val mutex = Mutex()
    private val objectName = Regex("bia-book-([a-f0-9]{64})-[a-f0-9-]{36}\\.bin")
    private val stateName = Regex("bia-state-([a-f0-9]{32})-([0-9]{1,19})-([a-f0-9]{64})-[a-f0-9-]{36}\\.json")
    val changes = MutableStateFlow(0L)
    val coverChanges = MutableStateFlow(0L)
    private data class CoverIndex(val tree: Uri, val items: List<SharedDocumentStore.Item>, val checkedAt: Long)
    @Volatile private var coverIndex: CoverIndex? = null
    private val coverIndexMutex = Mutex()

    private fun rememberCovers(tree: Uri, items: List<SharedDocumentStore.Item>) {
        val covers = items.filter { SharedCoverArt.isName(it.name) }
        val previous = coverIndex
        coverIndex = CoverIndex(tree, covers, android.os.SystemClock.elapsedRealtime())
        if (previous == null || previous.tree != tree || previous.items.toSet() != covers.toSet())
            coverChanges.value += 1
    }

    /** Fetch only derived thumbnails, independent of the original-audit mutex. */
    suspend fun readCover(context: Context, hash: String): ByteArray? = withContext(Dispatchers.IO) {
        if (SYNC_DISABLED) return@withContext runCatching { PcCatalogue.readCover(context, hash) }.getOrNull()
        if (!namedFolderMode(context)) return@withContext null
        val tree = uri(context) ?: return@withContext null
        folderStore(context, tree, named = true).use { source ->
            val index = coverIndexMutex.withLock {
                val cached = coverIndex
                if (cached != null && cached.tree == tree &&
                    android.os.SystemClock.elapsedRealtime() - cached.checkedAt < 30_000L) cached
                else {
                    rememberCovers(tree, source.list())
                    coverIndex?.takeIf { it.tree == tree }
                }
            }
            if (uri(context) != tree) return@withContext null
            SharedCoverArt.read(source, index?.items.orEmpty(), hash)
        }
    }

    /** Separate browse-only index; listed receipts are not verified originals. */
    fun catalogueHashes(context: Context): Set<String> =
        prefs(context).getStringSet("catalogue_hashes", null)?.toSet() ?: hashes(context)

    data class Receipt(val hash: String, val name: String, val bytes: Long)
    data class Result(val verified: Int, val errors: List<String>)
    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun uri(context: Context): Uri? = prefs(context).getString("tree", null)?.let(Uri::parse)
    fun configured(context: Context) = uri(context) != null
    fun hashes(context: Context): Set<String> = prefs(context).getStringSet("hashes", emptySet()).orEmpty().toSet()
    /** Books in the library catalogue: ADR-010 catalogue, or the legacy verified set. */
    fun libraryHashes(context: Context): Set<String> = if (SYNC_DISABLED) PcCatalogue.hashes(context) else hashes(context)
    fun peerCount(context: Context): Int = filePeers(context).size
    fun connectedName(context: Context): String {
        val selected = uri(context) ?: return ""
        return runCatching {
            context.contentResolver.query(selected, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull() ?: if (fileMode(context)) "" else "Carpeta seleccionada"
    }
    fun hasAccess(context: Context): Boolean {
        val selected = uri(context) ?: return false
        return context.contentResolver.persistedUriPermissions.any {
            it.uri == selected && it.isReadPermission && it.isWritePermission
        }
    }
    fun needsRepair(context: Context): Boolean {
        val status = prefs(context).getString("status", "").orEmpty()
        return fileMode(context) && (prefs(context).getBoolean("owner_mismatch", false) ||
            status.contains("El archivo pertenece a otro dispositivo") ||
            status.contains("La identidad del archivo no coincide"))
    }
    // Persisted SAF grants allow local staging even when the provider is offline.
    // The actual publication and remote re-read verify effective access before eviction.
    fun writeAccess(context: Context): SharedWriteAccess =
        SharedWriteAccess.evaluate(configured(context), hasAccess(context), needsRepair(context))

    fun lastSuccess(context: Context): Long = prefs(context).getLong("last_success", 0L)
    fun healthy(context: Context): Boolean = hasAccess(context) &&
        prefs(context).getString("status", "").orEmpty().startsWith("Biblioteca comprobada:")
    fun catalogueReady(context: Context): Boolean = hasAccess(context) &&
        (healthy(context) || prefs(context).getString("status", "").orEmpty().startsWith("Catálogo sincronizado:"))
    fun lastPublication(context: Context): Long = prefs(context).getLong("last_publication", 0L)
    fun isLibraryDocument(context: Context, candidate: Uri): Boolean =
        (listOfNotNull(currentConnection(context)) + previousConnections(context)).any {
            it.uri == candidate || candidate.toString() in it.peers
        }
    fun status(context: Context): String {
        if (!configured(context)) return "Sin biblioteca compartida configurada."
        val mode = if (fileMode(context)) "Contenedor propio · ${filePeers(context).size} otros dispositivos vinculados"
            else "Carpeta compartida"
        return mode + "\n" + prefs(context).getString("status", "Pendiente de comprobar.").orEmpty() +
            (if (namedFolderMode(context)) prefs(context).getString("pc_import_status:" + uri(context), "")
                .orEmpty().let { if (it.isBlank()) "" else "\n" + it } else "")
    }

    data class SavedConnection(val uri: Uri, val files: Boolean, val peers: Set<String>, val named: Boolean = false) {
        val label: String get() = (if (files) "Contenedor" else "Carpeta") +
            " · " + (uri.lastPathSegment ?: uri.authority ?: "Almacenamiento").takeLast(90)
        internal fun encode() = JSONObject().put("uri", uri.toString()).put("files", files)
            .put("peers", org.json.JSONArray(peers.sorted())).put("named", named).toString()
        companion object {
            internal fun decode(value: String): SavedConnection {
                val obj = JSONObject(value)
                val peers = obj.getJSONArray("peers")
                return SavedConnection(Uri.parse(obj.getString("uri")), obj.getBoolean("files"),
                    (0 until peers.length()).map { peers.getString(it) }.toSet(), obj.optBoolean("named", false))
            }
        }
    }
    private fun currentConnection(context: Context): SavedConnection? = uri(context)?.let {
        SavedConnection(it, fileMode(context), filePeers(context).map(Uri::toString).toSet(), namedFolderMode(context))
    }
    fun previousConnections(context: Context): List<SavedConnection> =
        prefs(context).getStringSet("previous_connections", emptySet()).orEmpty()
            .mapNotNull { runCatching { SavedConnection.decode(it) }.getOrNull() }
            .filter { it.uri != uri(context) }.sortedBy { it.label }
    // Call only under the sync mutex, after the new destination is validated.
    // Keep old grants and remote files; do not change Room or the backup URI.
    private fun activate(context: Context, connection: SavedConnection) {
        val old = currentConnection(context)
        val history = previousConnections(context).filter { it.uri != connection.uri }.toMutableList()
        if (old != null && old.uri != connection.uri) history.add(old)
        val edit = prefs(context).edit().putString("tree", connection.uri.toString())
            .putString("mode", if (connection.files) "files" else if (connection.named) "named_folder" else "folder")
            .putStringSet("file_peers", connection.peers)
            .putStringSet("previous_connections", history.map { it.encode() }.toSet())
            .remove("owner_mismatch")
        if (old?.uri != connection.uri || old?.named != connection.named) edit.remove("hashes").remove("catalogue_hashes").remove("last_success").remove("last_publication").putString("status", "Pendiente de sincronizar.")
        check(edit.commit()) { "No se pudo guardar la nueva conexión." }
        changes.value += 1
    }
    suspend fun restoreConnection(context: Context, db: AppDatabase, connection: SavedConnection) = withContext(Dispatchers.IO) {
        mutex.withLock {
            require(connection in previousConnections(context)) { "Conexión anterior no disponible." }
            if (connection.files) {
                SharedFileStore(context, connection.uri, connection.peers.map(Uri::parse),
                    ReadingPositionSafSync.deviceId(context)).use { }
            } else folderStore(context, connection.uri, connection.named).use { it.list() }
            activate(context, connection)
        }
        schedule(context)
        sync(context, db)
    }

    private fun folderStore(context: Context, tree: Uri, named: Boolean = false): SharedDocumentStore {
        require(context.contentResolver.persistedUriPermissions.any {
            it.uri == tree && it.isReadPermission && it.isWritePermission
        }) { "La carpeta central no tiene permiso persistente de lectura y escritura." }
        return SharedDocumentStore(context, tree, named)
    }
    private fun filePeers(context: Context): List<Uri> =
        prefs(context).getStringSet("file_peers", emptySet()).orEmpty().map(Uri::parse)
    private fun store(context: Context): SharedStore {
        val selected = requireNotNull(uri(context)) { "Conecta una biblioteca central." }
        return if (prefs(context).getString("mode", "folder") == "files")
            SharedFileStore(context, selected, filePeers(context), ReadingPositionSafSync.deviceId(context))
        else folderStore(context, selected, namedFolderMode(context))
    }
    fun namedFolderMode(context: Context): Boolean = configured(context) && prefs(context).getString("mode", "folder") == "named_folder"
    fun fileMode(context: Context): Boolean = configured(context) && prefs(context).getString("mode", "folder") == "files"
    suspend fun connectFile(context: Context, db: AppDatabase, own: Uri, newDocument: Boolean = false) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val old = currentConnection(context)
            require(old == null || old.uri != own || old.files) { "No se puede usar una carpeta como archivo de biblioteca." }
            require(own != BackupRoutine.status(context).uri) {
                "Ese archivo es tu copia de seguridad. Crea un archivo nuevo para la biblioteca."
            }
            val saved = previousConnections(context).firstOrNull { it.uri == own && it.files }
            val repairing = newDocument && needsRepair(context) && old?.files == true
            if (newDocument) require(!isLibraryDocument(context, own)) {
                "Selecciona un archivo NUEVO. El archivo anterior y los vinculados se conservarán."
            }
            val peers = when {
                repairing && old != null -> old.peers + old.uri.toString()
                old != null && old.uri == own && old.files -> old.peers
                else -> saved?.peers.orEmpty()
            }
            val accepted = SharedFileStore(context, own, peers.map(Uri::parse),
                ReadingPositionSafSync.deviceId(context), requireEmpty = newDocument).use {
                it.commit()
                // The old owner-mismatch archive remains read-only. Never change its owner.
                if (repairing) it.acceptedPeers.map(Uri::toString).toSet() else peers
            }
            activate(context, SavedConnection(own, true, accepted))
        }
        schedule(context)
        sync(context, db)
    }
    suspend fun addFilePeer(context: Context, db: AppDatabase, peer: Uri) = withContext(Dispatchers.IO) {
        mutex.withLock {
            require(fileMode(context)) { "Crea primero el contenedor propio." }
            val own = requireNotNull(uri(context))
            require(peer != BackupRoutine.status(context).uri) {
                "Has seleccionado una copia de seguridad, no el archivo del otro dispositivo."
            }
            require(peer != own) { "Has elegido el archivo de este dispositivo. Selecciona el que creó el otro móvil o tablet." }
            val peers = (filePeers(context) + peer).distinct()
            require(peers.size <= 10)
            SharedFileStore(context, own, peers, ReadingPositionSafSync.deviceId(context)).use {
                require(peer in it.acceptedPeers) {
                    it.readErrors.joinToString(" · ").ifBlank { "No se pudo verificar el archivo seleccionado." }
                }
            }
            check(prefs(context).edit().putStringSet("file_peers", peers.map(Uri::toString).toSet()).commit())
        }
        sync(context, db)
    }
    suspend fun removeFilePeer(context: Context, peer: Uri) = withContext(Dispatchers.IO) {
        mutex.withLock {
            require(fileMode(context))
            check(prefs(context).edit().putStringSet("file_peers",
                (filePeers(context) - peer).map(Uri::toString).toSet())
                .putString("status", "Conexiones modificadas. Pendiente de comprobar.").commit())
            changes.value += 1
        }
        schedule(context)
    }
    fun linkedFiles(context: Context): List<Uri> = filePeers(context).sortedBy { it.toString() }
    private fun publishStatus(context: Context, hashes: Set<String>, errors: List<String>) {
        val message = if (errors.isEmpty()) "Biblioteca comprobada: " + hashes.size + " originales."
            else "Sincronización parcial: " + errors.joinToString(" · ").take(1200)
        val edit = prefs(context).edit().putStringSet("hashes", hashes).putString("status", message)
        if (errors.isEmpty()) edit.putStringSet("catalogue_hashes", hashes).putLong("last_success", System.currentTimeMillis()).remove("owner_mismatch")
        edit.apply()
        changes.value += 1
    }
    suspend fun connect(context: Context, db: AppDatabase, tree: Uri) = withContext(Dispatchers.IO) {
        mutex.withLock {
            require(uri(context) != tree || !fileMode(context)) { "El contenedor no es una carpeta." }
            folderStore(context, tree).use { it.probe() }
            activate(context, SavedConnection(tree, false, emptySet()))
        }
        schedule(context)
        sync(context, db)
    }

    /**
     * Authorize the selected folder, preserve the current catalogue's original
     * files, then switch. Do NOT merge an old catalogue just to move its books.
     * A new folder starts without stale historical snapshots.
     */
    suspend fun relocateFolder(context: Context, db: AppDatabase, tree: Uri): Result =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val previous = uri(context)
                val owner = ReadingPositionSafSync.deviceId(context)
                val result = folderStore(context, tree).use { target ->
                    target.probe()
                    val available = inventory(target).availableHashes()
                    val missing = db.backupDao().booksAll().filter {
                        !CentralCatalogue.local(it) && it.contentHash !in available
                    }
                    if (missing.isNotEmpty()) {
                        require(previous != null && previous != tree) {
                            "Hay libros sin original disponible. Recupera o elimina sus fichas antes de continuar: " +
                                missing.take(5).joinToString { it.title }
                        }
                        store(context).use { source ->
                            val sourceInventory = inventory(source)
                            for (book in missing) {
                                val temp = File.createTempFile("move-original-", ".bin", context.cacheDir)
                                try {
                                    verifiedCopy(source, sourceInventory, book, temp)
                                    val linked = OriginalLinker(context.filesDir).link(temp, listOf(book))
                                        ?: error("No se pudo conservar el original de " + book.title)
                                    check(db.bookDao().setLocalPath(linked.id, linked.contentHash, linked.localPath) == 1) { "El libro ya no pertenece a la biblioteca." }
                                } finally { temp.delete() }
                            }
                        }
                    }
                    val moved = syncStore(target, db, owner, context.filesDir)
                    require(moved.errors.isEmpty()) { moved.errors.joinToString(" · ") }
                    require(db.backupDao().booksAll().all { it.contentHash in moved.hashes }) {
                        "No se han podido comprobar todos los originales. Se conserva la conexión anterior."
                    }
                    activate(context, SavedConnection(tree, false, emptySet()))
                    publishStatus(context, moved.hashes, moved.errors)
                    moved
                }
                Result(result.hashes.size, result.errors)
            }.also { schedule(context) }
        }

    /**
     * Explicit new-layout migration. Do not create a second per-device ZIP or
     * convert an existing legacy tree in place. The old connection remains
     * available until all active originals are independently verified.
     */
    suspend fun connectNamedFolder(context: Context, db: AppDatabase, tree: Uri,
                                   onProgress: (String) -> Unit = {}): Result =
        withContext(Dispatchers.IO) {
            var stage = NamedFolderSetupFailure.Stage.FOLDER_ACCESS
            if (SYNC_DISABLED) {
                // ADR-010: read-only connection. The Drive provider lists only the
                // first 200 children of a large folder, so no full inventory/probe.
                onProgress("Comprobando el acceso de lectura a la carpeta…")
                try { PcCatalogue.checkAccess(context, tree) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { throw NamedFolderSetupFailure(stage, e) }
                mutex.withLock { activate(context, SavedConnection(tree, false, emptySet(), named = true)) }
                onProgress("Leyendo el catálogo de Windows…")
                return@withContext readPcCatalogue(context, db)
            }
            try {
            // Verify the selected destination independently of the previous
            // connection. A stale legacy URI must not masquerade as a Drive error.
            onProgress("Comprobando permisos de lectura y escritura…")
            folderStore(context, tree, named = true).use { it.probe() }
            onProgress("Integrando los datos de lectura anteriores…")
            stage = NamedFolderSetupFailure.Stage.LEGACY_PROGRESS
            // Preserve any newer positions from the previous standalone JSON channel.
            if (!namedFolderMode(context) && ReadingPositionSafSync.hasOwn(context)) {
                require(ReadingPositionSafSync.refresh(context, db)) {
                    "No se pudieron comprobar los avances anteriores. Se conserva la conexión anterior."
                }
            }
            mutex.withLock {
                val previous = currentConnection(context)
                val owner = ReadingPositionSafSync.deviceId(context)
                val result = folderStore(context, tree, named = true).use { target ->
                    stage = NamedFolderSetupFailure.Stage.TARGET_CATALOGUE
                    onProgress("Leyendo el catálogo compartido…")
                    val existing = inventory(target)
                    require(existing.errors.isEmpty()) { existing.errors.joinToString(" · ") }
                    require(existing.items.keys.none { objectName.matches(it) }) {
                        "Esta carpeta contiene originales del formato anterior. Elige una carpeta distinta para la biblioteca legible; la anterior se conservará."
                    }
                    // Pull old metadata before staging missing originals. Never delete
                    // either source files or local copies. A failed migration can retry.
                    if (previous != null && previous.uri != tree) {
                        stage = NamedFolderSetupFailure.Stage.LEGACY_LIBRARY
                        onProgress("Conservando originales de la ubicación anterior…")
                        store(context).use { source ->
                            val restored = pullStore(source, db, context.filesDir)
                            require(restored.errors.isEmpty()) { restored.errors.joinToString(" · ") }
                            val sourceInventory = inventory(source)
                            for (book in db.backupDao().booksAll()) {
                                if (CentralCatalogue.local(book) || SharedNamedOriginals.find(target, book) != null) continue
                                val temp = File.createTempFile("migrate-named-", ".bin", context.cacheDir)
                                try {
                                    verifiedCopy(source, sourceInventory, book, temp)
                                    val linked = OriginalLinker(context.filesDir).link(temp, listOf(book))
                                        ?: error("No se pudo conservar el original de " + book.title)
                                    check(db.bookDao().setLocalPath(linked.id, linked.contentHash, linked.localPath) == 1) { "El libro ya no pertenece a la biblioteca." }
                                } finally { temp.delete() }
                            }
                        }
                    }
                    stage = NamedFolderSetupFailure.Stage.SYNC
                    val moved = syncStore(target, db, owner, context.filesDir, onProgress = onProgress)
                    require(moved.errors.isEmpty()) { moved.errors.joinToString(" · ") }
                    // Fresh post-publication inventory and full SHA-256 verification.
                    stage = NamedFolderSetupFailure.Stage.VERIFY
                    verifyNamedCatalogue(target, db.backupDao().booksAll(), onProgress)
                    stage = NamedFolderSetupFailure.Stage.SAVE
                    onProgress("Guardando la configuración verificada…")
                    activate(context, SavedConnection(tree, false, emptySet(), named = true))
                    publishStatus(context, moved.hashes, moved.errors)
                    moved
                }
                Result(result.hashes.size, result.errors)
            }.also { schedule(context) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { throw NamedFolderSetupFailure(stage, e) }
        }

    private fun readBounded(store: SharedStore, item: SharedDocumentStore.Item): ByteArray =
        store.open(item).use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(32 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                require(out.size() + n <= MAX_STATE) { "Catálogo demasiado grande." }
                if (n > 0) out.write(buf, 0, n)
            }
            out.toByteArray()
        }

    private fun receipts(state: JSONObject): List<Receipt> {
        val version = state.getInt("version")
        require(version in 1..2)
        val array = state.getJSONArray("originals")
        require(array.length() <= 10000)
        return (0 until array.length()).map { i ->
            val row = array.getJSONObject(i)
            val receipt = Receipt(row.getString("hash"), row.getString("name"), row.getLong("bytes"))
            val legacy = objectName.matchEntire(receipt.name)?.groupValues?.get(1) == receipt.hash
            require((legacy || (version == 2 && SharedNamedOriginals.validName(receipt.name) &&
                receipt.hash.matches(Regex("[a-f0-9]{64}")))) && receipt.bytes in 1L..(512L * 1024 * 1024))
            receipt
        }
    }
    private data class Inventory(val receipts: Map<String, List<Receipt>>, val items: Map<String, List<SharedDocumentStore.Item>>,
                                 val states: List<String>, val errors: List<String>, val store: SharedStore) {
        fun resolve(receipt: Receipt): SharedDocumentStore.Item? = items[receipt.name].orEmpty().firstOrNull { item ->
            (item.size < 0 || item.size == receipt.bytes) && try {
                store.verify(item, receipt.hash, receipt.bytes)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { false }
        }
        fun available(hash: String): Boolean = receipts[hash].orEmpty().any {
            resolve(it) != null
        }
        fun availableHashes(): Set<String> = receipts.keys.filter(::available).toSet()
        fun listedHashes(): Set<String> = receipts.filterValues { candidates ->
            candidates.any { receipt -> items[receipt.name].orEmpty().any {
                !it.directory && (it.size < 0 || it.size == receipt.bytes)
            } }
        }.keys
    }
    /**
     * A named-folder download of an already catalogued book needs only its own
     * metadata before opening the reader. Keep the fresh, hash-verified remote
     * catalogue and its receipts; defer unrelated Room writes to normal sync.
     * A deletion of the selected hash or ambiguous selected identity takes the
     * original full reconciliation path (including generation handling).
     */
    private fun downloadState(json: String, snapshot: LibrarySnapshot, selectedHash: String): String? {
        val books = snapshot.books.filter { it.contentHash == selectedHash }
        if (snapshot.deletedBooks.any { it.contentHash == selectedHash } ||
            books.size > 1 || books.any { selected -> snapshot.books.count { it.id == selected.id } != 1 })
            return json
        val selected = books.singleOrNull() ?: return null
        val notes = snapshot.annotations.filter { it.bookId == selected.id }
        val noteIds = notes.mapTo(HashSet()) { it.id }
        val scoped = snapshot.copy(
            books = books,
            bookCategories = snapshot.bookCategories.filter { it.bookId == selected.id },
            bookTags = snapshot.bookTags.filter { it.bookId == selected.id },
            collectionBooks = snapshot.collectionBooks.filter { it.bookId == selected.id },
            annotations = notes,
            versions = snapshot.versions.filter { it.annotationId in noteIds },
            positions = snapshot.positions.filter { it.bookId == selected.id },
            synopses = snapshot.synopses.filter { it.bookId == selected.id },
            classifications = snapshot.classifications.filter { it.bookId == selected.id },
            deletedBooks = emptyList(),
            readingActivity = emptyList(),
            analyticsEdits = emptyList(),
        )
        return BackupCodec.toJson(scoped, BuildConfig.VERSION_NAME, 0L)
    }

    private fun inventory(store: SharedStore, downloadHash: String? = null,
                          files: List<SharedDocumentStore.Item> = store.list()): Inventory {
        val items = files.groupBy { it.name }
        val states = mutableListOf<String>()
        val found = mutableListOf<Receipt>()
        val errors = store.readErrors.toMutableList()
        val perDevice = files.mapNotNull { item ->
            stateName.matchEntire(item.name)?.takeIf { it.groupValues[2].toLongOrNull() != null }?.let { it to item }
        }.groupBy { it.first.groupValues[1] }
        // Only the latest valid publication per device is needed. Previous
        // immutable publications remain available for recovery, not re-merged.
        for (versions in perDevice.values) {
            for ((match, item) in versions.sortedByDescending { it.first.groupValues[2].toLong() }) {
            try {
                val bytes = readBounded(store, item)
                require(SharedDocumentStore.hash(bytes) == match.groupValues[3]) { "Catálogo incompleto." }
                val root = JSONObject(String(bytes, Charsets.UTF_8))
                val json = root.getString("snapshot")
                val snapshot = BackupCodec.fromJson(json)
                val books = snapshot.books.associateBy { it.contentHash }
                val verified = receipts(root).filter { r ->
                    val book = books[r.hash]
                    book != null && book.sizeBytes == r.bytes
                }
                if (downloadHash == null) states.add(json)
                else downloadState(json, snapshot, downloadHash)?.let(states::add)
                found.addAll(verified)
                break
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { errors.add("No se pudo leer " + item.name.take(32)) }
            }
        }
        return Inventory(found.distinct().groupBy { it.hash }, items, states, errors, store)
    }

    /**
     * Prepare the migration of an existing named-folder catalogue, using the
     * verified legacy reader, in a NEW private on-disk Room database. No live
     * Room rows are changed and neither legacy states nor originals are retired.
     *
     * This is a migration candidate, not an active-generation switch. Older
     * clients can still write; an unchanged listing is NOT distributed exclusion.
     * If the source changes, refuse to return the candidate as current. Any
     * already uploaded immutable pages remain harmless and reusable.
     */
    internal suspend fun publishLegacyMigrationCandidate(context: Context, store: SharedStore,
                                                        privateParent: File,
                                                        onProgress: (String) -> Unit = {}): String =
        withContext(Dispatchers.IO) {
            require(store.namedOriginals) { "La migración requiere una carpeta compartida." }
            require(privateParent.isDirectory)
            fun stateItems(listing: List<SharedDocumentStore.Item>): List<SharedDocumentStore.Item> {
                require(store.readErrors.isEmpty()) { "Listado de origen incompleto." }
                val matched = listing.mapNotNull { item ->
                    stateName.matchEntire(item.name)?.let { match ->
                        require(!item.directory && (match.groupValues[2].toLongOrNull() ?: 0L) > 0L)
                        (match.groupValues[1] to match.groupValues[2].toLong()) to item
                    }
                }
                require(matched.isNotEmpty()) { "No hay un catálogo previo que migrar." }
                require(matched.map { it.first }.distinct().size == matched.size) {
                    "Generaciones de origen ambiguas; conserva el catálogo anterior."
                }
                return matched.map { it.second }.sortedBy { it.name }
            }
            val listing = store.list()
            val baseline = stateItems(listing)
            val inv = inventory(store, files = listing)
            require(inv.errors.isEmpty() && inv.states.isNotEmpty()) { "Catálogo anterior no verificado." }
            val scratch = java.nio.file.Files.createTempDirectory(privateParent.toPath(), "bia-migration-").toFile()
            try {
                val db = androidx.room.Room.databaseBuilder(context.applicationContext, AppDatabase::class.java,
                    File(scratch, "catalogue.db").absolutePath).build()
                try {
                    // There is no real device's filesDir: even an effective
                    // tombstone is only reconciled inside the disposable Room.
                    val manager = BackupManager(db, BuildConfig.VERSION_NAME)
                    for (json in inv.states) {
                        coroutineContext.ensureActive()
                        manager.restoreJson(json, synchronize = true)
                    }
                    CatalogueReceiptIndex.create(scratch).use { receipts ->
                        val batch = ArrayList<Receipt>(CataloguePages.MAX_ROWS)
                        var after = ""
                        var inclusive = true
                        var count = 0L
                        while (true) {
                            coroutineContext.ensureActive()
                            val books = db.backupDao().catalogueBooks(after, inclusive, 32)
                            if (books.isEmpty()) break
                            for (book in books) {
                                coroutineContext.ensureActive()
                                var verified = false
                                for (receipt in inv.receipts[book.contentHash].orEmpty()) {
                                    if (receipt.bytes != book.sizeBytes || inv.resolve(receipt) == null) continue
                                    verified = true
                                    batch.add(receipt)
                                    if (batch.size == CataloguePages.MAX_ROWS) {
                                        receipts.addBatch(batch)
                                        batch.clear()
                                    }
                                }
                                require(verified) {
                                    "Original previo no verificado: " + book.title.take(80)
                                }
                                count++
                                // catalogueBooks is ordered by contentHash, not by the book UUID.
                                after = book.contentHash
                            }
                            inclusive = false
                            onProgress("Originales anteriores verificados: " + count)
                        }
                        if (batch.isNotEmpty()) receipts.addBatch(batch)
                        require(stateItems(store.list()) == baseline) {
                            "El catálogo anterior cambió durante la migración."
                        }
                        // History is deliberately outside catalogue pages. Reuse
                        // its existing verified reconciliation rather than silently
                        // discard embedded historical activity or invent a new format.
                        val historyListing = store.list()
                        require(stateItems(historyListing) == baseline)
                        require(SharedReadingHistory.reconcile(store, db, historyListing)) {
                            "Historial anterior pendiente de verificar."
                        }
                        CatalogueExporter(db).prepareWithReceipts(scratch, receipts.ordered()).use { prepared ->
                            require(stateItems(store.list()) == baseline)
                            val name = SharedPagedCatalogue.publish(store, prepared, scratch)
                            // No pointer, retirement, or enablement follows this
                            // check. A provider with stale listings cannot prove CAS.
                            require(stateItems(store.list()) == baseline) {
                                "El catálogo anterior cambió; el candidato no se activará."
                            }
                            name
                        }
                    }
                } finally { db.close() }
            } finally { scratch.deleteRecursively() }
        }

    /**
     * Explicit candidate cycle, not yet routed from the production worker.
     * Merge every visible legacy/paged writer into disposable Room, preserving
     * independent history and receipt aliases. Only publish after validating
     * all inputs. Live Room and all existing remote originals remain untouched.
     * An explicit bounded Windows handoff may add only verified new identities.
     * The caller retains the immutable request; this does not retire it or
     * claim that a real device has consumed the new generation.
     */
    internal suspend fun reconcilePagedCandidate(context: Context, store: SharedStore,
                                                  owner: String, privateParent: File,
                                                  onProgress: (String) -> Unit = {},
                                                  pcHandoff: CompleteBackupArchive.Contents? = null,
                                                  pcItems: List<SharedDocumentStore.Item> = emptyList(),
                                                  localDb: AppDatabase? = null,
                                                  onAdopted: (SharedDocumentStore.Item, CompleteBackupArchive.Contents) -> Unit = { _, _ -> }): SharedPagedHeads.Head =
        withContext(Dispatchers.IO) {
            require(store.namedOriginals && privateParent.isDirectory)
            require(owner.matches(Regex("[a-f0-9]{32}")))
            fun legacyItems(list: List<SharedDocumentStore.Item>): List<SharedDocumentStore.Item> {
                require(store.readErrors.isEmpty()) { "Listado incompleto." }
                val matched = list.mapNotNull { item ->
                    stateName.matchEntire(item.name)?.let { match ->
                        require(!item.directory && (match.groupValues[2].toLongOrNull() ?: 0L) > 0L)
                        (match.groupValues[1] to match.groupValues[2].toLong()) to item
                    }
                }
                require(matched.map { it.first }.distinct().size == matched.size) {
                    "Generaciones de origen ambiguas."
                }
                return matched.map { it.second }.sortedBy { it.name }
            }
            val listing = store.list()
            val legacy = legacyItems(listing)
            val heads = SharedPagedHeads.read(store)
            require(legacy.isNotEmpty() || heads.isNotEmpty()) { "No hay catálogo compartido verificado." }
            val inv = inventory(store, files = listing)
            require(inv.errors.isEmpty())
            fun checkLegacy() {
                require(legacyItems(store.list()) == legacy) {
                    "Cambió el catálogo anterior; vuelve a reconciliar."
                }
            }
            val scratch = java.nio.file.Files.createTempDirectory(privateParent.toPath(), "bia-reconcile-").toFile()
            try {
                val db = androidx.room.Room.databaseBuilder(context.applicationContext, AppDatabase::class.java,
                    File(scratch, "catalogue.db").absolutePath).build()
                try {
                    CatalogueReceiptIndex.create(scratch).use { claims ->
                        val manager = BackupManager(db, BuildConfig.VERSION_NAME)
                        for (json in inv.states) {
                            coroutineContext.ensureActive()
                            manager.restoreJson(json, synchronize = true)
                        }
                        for (batch in inv.receipts.values.asSequence().flatten().chunked(CataloguePages.MAX_ROWS))
                            claims.mergeBatch(batch)
                        for (manifest in heads.map { it.manifest }.distinct()) {
                            coroutineContext.ensureActive()
                            SharedPagedCatalogue.stage(store, manifest, scratch).use { staged ->
                                // Validate the source's semantic identity before merging claims.
                                CatalogueRestorer(db, BuildConfig.VERSION_NAME).restoreCatalogue(staged, scratch)
                                staged.replay(setOf(CataloguePages.Section.ORIGINALS)) { _, rows ->
                                    claims.mergeBatch(rows.map(CatalogueReceiptCodec::decode))
                                }
                            }
                            onProgress("Generación de catálogo reconciliada.")
                        }
                        // #193 activation: this device's own Room (notes, positions,
                        // edits, tombstones) joins the same merge, through the same
                        // verified page transport and restorer as every peer.
                        if (localDb != null) {
                            CatalogueExporter(localDb).prepare(scratch).use { local ->
                                val manifest = CataloguePages.encodeCompactManifest(local.references)
                                CataloguePages.stage(manifest, CataloguePages.hash(manifest), scratch, 4) { ref ->
                                    local.open(ref)
                                }.use { staged ->
                                    CatalogueRestorer(db, BuildConfig.VERSION_NAME).restoreCatalogue(staged, scratch)
                                }
                            }
                            onProgress("Cambios locales incorporados.")
                        }
                        suspend fun adopt(pcHandoff: CompleteBackupArchive.Contents) {
                            SharedPcImports.validate(pcHandoff)
                            val incoming = BackupCodec.fromJson(pcHandoff.json)
                            val hashes = incoming.books.map { it.contentHash }
                            val deleted = db.backupDao().deletedBooksByHashes(hashes)
                                .associate { it.contentHash to Long.MAX_VALUE }
                            val existing = db.backupDao().booksByHashes(hashes)
                                .associate { it.contentHash to Long.MAX_VALUE }
                            // The Windows package is never an edit or resurrection.
                            val fresh = manager.withoutDeletedBooks(incoming, deleted + existing)
                            val tags = fresh.bookTags.map { it.tagId }.toSet()
                            val additions = fresh.copy(tags = fresh.tags.filter { it.id in tags })
                            // Windows writes a verified native filename before its
                            // handoff. Require that exact visible document; read its
                            // bytes only if the provider omits the size (#193:
                            // downloads verify). Never scan 160k unrelated originals.
                            val newReceipts = additions.books.map { book ->
                                coroutineContext.ensureActive()
                                val matches = inv.items[book.fileName].orEmpty().filter {
                                    !it.directory && (it.size < 0 || it.size == book.sizeBytes)
                                }
                                val item = requireNotNull(matches.singleOrNull()) {
                                    "Original Windows no visible o ambiguo: " + book.title.take(80)
                                }
                                require(SharedPcImports.trustedListing(item, book.fileName, book.sizeBytes) ||
                                    store.verify(item, book.contentHash, book.sizeBytes)) {
                                    "Original Windows no íntegro: " + book.title.take(80)
                                }
                                Receipt(book.contentHash, item.name, book.sizeBytes)
                            }
                            claims.mergeBatch(newReceipts)
                            if (additions.books.isNotEmpty())
                                manager.restoreJson(BackupCodec.toJson(additions, BuildConfig.VERSION_NAME, 0), synchronize = true)
                            // Existing thumbnails always win; only new identities
                            // may acquire a thumbnail from this handoff. Fail closed
                            // on unavailable publication instead of claiming success.
                            val newHashes = additions.books.map { it.contentHash }.toSet()
                            for ((hash, file) in pcHandoff.coverFiles) {
                                if (hash !in newHashes) continue
                                coroutineContext.ensureActive()
                                if (SharedCoverArt.read(store, store.list(), hash) != null) continue
                                require(file.length() in 1L..SharedCoverArt.MAX_BYTES.toLong())
                                val bytes = requireNotNull(BookCoverLoader.jpegFromBytes(file.readBytes())) {
                                    "Carátula Windows no válida."
                                }
                                SharedCoverArt.publish(store, hash, bytes)
                                require(SharedCoverArt.read(store, store.list(), hash) != null) {
                                    "Carátula Windows aún no verificada."
                                }
                            }
                            onProgress("Envío Windows verificado; nuevas identidades: " + additions.books.size)
                        }
                        require(pcItems.map { it.name }.distinct().size == pcItems.size) {
                            "Envíos Windows ambiguos."
                        }
                        if (pcHandoff != null) adopt(pcHandoff)
                        // A single reconciliation/export/publication for all the
                        // selected packages. Stage and release each bounded ZIP
                        // independently; no list of decoded snapshots in memory.
                        for (item in pcItems.sortedBy { it.name }) {
                            coroutineContext.ensureActive()
                            val packageStage = java.nio.file.Files.createTempDirectory(scratch.toPath(), "bia-pc-").toFile()
                            try {
                                val content = SharedPcImports.read(store, item, packageStage)
                                adopt(content)
                                onAdopted(item, content)
                            } finally { packageStage.deleteRecursively() }
                        }
                        CatalogueReceiptIndex.create(scratch).use { active ->
                            val output = ArrayList<Receipt>(CataloguePages.MAX_ROWS)
                            var after = ""
                            var inclusive = true
                            var count = 0L
                            while (true) {
                                coroutineContext.ensureActive()
                                val books = db.backupDao().catalogueBooks(after, inclusive, 32)
                                if (books.isEmpty()) break
                                for (book in books) {
                                    var cursor = ""
                                    var listed = false
                                    while (true) {
                                        val batch = claims.forHash(book.contentHash, cursor)
                                        if (batch.isEmpty()) break
                                        for (receipt in batch) {
                                            require(receipt.bytes == book.sizeBytes) {
                                                "Tamaño incompatible para un original catalogado."
                                            }
                                            // A receipt plus a visible matching name/size is
                                            // not a byte audit. Actual downloads still verify SHA.
                                            if (inv.items[receipt.name].orEmpty().count {
                                                    !it.directory && (it.size < 0 || it.size == receipt.bytes)
                                                } != 1) continue
                                            listed = true
                                            output.add(receipt)
                                            if (output.size == CataloguePages.MAX_ROWS) {
                                                active.addBatch(output)
                                                output.clear()
                                            }
                                        }
                                        cursor = CatalogueReceiptCodec.key(batch.last())
                                    }
                                    if (!listed && localDb != null) {
                                        // A book first published by this device: its own
                                        // exact named original, same trust as receipts above.
                                        inv.items[book.fileName].orEmpty().singleOrNull()
                                            ?.takeIf { SharedPcImports.trustedListing(it, book.fileName, book.sizeBytes) }
                                            ?.let {
                                                output.add(Receipt(book.contentHash, it.name, book.sizeBytes))
                                                if (output.size == CataloguePages.MAX_ROWS) {
                                                    active.addBatch(output)
                                                    output.clear()
                                                }
                                                listed = true
                                            }
                                    }
                                    require(listed) { "Original anterior no listado: " + book.title.take(80) }
                                    count++
                                    // catalogueBooks is ordered by contentHash, not by the book UUID.
                                after = book.contentHash
                                }
                                inclusive = false
                                onProgress("Originales catalogados y listados: " + count)
                            }
                            if (output.isNotEmpty()) active.addBatch(output)
                            checkLegacy()
                            require(SharedPagedHeads.read(store) == heads)
                            require(SharedReadingHistory.reconcile(store, db, store.list())) {
                                "Historial pendiente de reconciliar."
                            }
                            CatalogueExporter(db).prepareWithReceipts(scratch, active.ordered()).use { prepared ->
                                checkLegacy()
                                val head = SharedPagedHeads.publish(store, owner, prepared, scratch, heads)
                                checkLegacy()
                                head
                            }
                        }
                    }
                } finally { db.close() }
            } finally { scratch.deleteRecursively() }
        }

    /**
     * Explicit candidate receiver for all visible Windows requests. One
     * independent publication, then a verified replay into the supplied Room.
     * Requests remain durable even when replay fails or a device is offline.
     * Not yet connected to the production WorkManager or legacy writers.
     */
    internal suspend fun receivePagedWindowsCandidate(context: Context, store: SharedStore,
                                                       db: AppDatabase, owner: String,
                                                       privateParent: File,
                                                       onProgress: (String) -> Unit = {}): SharedPagedHeads.Head? =
        withContext(Dispatchers.IO) {
            require(store.namedOriginals && privateParent.isDirectory)
            val packages = store.pcImports().sortedBy { it.name }
            require(store.readErrors.isEmpty()) { "Listado de envíos Windows incompleto." }
            if (packages.isEmpty()) return@withContext null
            val head = reconcilePagedCandidate(context, store, owner, privateParent,
                onProgress = onProgress, pcItems = packages)
            require(SharedPagedHeads.read(store).any { it == head }) {
                "Generación publicada aún no confirmada."
            }
            SharedPagedCatalogue.restore(store, head.manifest, db, BuildConfig.VERSION_NAME, privateParent)
            head
        }

    internal data class PagedOutcome(val ran: Boolean, val fingerprint: String,
                                     val adopted: Int, val retired: Int)

    /** Everything a paged cycle depends on, without opening any document. */
    internal suspend fun pagedFingerprint(store: SharedStore, owner: String, revision: Long): String {
        val listing = store.list()
        require(store.readErrors.isEmpty()) { "Listado incompleto." }
        val legacy = listing.filter { stateName.matches(it.name) }.map { it.name }.sorted()
        val heads = SharedPagedHeads.read(store).map { "${it.owner}:${it.sequence}:${it.manifest}" }.sorted()
        val packages = store.pcImports().map { it.name }.sorted()
        return SharedDocumentStore.hash((listOf(owner, revision.toString()) + legacy + heads + packages)
            .joinToString("\n").toByteArray(Charsets.UTF_8))
    }

    /**
     * #193 production paged cycle. Merges legacy writers, every visible paged
     * head, this device's Room and all visible Windows requests in one private
     * reconciliation; publishes this device's head; replays the verified
     * generation into the live Room; reconciles history; then retires requests
     * this device may retire. Skips all work when nothing it depends on changed.
     * Never deletes originals, states or pages.
     */
    internal suspend fun syncPagedStore(context: Context, store: SharedStore, db: AppDatabase,
                                        owner: String, privateParent: File, revision: Long,
                                        previous: String?, onProgress: (String) -> Unit = {}): PagedOutcome =
        withContext(Dispatchers.IO) {
            require(store.namedOriginals && privateParent.isDirectory)
            val before = pagedFingerprint(store, owner, revision)
            if (before == previous) return@withContext PagedOutcome(false, before, 0, 0)
            val packages = store.pcImports().sortedBy { it.name }
            val adopted = ArrayList<Pair<SharedDocumentStore.Item, CompleteBackupArchive.Contents>>()
            val stage = java.nio.file.Files.createTempDirectory(privateParent.toPath(), "bia-paged-sync-").toFile()
            // Scoped to this cycle (callers hold the sync mutex); tests may preset a cache.
            val previousCache = SharedPagedCatalogue.pageCache
            if (previousCache == null)
                SharedPagedCatalogue.pageCache = File(context.cacheDir, "bia-catalog-pages")
            try {
                val head = reconcilePagedCandidate(context, store, owner, stage, onProgress = onProgress,
                    pcItems = packages, localDb = db) { item, content ->
                    // Only metadata needed after publication; staged files are released.
                    adopted.add(item to content.copy(staged = emptyMap(), coverFiles = emptyMap()))
                }
                require(SharedPagedHeads.read(store).any { it == head }) {
                    "Generación publicada aún no confirmada."
                }
                SharedPagedCatalogue.restore(store, head.manifest, db, BuildConfig.VERSION_NAME, stage)
                require(SharedReadingHistory.reconcile(store, db, store.list())) {
                    "Historial pendiente de reconciliar."
                }
                var retired = 0
                for ((item, content) in adopted) {
                    coroutineContext.ensureActive()
                    if (!SharedPcImports.mayRetire(content, owner)) continue
                    if (SharedPcImports.shouldEnqueue(content, owner) &&
                        com.javierrb35.bibliotecaia.catalog.AutoCatalogSettings.newBooksEnabled(context)) {
                        val incoming = SharedPcImports.classificationHashes(content)
                        val ids = incoming.mapNotNull { db.bookDao().findByHash(it)?.id }.filter { id ->
                            val row = db.classificationDao().byBook(id)
                            row == null || row.status ==
                                com.javierrb35.bibliotecaia.data.BookClassificationEntity.STATUS_PENDING
                        }
                        if (ids.isNotEmpty())
                            com.javierrb35.bibliotecaia.catalog.AutoCatalogQueue.enqueue(context, all = false, ids = ids)
                    }
                    if (store.retirePcImport(item)) retired++
                }
                store.commit()
                PagedOutcome(true, pagedFingerprint(store, owner, revision), adopted.size, retired)
            } finally {
                stage.deleteRecursively()
                SharedPagedCatalogue.trimPageCache()
                SharedPagedCatalogue.pageCache = previousCache
            }
        }

    /**
     * A provider may have committed the original before a catalogue publication
     * was interrupted. Reuse an existing immutable object only after verifying
     * its actual SHA-256 and size, never solely by filename. Do not delete
     * duplicates: other devices or historic recovery snapshots may reference them.
     * This reduces retry duplicates; it is not a cross-device atomic reservation.
     */
    private fun findVerifiedUnpublishedOriginal(store: SharedStore, inv: Inventory,
                                               book: BookEntity): Receipt? {
        return inv.items.values.asSequence().flatten().filter { item ->
            objectName.matchEntire(item.name)?.groupValues?.get(1) == book.contentHash &&
                (item.size < 0 || item.size == book.sizeBytes)
        }.sortedBy { it.name }.firstOrNull { item ->
            try { store.verify(item, book.contentHash, book.sizeBytes) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { false }
        }?.let { Receipt(book.contentHash, it.name, book.sizeBytes) }
    }

    private fun upload(store: SharedStore, book: BookEntity, file: File,
                       excludedNames: Set<String> = emptySet()): Receipt {
        require(file.isFile && file.length() == book.sizeBytes &&
            OriginalLinker(file.parentFile ?: File(".")).sha256Hex(file) == book.contentHash) {
            "Original local no válido: " + book.title.take(80)
        }
        if (store.namedOriginals) {
            val item = SharedNamedOriginals.ensure(store, book, file, excludedNames)
            return Receipt(book.contentHash, item.name, book.sizeBytes)
        }
        val name = "bia-book-" + book.contentHash + "-" + UUID.randomUUID() + ".bin"
        file.inputStream().use { store.create(name, "application/octet-stream", it, book.contentHash, book.sizeBytes) }
        return Receipt(book.contentHash, name, book.sizeBytes)
    }
    private suspend fun publish(owner: String, store: SharedStore, db: AppDatabase, receipts: Collection<Receipt>,
                                snapshot: LibrarySnapshot? = null): PublishOutcome {
        val listing = store.list()
        // Separate history from routine catalogue payload. Failure must not prevent
        // publication of originals/notes, but forbids retiring recovery states.
        val historyReady = if (store.namedOriginals) SharedReadingHistory.reconcile(store, db, listing) else true
        val raw = snapshot ?: BackupCodec.fromJson(BackupManager(db, BuildConfig.VERSION_NAME)
            .exportJson(0, includeReadingActivity = !store.namedOriginals))
        val canonical = raw.copy(readingActivity = if (store.namedOriginals) emptyList() else raw.readingActivity, books = raw.books.sortedBy { it.id }, categories = raw.categories.sortedBy { it.id },
            tags = raw.tags.sortedBy { it.id }, collections = raw.collections.sortedBy { it.id },
            bookCategories = raw.bookCategories.sortedWith(compareBy({ it.bookId }, { it.categoryId })),
            bookTags = raw.bookTags.sortedWith(compareBy({ it.bookId }, { it.tagId })),
            collectionBooks = raw.collectionBooks.sortedWith(compareBy({ it.bookId }, { it.collectionId })),
            annotations = raw.annotations.sortedBy { it.id }, versions = raw.versions.sortedBy { it.id },
            positions = raw.positions.sortedBy { it.bookId }, synopses = raw.synopses.sortedBy { it.bookId })
        val json = BackupCodec.toJson(canonical, BuildConfig.VERSION_NAME, 0)
        val known = BackupCodec.fromJson(json).books.map { it.contentHash }.toSet()
        val array = org.json.JSONArray()
        receipts.filter { it.hash in known }.distinct().sortedBy { it.name }.forEach {
            array.put(JSONObject().put("hash", it.hash).put("name", it.name).put("bytes", it.bytes))
        }
        val version = if (store.namedOriginals) 2 else 1
        val bytes = JSONObject().put("version", version).put("snapshot", json)
            .put("originals", array).toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_STATE) throw LegacyCapacityExceeded(bytes.size)
        val hash = SharedDocumentStore.hash(bytes)
        val own = listing.mapNotNull { item ->
            stateName.matchEntire(item.name)?.takeIf { it.groupValues[1] == owner && it.groupValues[2].toLongOrNull() != null }?.let { it to item }
        }.maxByOrNull { it.first.groupValues[2].toLong() }
        if (own != null && own.first.groupValues[3] == hash &&
            runCatching { store.verify(own.second, hash, bytes.size.toLong()) }.getOrDefault(false)) {
            // Sin contenido nuevo que publicar, la retención sigue siendo
            // obligatoria: una compactación anterior pendiente (p. ej. un
            // proveedor que rehusó borrar) debe poder limpiarse en un reintento
            // aunque el estado no cambie.
            if (!historyReady) return PublishOutcome.HISTORY_PENDING
            return try {
                compactManagedStates(store, owner)
                PublishOutcome.COMPACTED
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { PublishOutcome.RETENTION_PENDING }
        }
        val seq = (own?.first?.groupValues?.get(2)?.toLong() ?: 0L) + 1L
        require(seq > 0L)
        val nonce = if (store.namedOriginals) SharedStateRetention.nonce() else UUID.randomUUID().toString()
        store.create("bia-state-" + owner + "-" + seq + "-" + hash + "-" + nonce + ".json",
            "application/json", bytes.inputStream(), hash, bytes.size.toLong())
        // Compactar en CADA publicación correcta, no solo cuando el resto del
        // ciclo esté limpio: sin esto, un error transitorio de originales
        // acumulaba bia-state indefinidamente (cada salida del lector publica
        // uno). La compactación es conservadora por diseño y nunca toca
        // publicaciones de otros dispositivos ni históricas.
        if (!historyReady) return PublishOutcome.HISTORY_PENDING
        return try {
            compactManagedStates(store, owner)
            PublishOutcome.COMPACTED
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { PublishOutcome.RETENTION_PENDING }
    }

    /** Resultado de publicar el estado del dispositivo. */
    internal enum class PublishOutcome { COMPACTED, RETENTION_PENDING, HISTORY_PENDING }
    /** Keep three independently re-read generations from this installation.
     * Never delete legacy publications, peers, originals or uncertain documents.
     * Called only after successful full reconciliation and publication. */
    private fun compactManagedStates(store: SharedStore, owner: String) {
        if (!store.namedOriginals) return
        val own = store.list().mapNotNull { item ->
            val m = stateName.matchEntire(item.name) ?: return@mapNotNull null
            if (m.groupValues[1] != owner) return@mapNotNull null
            val seq = m.groupValues[2].toLongOrNull() ?: return@mapNotNull null
            seq to item
        }
        // Duplicate sequences may indicate a concurrent writer or stale listing.
        if (own.groupBy { it.first }.any { it.value.size != 1 }) return
        val managed = own.filter { SharedStateRetention.parse(it.second.name) != null }
            .sortedByDescending { it.first }
        if (managed.size <= SharedStateRetention.KEEP) return
        if (own.maxOf { it.first } != managed.first().first) return
        for ((_, item) in managed.take(SharedStateRetention.KEEP)) {
            val state = requireNotNull(SharedStateRetention.parse(item.name))
            val bytes = readBounded(store, item)
            require(SharedDocumentStore.hash(bytes) == state.hash) { "Estado de recuperación no verificado." }
            val root = JSONObject(String(bytes, Charsets.UTF_8))
            BackupCodec.fromJson(root.getString("snapshot"))
            receipts(root)
        }
        var pending = false
        for ((_, item) in managed.drop(SharedStateRetention.KEEP).asReversed()) {
            // A single unreadable orphan must not prevent retirement of other
            // verified superseded generations. Preserve that orphan and report it.
            try {
                if (!store.retireManagedState(item, owner)) pending = true
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { pending = true }
        }
        check(!pending) { "No se pudo retirar alguna instantánea técnica antigua." }
    }

    /** Independent post-publication audit. Inventory.resolve already reads and hashes
     * the entire original: do not immediately read those same bytes a second time. */
    internal fun verifyNamedCatalogue(store: SharedStore, books: List<BookEntity>,
                                      onProgress: (String) -> Unit = {}) {
        onProgress("Comprobando el catálogo publicado…")
        val published = inventory(store)
        require(published.errors.isEmpty()) { published.errors.joinToString(" · ") }
        onProgress("Originales verificados: 0/${books.size}")
        for ((index, book) in books.withIndex()) {
            require(published.receipts[book.contentHash].orEmpty().any { receipt ->
                SharedNamedOriginals.validName(receipt.name) && receipt.bytes == book.sizeBytes &&
                    published.resolve(receipt) != null
            }) { "No se ha verificado el original de ${book.title.take(80)}; se conserva la conexión anterior." }
            onProgress("Originales verificados: ${index + 1}/${books.size}")
        }
    }

    /** #193: the monolithic legacy state can no longer hold this library. Old
     * clients keep their last legacy view; current clients continue on paged heads. */
    internal class LegacyCapacityExceeded(val bytes: Int) :
        IllegalArgumentException("Catálogo legado lleno ($bytes bytes); se continúa con el catálogo paginado.")

    internal data class StoreResult(val hashes: Set<String>, val errors: List<String>,
                                    val verifiedNow: Set<String> = emptySet())
    suspend fun sync(context: Context, db: AppDatabase, expectedUri: Uri? = null): Result = withContext(Dispatchers.IO) {
        if (SYNC_DISABLED) {
            if (expectedUri != null) require(uri(context) == expectedUri) { "La ubicación de biblioteca ha cambiado." }
            return@withContext readPcCatalogue(context, db)
        }
        schedulePcImports(context)
        mutex.withLock {
            if (expectedUri != null) require(uri(context) == expectedUri) { "La ubicación de biblioteca ha cambiado." }
            val result = store(context).use { syncStore(it, db, ReadingPositionSafSync.deviceId(context), context.filesDir) }
            if (result.errors.isEmpty()) prefs(context).edit()
                .putLong("last_publication", System.currentTimeMillis()).apply()
            publishStatus(context, result.hashes, result.errors)
            Result(result.hashes.size, result.errors)
        }
    }
    /** Routine named-folder publication is a metadata operation, not an integrity audit.
     * A listed receipt is only a candidate; explicit download, eviction and full
     * sync still verify original bytes. ZIP migration verifies new or unlisted originals. */
    suspend fun syncMetadata(context: Context, db: AppDatabase): Result = withContext(Dispatchers.IO) {
        if (!namedFolderMode(context)) return@withContext sync(context, db)
        mutex.withLock {
            val owner = ReadingPositionSafSync.deviceId(context)
            val result = store(context).use { store ->
                // Legacy state keeps old APKs working while it fits (#193).
                val legacy = try {
                    syncStore(store, db, owner, context.filesDir, verifyOriginals = false)
                } catch (e: LegacyCapacityExceeded) { null }
                val key = "paged_fingerprint:" + uri(context)
                val paged = try {
                    syncPagedStore(context, store, db, owner, context.cacheDir, revision(context),
                        prefs(context).getString(key, null)).also {
                        prefs(context).edit().putString(key, it.fingerprint)
                            .putString("paged_status", if (it.ran) "Catálogo paginado publicado; envíos Windows integrados: ${it.adopted}." else "Catálogo paginado al día.")
                            .apply()
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    prefs(context).edit().putString("paged_status", "Catálogo paginado pendiente: " + (e.message ?: "error")).apply()
                    if (legacy == null) return@use StoreResult(emptySet(), listOf("Catálogo paginado pendiente: " + (e.message ?: "error")))
                    null
                }
                legacy ?: StoreResult(db.backupDao().bookHashes().toSet(), emptyList()).also {
                    check(paged != null)
                }
            }
            val previouslyVerified = hashes(context).intersect(result.hashes) + result.verifiedNow
            val edit = prefs(context).edit().putStringSet("hashes", previouslyVerified)
            if (result.errors.isEmpty()) {
                edit.putStringSet("catalogue_hashes", result.hashes)
                    .putLong("last_publication", System.currentTimeMillis())
                if (previouslyVerified != result.hashes || !healthy(context))
                    edit.putString("status", "Catálogo sincronizado: ${result.hashes.size} originales listados; auditoría de bytes independiente.")
            } else edit.putString("status", "Sincronización parcial: " + result.errors.joinToString(" · ").take(1200))
            edit.apply()
            changes.value += 1
            Result(previouslyVerified.size, result.errors)
        }
    }
    /** Publish only the selected new originals; unrelated listed receipts remain
     * metadata, never a new verification of their bytes. */
    suspend fun publishImports(context: Context, db: AppDatabase, expectedUri: Uri,
                               selected: Set<String>): Result = withContext(Dispatchers.IO) {
        // ADR-010: books added on Android join the library by themselves.
        if (SYNC_DISABLED) return@withContext PcCatalogue.publishLocal(context, db, selected)
        if (!namedFolderMode(context)) return@withContext sync(context, db, expectedUri)
        mutex.withLock {
            require(uri(context) == expectedUri && namedFolderMode(context)) { "La biblioteca ha cambiado." }
            val result = store(context).use {
                syncStore(it, db, ReadingPositionSafSync.deviceId(context), context.filesDir,
                    verifyOriginals = false, requiredHashes = selected)
            }
            val confirmed = result.verifiedNow.intersect(selected)
            val verified = (hashes(context).intersect(result.hashes) - selected) + result.verifiedNow
            val edit = prefs(context).edit().putStringSet("hashes", verified)
            if (result.errors.isEmpty()) {
                edit.putStringSet("catalogue_hashes", result.hashes)
                    .putLong("last_publication", System.currentTimeMillis())
                    .putString("status", "Catálogo sincronizado: ${result.hashes.size} originales listados; nuevos originales comprobados.")
            } else edit.putString("status", "Sincronización parcial: " + result.errors.joinToString(" · ").take(1200))
            edit.apply()
            changes.value += 1
            Result(confirmed.size, result.errors)
        }
    }
    internal suspend fun syncStore(store: SharedStore, db: AppDatabase, owner: String,
                                   filesDir: File? = null, verifyOriginals: Boolean = true,
                                   requiredHashes: Set<String>? = null,
                                   onProgress: (String) -> Unit = {}): StoreResult {
            onProgress("Leyendo e integrando el catálogo compartido…")
            val inv = inventory(store)
            val errors = inv.errors.toMutableList()
            val manager = BackupManager(db, BuildConfig.VERSION_NAME, filesDir)
            for (json in inv.states) {
                try { manager.restoreJson(json, synchronize = true) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { errors.add("Catálogo no integrado: " + (e.message ?: "error")) }
            }
            // The one-time recovery packet is deliberately not a bia-state:
            // merge the current peer catalogue first, then fill metadata gaps.
            val recovered = mutableListOf<SharedDocumentStore.Item>()
            if (store.namedOriginals && errors.isEmpty()) {
                try {
                    for (item in store.catalogRecoveries()) {
                        val packet = SharedCatalogRecovery.read(store, item)
                        SharedCatalogRecovery.apply(db, packet)
                        recovered.add(item)
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { errors.add("Recuperación bibliográfica pendiente: " + (e.message ?: "error")) }
            }
            val known = inv.receipts.toMutableMap()
            val available = if (store.namedOriginals) mutableSetOf<String>() else inv.availableHashes().toMutableSet()
            val verifiedNow = available.toMutableSet()
            val listed = if (store.namedOriginals && !verifyOriginals) inv.listedHashes() else emptySet()
            // Existing candidates come from this inventory only. Creation still uses a
            // fresh listing and identity checks; a final independent audit catches changes.
            val candidates = inv.items.values.flatten()
            val books = db.backupDao().booksAll()
            onProgress("Originales procesados: 0/${books.size} · 0 confirmados")
            for ((index, book) in books.withIndex()) {
                try {
                    val required = requiredHashes?.contains(book.contentHash) == true
                    if (store.namedOriginals) {
                        if (verifyOriginals || required) {
                            if (inv.available(book.contentHash)) {
                                available.add(book.contentHash)
                                verifiedNow.add(book.contentHash)
                            }
                        } else if (book.contentHash in listed) available.add(book.contentHash)
                    }
                    if (book.contentHash in available) continue
                    if (store.namedOriginals && requiredHashes != null && !required) continue
                    if (!store.namedOriginals && !CentralCatalogue.local(book)) continue
                    if (store.namedOriginals && !verifyOriginals && !required && !CentralCatalogue.local(book)) {
                        errors.add(book.title.take(80) + ": original no listado; comprobación pendiente.")
                        continue
                    }
                    // A uniquely named original already registered to a different
                    // hash cannot be a candidate for deduplication of a new hash.
                    // Ambiguous names and unregistered orphan files remain candidates.
                    val excluded = if (store.namedOriginals && !verifyOriginals)
                        known.filterKeys { it != book.contentHash }.values.flatten().map { it.name }.toSet() -
                            known[book.contentHash].orEmpty().map { it.name }.toSet()
                    else emptySet()
                    val existing = if (store.namedOriginals)
                        SharedNamedOriginals.find(store, book, candidates, excluded) else null
                    val receipt = if (existing != null) Receipt(book.contentHash, existing.name, book.sizeBytes)
                        else if (!CentralCatalogue.local(book)) {
                            if (store.namedOriginals) errors.add(book.title.take(80) + ": original no disponible.")
                            continue
                        } else if (store.namedOriginals) upload(store, book, File(book.localPath), excluded)
                        else findVerifiedUnpublishedOriginal(store, inv, book)
                            ?: upload(store, book, File(book.localPath))
                    known[book.contentHash] = (known[book.contentHash].orEmpty() + receipt).distinct()
                    available.add(book.contentHash)
                    verifiedNow.add(book.contentHash)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { errors.add(book.title.take(80) + ": " + (e.message ?: "no se pudo subir")) }
                finally {
                    onProgress("Originales procesados: ${index + 1}/${books.size} · ${available.size} confirmados")
                }
            }
            // A failed upload does not block the other books or reading state.
            onProgress("Publicando el catálogo de ${books.size} libros…")
            val outcome = publish(owner, store, db, known.values.flatten())
            store.commit()
            // La compactación vive dentro de publish(): corre en TODA
            // publicación correcta, también con errores transitorios de
            // originales (antes solo con errors.isEmpty(), y los bia-state
            // se acumulaban con cada salida del lector).
            if (outcome == PublishOutcome.RETENTION_PENDING)
                errors.add("Compactación pendiente: no se pudo retirar alguna instantánea técnica antigua.")
            if (outcome == PublishOutcome.HISTORY_PENDING)
                errors.add("Historial lector pendiente de sincronizar; datos locales y estados de recuperación conservados.")
            // Never retire before the existing publication has succeeded.
            if (errors.isEmpty()) for (item in recovered) {
                try {
                    if (!store.retireCatalogRecovery(item))
                        errors.add("No se pudo retirar el archivo temporal de recuperación.")
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { errors.add("Retirada del archivo temporal de recuperación pendiente.") }
            }
            val activeHashes = db.backupDao().booksAll().map { it.contentHash }.toSet()
            return StoreResult(available.intersect(activeHashes), errors, verifiedNow.intersect(activeHashes))
    }
    data class MigrationResult(val listed: Int, val newlyVerified: Int, val errors: List<String>)
    suspend fun migrateZip(context: Context, db: AppDatabase, zip: Uri,
                           onProgress: (String) -> Unit = {}): MigrationResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            require(namedFolderMode(context) && hasAccess(context)) {
                "Conecta primero la carpeta compartida de la biblioteca."
            }
            store(context).use { store ->
                val stage = File(context.cacheDir, "shared-migrate-" + UUID.randomUUID())
                check(stage.mkdirs())
                try {
                    onProgress("Comprobando la copia ZIP y sus originales…")
                    val content = context.contentResolver.openInputStream(zip)?.use {
                        CompleteBackupArchive.readStaged(it, stage)
                    } ?: throw IOException("No se puede leer el ZIP.")
                    val result = migrateZipStore(store, db, ReadingPositionSafSync.deviceId(context),
                        content, context.filesDir, onProgress)
                    // Do not promote a name/size match to a fresh byte verification.
                    val verified = hashes(context).intersect(result.hashes) + result.verifiedNow
                    val edit = prefs(context).edit().putStringSet("hashes", verified)
                    if (result.errors.isEmpty()) {
                        edit.putStringSet("catalogue_hashes", result.hashes)
                            .putLong("last_publication", System.currentTimeMillis())
                            .putString("status", "Catálogo sincronizado: ${result.hashes.size} originales listados; auditoría de bytes independiente.")
                    } else edit.putString("status", "Sincronización parcial: " + result.errors.joinToString(" · ").take(1200))
                    edit.apply()
                    changes.value += 1
                    // Fichas ya importadas con metadatos genéricos se reparan desde
                    // los originales sin repetir la migración (#155).
                    scheduleCatalogRepair(context)
                    MigrationResult(result.hashes.size, result.verifiedNow.size, result.errors)
                } finally { stage.deleteRecursively() }
            }
        }.also { schedule(context, immediate = true) }
    }

    /** Publish verified originals to the shared folder; never install ZIP
     * originals into filesDir/books. Preserve previously downloaded paths. */
    internal suspend fun migrateZipStore(store: SharedStore, db: AppDatabase, owner: String,
                                        content: CompleteBackupArchive.Contents, filesDir: File? = null,
                                        onProgress: (String) -> Unit = {},
                                        strictExternal: Boolean = false): StoreResult {
        require(store.namedOriginals) { "La restauración necesita una carpeta compartida." }
        if (strictExternal) SharedPcImports.validate(content)
        val inv = inventory(store)
        require(inv.errors.isEmpty()) { inv.errors.joinToString(" · ") }
        val manager = BackupManager(db, BuildConfig.VERSION_NAME, filesDir)
        onProgress("Integrando el catálogo compartido…")
        for (json in inv.states) manager.restoreJson(json, synchronize = true)
        val incoming = BackupCodec.fromJson(content.json)
        // A PC handoff is not an explicit resurrection of a deleted book.
        // Reconcile peer tombstones first and conservatively exclude them.
        val snapshot = if (strictExternal)
            manager.withoutDeletedBooks(incoming, db.backupDao().deletedBooksAll()
                .associate { it.contentHash to Long.MAX_VALUE })
            else incoming
        val known = inv.receipts.toMutableMap()
        val available = inv.listedHashes().toMutableSet()
        val verifiedNow = mutableSetOf<String>()
        val errors = mutableListOf<String>()
        val candidates = inv.items.values.flatten()
        // Fast path only for an unambiguous registered hash/name with exact known size.
        // A ZIP has already been validated locally by CompleteBackupArchive.read.
        // Never confuse catalogue membership with a new audit of remote bytes.
        val nameOwners = known.values.flatten().groupBy { it.name }
        val registered = if (strictExternal) emptySet() else known.filterValues { receipts ->
            receipts.any { receipt ->
                val item = inv.items[receipt.name].orEmpty().singleOrNull()
                item != null && !item.directory && item.size == receipt.bytes &&
                    nameOwners[receipt.name].orEmpty().all { it.hash == receipt.hash }
            }
        }.keys.toSet()
        onProgress("Originales de la copia procesados: 0/${snapshot.books.size}")
        for ((index, book) in snapshot.books.withIndex()) {
            coroutineContext.ensureActive()
            if (book.contentHash !in registered && book.contentHash !in verifiedNow) {
                available.remove(book.contentHash)
                // Repair absent/ambiguous receipts. Exclude uniquely named files
                // already registered to different hashes; verify orphan candidates.
                val excluded = known.filterKeys { it != book.contentHash }.values.flatten().map { it.name }.toSet() -
                    known[book.contentHash].orEmpty().map { it.name }.toSet()
                // #193: exact Windows document with identical known size is
                // listed without downloading; bytes are verified on download.
                val listed = if (!strictExternal || book.fileName in excluded) null
                    else inv.items[book.fileName].orEmpty().singleOrNull()
                        ?.takeIf { SharedPcImports.trustedListing(it, book.fileName, book.sizeBytes) }
                val existing = if (listed != null) null
                    else SharedNamedOriginals.find(store, book, candidates, excluded)
                val receipt = when {
                    listed != null -> Receipt(book.contentHash, listed.name, book.sizeBytes)
                    existing != null -> Receipt(book.contentHash, existing.name, book.sizeBytes)
                    !strictExternal && book.contentHash !in content.missingHashes -> {
                        val file = content.staged.getValue(CompleteBackupArchive.entryName(book.id))
                        upload(store, book, file, excluded)
                    }
                    else -> null
                }
                if (receipt == null) errors.add(book.title.take(80) + ": original no incluido en la copia ni verificado en Drive.")
                else {
                    known[book.contentHash] = (known[book.contentHash].orEmpty() + receipt).distinct()
                    available.add(book.contentHash)
                    if (listed == null) verifiedNow.add(book.contentHash)
                }
            }
            onProgress("Originales de la copia procesados: ${index + 1}/${snapshot.books.size}")
        }
        // A Windows handoff never advertises an absent or unverified original.
        // Abort before restoring its metadata; the immutable handoff remains for retry.
        if (strictExternal) require(errors.isEmpty()) { errors.joinToString(" · ") }
        val eligibleHashes = snapshot.books.map { it.contentHash }.toSet()
        // Issue #155: portadas ya incluidas en la copia se publican durante la
        // migración; nunca se reabren originales remotos solo para una carátula.
        if (content.coverFiles.isNotEmpty()) {
            onProgress("Publicando ${content.coverFiles.size} portadas incluidas en la copia…")
            val listing = store.list()
            for ((hash, file) in content.coverFiles) {
                coroutineContext.ensureActive()
                if (strictExternal && hash !in eligibleHashes) continue
                try {
                    if (SharedCoverArt.read(store, listing, hash) != null) continue
                    val bytes = BookCoverLoader.jpegFromBytes(file.readBytes()) ?: continue
                    SharedCoverArt.publish(store, hash, bytes, listing)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* una portada no bloquea la migración */ }
            }
        }
        // A PC handoff is an addition, not a metadata edit. A peer may have
        // imported and edited the same hash while the PC was offline, or this
        // descriptor may be replayed after its first successful publication.
        // Verify/repair the original receipt above, but never restore PC tags,
        // titles, synopsis or defaults onto a book already in the catalogue.
        val additions = if (strictExternal) {
            val existing = db.backupDao().booksAll().associate { it.contentHash to Long.MAX_VALUE }
            val fresh = manager.withoutDeletedBooks(snapshot, existing)
            val usedTags = fresh.bookTags.map { it.tagId }.toSet()
            fresh.copy(tags = fresh.tags.filter { it.id in usedTags })
        } else snapshot
        // No availableOriginals paths: all ZIP originals remain in Drive.
        if (strictExternal) manager.restoreJson(BackupCodec.toJson(additions, BuildConfig.VERSION_NAME, 0), synchronize = true)
        else manager.restoreArchive(content, synchronize = true)
        onProgress("Publicando y verificando el catálogo compartido…")
        val outcome = publish(owner, store, db, known.values.flatten())
        if (outcome == PublishOutcome.HISTORY_PENDING)
            errors.add("Historial lector pendiente de sincronizar; datos locales conservados.")
        store.commit()
        val published = inventory(store)
        require(published.errors.isEmpty()) { published.errors.joinToString(" · ") }
        val active = db.backupDao().booksAll().map { it.contentHash }.toSet()
        val confirmed = available.intersect(active)
        require(published.listedHashes().containsAll(confirmed)) {
            "El catálogo o los originales aún no aparecen en la carpeta. Conserva el ZIP y reintenta."
        }
        return StoreResult(confirmed, errors, verifiedNow.intersect(active))
    }
    /**
     * Process at most one Windows handoff per background execution. No new
     * originals are uploaded here: all bytes must already exist and verify.
     * Rotating the cursor prevents a delayed/corrupt package starving others.
     */
    /** Status survives routine catalogue refreshes; never claim an empty catalogue is imported. */
    internal fun pcImportStatusText(context: Context): String =
        if (namedFolderMode(context)) prefs(context)
            .getString("pc_import_status:" + uri(context), "").orEmpty() else ""

    internal fun pcImportStatus(context: Context, message: String) {
        val tree = uri(context) ?: return
        prefs(context).edit().putString("pc_import_status:" + tree, "Importación Windows: " + message).apply()
        changes.value += 1
    }

    internal fun pcImportContinuation(pending: Boolean, progressed: Boolean): CatalogRepairOutcome =
        if (!pending) CatalogRepairOutcome.DONE
        else if (progressed) CatalogRepairOutcome.CONTINUE else CatalogRepairOutcome.RETRY

    internal suspend fun consumePcImports(context: Context, db: AppDatabase): CatalogRepairOutcome = withContext(Dispatchers.IO) {
        if (!namedFolderMode(context)) return@withContext CatalogRepairOutcome.DONE
        if (!hasAccess(context)) {
            pcImportStatus(context, "Falta permiso persistente de lectura y escritura.")
            return@withContext CatalogRepairOutcome.DONE
        }
        mutex.withLock {
            if (!namedFolderMode(context) || !hasAccess(context)) return@withLock CatalogRepairOutcome.DONE
            val tree = uri(context) ?: return@withLock CatalogRepairOutcome.DONE
            store(context).use { source ->
                val allPackages = source.pcImports().sortedBy { it.name }
                val owner = ReadingPositionSafSync.deviceId(context)
                val seenKey = "pc_import_adopted:" + tree.toString()
                val savedSeen = prefs(context).getStringSet(seenKey, emptySet()).orEmpty().toSet()
                val seen = savedSeen.intersect(allPackages.map { it.name }.toSet()).toMutableSet()
                fun saveSeen() {
                    check(prefs(context).edit().putStringSet(seenKey, seen.toSet()).commit()) {
                        "No se pudo guardar la incorporación del envío."
                    }
                }
                if (savedSeen != seen) saveSeen()
                val packages = allPackages.filterNot { it.name in seen }
                val queuedKey = "pc_import_queued:" + tree.toString()
                val saved = prefs(context).getStringSet(queuedKey, emptySet()).orEmpty().toSet()
                val queued = saved.intersect(allPackages.map { it.name }.toSet()).toMutableSet()
                fun saveQueued() {
                    check(prefs(context).edit().putStringSet(queuedKey, queued.toSet()).commit()) {
                        "No se pudo guardar el estado de catalogación del envío."
                    }
                }
                if (saved != queued) saveQueued()
                if (packages.isEmpty()) {
                    pcImportStatus(context, "Sin envíos Windows pendientes visibles.")
                    return@withLock CatalogRepairOutcome.DONE
                }
                val cursorKey = "pc_import_cursor:" + tree.toString()
                val cursor = prefs(context).getString(cursorKey, "").orEmpty()
                val item = packages.firstOrNull { it.name > cursor } ?: packages.first()
                prefs(context).edit().putString(cursorKey, item.name).apply()
                pcImportStatus(context, "Procesando un envío; ${packages.size} pendientes visibles.")
                val stage = File(context.cacheDir, "pc-import-" + UUID.randomUUID())
                check(stage.mkdirs())
                try {
                    val content = SharedPcImports.read(source, item, stage)
                    val incoming = BackupCodec.fromJson(content.json).books.map { it.contentHash }.toSet()
                    val result = migrateZipStore(source, db, owner,
                        content, context.filesDir, strictExternal = true)
                    require(uri(context) == tree) { "La biblioteca ha cambiado." }
                    require(result.errors.isEmpty()) { result.errors.joinToString(" · ") }
                    val verified = hashes(context).intersect(result.hashes) + result.verifiedNow
                    prefs(context).edit().putStringSet("hashes", verified)
                        .putStringSet("catalogue_hashes", result.hashes)
                        .putLong("last_publication", System.currentTimeMillis())
                        .putString("status", "Catálogo sincronizado: ${result.hashes.size} originales listados; importación Windows integrada.")
                        .apply()
                    rememberCovers(tree, source.list())
                    changes.value += 1
                    // Any connected Android can adopt the books. Only the
                    // immutable recipient may enqueue and retire this request.
                    // An offline recipient must not block other devices from
                    // seeing the verified books or repeatedly run their worker.
                    if (!SharedPcImports.mayRetire(content, owner)) {
                        seen.add(item.name)
                        saveSeen()
                        scheduleCatalogRepair(context)
                        return@withLock pcImportContinuation(source.pcImports().any { it.name !in seen }, true)
                    }
                    val retired = SharedPcImports.finish(item.name in queued, enqueue = {
                        if (SharedPcImports.shouldEnqueue(content, owner) &&
                            com.javierrb35.bibliotecaia.catalog.AutoCatalogSettings.newBooksEnabled(context)) {
                            val classify = SharedPcImports.classificationHashes(content)
                            val ids = db.backupDao().booksAll().filter { book ->
                                if (book.contentHash !in classify) false else {
                                    val row = db.classificationDao().byBook(book.id)
                                    row == null || row.status ==
                                        com.javierrb35.bibliotecaia.data.BookClassificationEntity.STATUS_PENDING
                                }
                            }.map { it.id }
                            if (ids.isNotEmpty()) {
                                com.javierrb35.bibliotecaia.catalog.AutoCatalogQueue.enqueue(context, all = false, ids = ids)
                            }
                        }
                    }, markQueued = {
                        queued.add(item.name)
                        saveQueued()
                    }, retire = { source.retirePcImport(item) })
                    if (retired) {
                        queued.remove(item.name)
                        saveQueued()
                    }
                    scheduleCatalogRepair(context)
                    val pending = source.pcImports().any { it.name !in seen }
                    pcImportStatus(context, "${result.hashes.size} libros listados; " +
                        if (retired) "envío incorporado." else "envío incorporado; retirada pendiente.")
                    pcImportContinuation(pending, retired)
                } catch (e: CancellationException) { throw e }
                catch (e: LegacyCapacityExceeded) {
                    // #193: the paged cycle (syncMetadata) adopts and retires the
                    // remaining requests in one reconciliation; do not spin here.
                    pcImportStatus(context, "Envíos pendientes; se integran con el catálogo paginado.")
                    schedule(context, immediate = true)
                    CatalogRepairOutcome.DONE
                }
                catch (e: Exception) {
                    pcImportStatus(context, "Envío pendiente: " + (e.message ?: e.javaClass.simpleName).take(1000))
                    CatalogRepairOutcome.RETRY
                } finally { stage.deleteRecursively() }
            }
        }
    }

    private fun verifiedCopy(store: SharedStore, inv: Inventory, book: BookEntity, target: File) {
        for (receipt in inv.receipts[book.contentHash].orEmpty()) {
            if (receipt.bytes != book.sizeBytes) continue
            for (item in inv.items[receipt.name].orEmpty()) {
                if (item.directory || (item.size >= 0 && item.size != receipt.bytes)) continue
                try {
                    // extract independently checks SHA-256 and length while copying.
                    // Do not open the entire remote original a second time to resolve it.
                    store.extract(item, target, book.contentHash, book.sizeBytes)
                    return
                } catch (e: CancellationException) { target.delete(); throw e }
                catch (e: InterruptedException) { target.delete(); throw e }
                catch (_: Exception) { target.delete() }
            }
        }
        throw IOException("No se encuentra un original central íntegro de " + book.title.take(80))
    }
    internal data class DownloadResult(val completed: Int, val failures: List<String>)

    suspend fun download(context: Context, db: AppDatabase, hash: String,
                         onPhase: suspend (String) -> Unit = {}) {
        val result = downloadBatch(context, db, listOf(hash), expectedUri = uri(context), onPhase = onPhase)
        require(result.completed == 1) { result.failures.firstOrNull() ?: "No se ha confirmado la descarga." }
    }

    /**
     * Recuperación bajo demanda para lectura: mismo inventario reciente y misma
     * fusión de metadatos (posiciones, notas, categorías…) que la descarga, y
     * mismo original verificado SHA-256, pero materializado en la caché temporal
     * sin vincular ninguna ruta permanente ni tocar Room. La identidad del
     * libro no cambia; sólo cambia dónde residen físicamente sus bytes.
     */
    internal suspend fun fetchTemp(context: Context, db: AppDatabase, book: BookEntity,
                                   onPhase: suspend (String) -> Unit = {}) =
        withContext(Dispatchers.IO) {
            if (SYNC_DISABLED) {
                PcCatalogue.fetchTemp(context.applicationContext, book, onPhase)
                return@withContext
            }
            val waitingAt = android.os.SystemClock.elapsedRealtime()
            onPhase("Esperando el acceso a la biblioteca…")
            mutex.withLock {
                android.util.Log.d("BiaDownload", "temp_lock_ms=" +
                    (android.os.SystemClock.elapsedRealtime() - waitingAt))
                store(context).use { source ->
                    fetchTempStore(source, context, db, book, onPhase)
                }
            }
        }

    /** Producción pura sobre un almacén inyectado: sin bloqueos ni preferencias. */
    internal suspend fun fetchTempStore(store: SharedStore, context: Context, db: AppDatabase,
                                        book: BookEntity, onPhase: suspend (String) -> Unit = {}) {
        val selectedHash = book.contentHash
            .takeIf { store.namedOriginals && db.bookDao().findByHash(it) != null }
        onPhase("Localizando el original en la biblioteca…")
        val inv = runInterruptible { inventory(store, selectedHash) }
        onPhase("Actualizando los datos de lectura…")
        val manager = BackupManager(db, BuildConfig.VERSION_NAME, context.filesDir)
        for (json in inv.states) {
            try { manager.restoreJson(json, synchronize = true) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Isolate invalid peer metadata. */ }
        }
        onPhase("Recuperando y verificando el original…")
        runInterruptible {
            TempReadingCache.publish(context.cacheDir, book.contentHash, book.sizeBytes) { part ->
                verifiedCopy(store, inv, book, part)
            }
        }
    }

    internal suspend fun downloadBatch(context: Context, db: AppDatabase, hashes: List<String>,
                                      expectedUri: Uri? = null,
                                      onPhase: suspend (String) -> Unit = {},
                                      onProgress: suspend (Int, Int, String) -> Unit = { _, _, _ -> }): DownloadResult =
        withContext(Dispatchers.IO) {
            if (SYNC_DISABLED) {
                require(expectedUri == null || uri(context) == expectedUri) { "La biblioteca ha cambiado." }
                return@withContext PcCatalogue.downloadBatch(context.applicationContext, db, hashes, onPhase, onProgress)
            }
            val waitingAt = android.os.SystemClock.elapsedRealtime()
            onPhase("Esperando el acceso a la biblioteca…")
            mutex.withLock {
                android.util.Log.d("BiaDownload", "library_lock_ms=" +
                    (android.os.SystemClock.elapsedRealtime() - waitingAt))
                require(expectedUri == null || uri(context) == expectedUri) { "La biblioteca ha cambiado." }
                val result = store(context).use {
                    downloadBatchStore(it, db, hashes, context.filesDir, context.cacheDir,
                        onPhase = onPhase, onProgress = onProgress)
                }
                changes.value += 1
                result
            }.also {
                // A selected download may defer unrelated catalogue metadata.
                // Keep the durable, coalescing normal synchronization mechanism.
                if (namedFolderMode(context) && hashes.distinct().size == 1) schedule(context)
                else {
                    scheduleCovers(context)
                    scheduleCatalogRepair(context)
                }
            }
        }

    /** Fresh inventory, targeted metadata for one known book, one verified
     * read per missing local original. Never persist an unverified or partial file. */
    internal suspend fun downloadBatchStore(store: SharedStore, db: AppDatabase, hashes: List<String>,
                                           filesDir: File, cacheDir: File,
                                           onPhase: suspend (String) -> Unit = {},
                                           onProgress: suspend (Int, Int, String) -> Unit = { _, _, _ -> }): DownloadResult {
        val unique = hashes.distinct()
        val selectedHash = unique.singleOrNull()?.takeIf {
            store.namedOriginals && db.bookDao().findByHash(it) != null
        }
        onPhase("Localizando el original en la biblioteca…")
        val inventoryAt = android.os.SystemClock.elapsedRealtime()
        val inv = runInterruptible { inventory(store, selectedHash) }
        android.util.Log.d("BiaDownload", "inventory_ms=" +
            (android.os.SystemClock.elapsedRealtime() - inventoryAt))
        onPhase("Actualizando los datos de lectura…")
        val mergeAt = android.os.SystemClock.elapsedRealtime()
        val manager = BackupManager(db, BuildConfig.VERSION_NAME, filesDir)
        for (json in inv.states) {
            try { manager.restoreJson(json, synchronize = true) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Isolate invalid peer metadata. */ }
        }
        android.util.Log.d("BiaDownload", "merge_ms=" +
            (android.os.SystemClock.elapsedRealtime() - mergeAt))
        var completed = 0
        val failures = mutableListOf<String>()
        for ((index, hash) in unique.withIndex()) {
            coroutineContext.ensureActive()
            val book = db.bookDao().findByHash(hash)
            val title = book?.title ?: "Libro no encontrado"
            onProgress(index, unique.size, title)
            try {
                requireNotNull(book) { "Libro no encontrado." }
                require(book.format != BookFormat.PDF) { "PDF histórico; no se descarga desde el lector." }
                if (!CentralCatalogue.local(book) ||
                    OriginalLinker(filesDir).sha256Hex(File(book.localPath)) != hash) {
                    val cached = TempReadingCache.cached(cacheDir, book)
                    if (cached != null) {
                        // Reutiliza la copia temporal ya verificada: sin transferencia.
                        onPhase("Aprovechando la copia temporal verificada…")
                        withContext(kotlinx.coroutines.NonCancellable) {
                            val current = db.bookDao().findByHash(hash)
                                ?: error("El libro ya no pertenece a la biblioteca.")
                            val linked = OriginalLinker(filesDir).link(cached, listOf(current))
                                ?: error("No se puede colocar el original en el dispositivo.")
                            check(db.bookDao().setLocalPath(linked.id, linked.contentHash, linked.localPath) == 1) { "El libro ya no pertenece a la biblioteca." }
                        }
                        TempReadingCache.retire(cacheDir, setOf(hash))
                    } else {
                        val file = File.createTempFile("shared-download-", ".tmp", cacheDir)
                        try {
                            onPhase("Descargando y verificando el original…")
                            val copyAt = android.os.SystemClock.elapsedRealtime()
                            runInterruptible { verifiedCopy(store, inv, book, file) }
                            android.util.Log.d("BiaDownload", "verified_copy_ms=" +
                                (android.os.SystemClock.elapsedRealtime() - copyAt))
                            coroutineContext.ensureActive()
                            onPhase("Guardando el libro en el dispositivo…")
                            val commitAt = android.os.SystemClock.elapsedRealtime()
                            // This local copy/Room update is an atomic, verified per-book operation.
                            // Finish its short commit if cancellation arrives after the remote read.
                            withContext(kotlinx.coroutines.NonCancellable) {
                                val current = db.bookDao().findByHash(hash)
                                    ?: error("El libro ya no pertenece a la biblioteca.")
                                val linked = OriginalLinker(filesDir).link(file, listOf(current))
                                    ?: error("No se puede colocar el original en el dispositivo.")
                                check(db.bookDao().setLocalPath(linked.id, linked.contentHash, linked.localPath) == 1) { "El libro ya no pertenece a la biblioteca." }
                            }
                            android.util.Log.d("BiaDownload", "local_commit_ms=" +
                                (android.os.SystemClock.elapsedRealtime() - commitAt))
                        } finally { file.delete() }
                    }
                }
                completed++
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { failures.add(title.take(80) + ": " + (e.message ?: "No se pudo descargar.")) }
            onProgress(index + 1, unique.size, "")
        }
        return DownloadResult(completed, failures)
    }
    internal class StaleDeletionSelection(message: String) : IllegalStateException(message)

    /**
     * Explicit deletion in the single named library. A durable request supplies
     * the original identity even after the Room row has disappeared. Publish and
     * independently re-read the tombstone BEFORE removing any original bytes.
     * A failed physical cleanup remains pending and can be retried by the worker.
     */
    internal suspend fun deletePermanent(context: Context, db: AppDatabase, expectedUri: Uri,
                                         selected: BookEntity, started: () -> Unit) =
        withContext(Dispatchers.IO) {
            if (SYNC_DISABLED) {
                // ADR-010: delete on THIS device only. The original stays in the
                // library; the local tombstone keeps the catalogue from re-adding it.
                started()
                val removed = BookDeletion.remove(db, selected.id)
                if (removed != null && removed.localPath.isNotBlank())
                    com.javierrb35.bibliotecaia.importer.LocalBookCopyRemover.delete(context.filesDir, removed)
                changes.value += 1
                return@withContext
            }
            mutex.withLock {
                require(namedFolderMode(context) && uri(context) == expectedUri) { "La biblioteca ha cambiado." }
                store(context).use {
                    deletePermanentStore(it, db, ReadingPositionSafSync.deviceId(context),
                        context.filesDir, selected, started)
                }
                prefs(context).edit().putStringSet("hashes", hashes(context) - selected.contentHash)
                    .putStringSet("catalogue_hashes", catalogueHashes(context) - selected.contentHash).apply()
                changes.value += 1
            }
        }

    internal suspend fun deletePermanentStore(store: SharedStore, db: AppDatabase, owner: String,
                                              filesDir: File, selected: BookEntity,
                                              started: () -> Unit = {}) {
        require(store.namedOriginals && selected.contentHash.matches(Regex("[a-f0-9]{64}")))
        val hash = selected.contentHash
        val manager = BackupManager(db, BuildConfig.VERSION_NAME, filesDir)
        val before = inventory(store)
        require(before.errors.isEmpty()) { "No se ha podido comprobar el catálogo compartido." }
        // Resolve peer tombstones and edits before deciding which generation is
        // being deleted. Do not allow a queued request to remove a reimport.
        for (json in before.states) manager.restoreJson(json, synchronize = true)
        val localDeletion = db.backupDao().deletedBook(hash)
        val current = db.bookDao().findByHash(hash)
        if (current != null && current.addedAt != selected.addedAt)
            throw StaleDeletionSelection("El libro se ha vuelto a importar o ha cambiado. Vuelve a seleccionarlo.")
        if (current == null && (localDeletion?.deletedAt ?: Long.MIN_VALUE) < selected.addedAt)
            throw StaleDeletionSelection("El libro seleccionado ya no existe.")
        fun snapshots(inv: Inventory) = inv.states.map(BackupCodec::fromJson)
        fun newestDeletion(states: List<LibrarySnapshot>) =
            states.flatMap { it.deletedBooks }.filter { it.contentHash == hash }.maxOfOrNull { it.deletedAt }
        fun rejectNewer(states: List<LibrarySnapshot>) {
            val tombstone = newestDeletion(states) ?: Long.MIN_VALUE
            if (states.any { state -> state.books.any {
                it.contentHash == hash && it.addedAt > maxOf(selected.addedAt, tombstone)
            } }) throw StaleDeletionSelection("Hay una importación posterior en otro dispositivo.")
        }
        rejectNewer(snapshots(before))

        // Only exact byte identity authorizes a deletion. Check named candidates
        // of the selected format and length, including duplicate names; legacy
        // hash objects can only match their own hash prefix. Never delete metadata.
        fun candidates(items: Collection<SharedDocumentStore.Item>): List<SharedDocumentStore.Item> =
            items.filter { item ->
                !item.directory && (item.size < 0 || item.size == selected.sizeBytes) &&
                    ((SharedNamedOriginals.validName(item.name) &&
                        item.name.substringAfterLast('.').equals(selected.format.name, ignoreCase = true)) ||
                        objectName.matchEntire(item.name)?.groupValues?.get(1) == hash)
            }.distinctBy { it.uri }.filter {
                try { store.verify(it, hash, selected.sizeBytes) }
                catch (_: DocumentTooLargeException) { false }
            }
        val originals = candidates(before.items.values.flatten())
        require(originals.all(store::canDeleteOriginal)) {
            "El proveedor no permite eliminar los originales seleccionados. No se ha solicitado la baja."
        }

        // Mark the irreversible phase durably, before the first remote write.
        started()
        // Bound the tombstone to the selected generation, not the retry clock.
        // A later explicit reimport must survive even if it races publication.
        val deletedAt = maxOf(selected.addedAt, localDeletion?.deletedAt ?: 0L)
        val tombstone = DeletedBookEntity(hash, deletedAt)
        val raw = BackupCodec.fromJson(manager.exportJson(0, includeReadingActivity = false))
        val snapshot = manager.withoutDeletedBooks(raw.copy(
            deletedBooks = raw.deletedBooks.filterNot { it.contentHash == hash } + tombstone),
            mapOf(hash to deletedAt))
        publish(owner, store, db, before.receipts.values.flatten(), snapshot)
        store.commit()
        val confirmed = inventory(store)
        require(confirmed.errors.isEmpty()) { "La baja aún no se ha podido releer." }
        val confirmedStates = snapshots(confirmed)
        require((newestDeletion(confirmedStates) ?: Long.MIN_VALUE) >= deletedAt) {
            "La baja todavía no aparece en el catálogo compartido."
        }
        rejectNewer(confirmedStates)

        // Remove metadata only after remote acknowledgement. The private copy
        // is guarded by both its app-owned path and its SHA-256. On retry the
        // captured path remains available even if the Room row is gone.
        val removed = db.withTransaction {
            val now = db.bookDao().findByHash(hash)
            if (now != null && now.addedAt != selected.addedAt)
                throw StaleDeletionSelection("El libro ha cambiado durante la eliminación.")
            BookDeletion.apply(db, tombstone)
        }
        for (book in listOfNotNull(removed, selected).distinctBy { it.localPath }) {
            val file = File(book.localPath)
            if (book.localPath.isNotBlank() && file.isFile) {
                require(OriginalLinker(filesDir).sha256Hex(file) == hash) {
                    "La copia local ha cambiado; no se eliminará."
                }
                LocalBookCopyRemover.delete(filesDir, book)
            }
        }
        // Re-read candidates after tombstone publication, and verify identity
        // again inside the provider-specific deletion method before each delete.
        for (item in candidates(confirmed.items.values.flatten())) {
            require(store.deleteVerifiedOriginal(item, hash, selected.sizeBytes)) {
                "La baja está publicada, pero queda un original pendiente de retirar de Drive."
            }
        }
        require(candidates(store.list()).isEmpty()) { "Todavía quedan originales pendientes de retirar." }
    }

    suspend fun deleteEverywhere(context: Context, db: AppDatabase, id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val removed = com.javierrb35.bibliotecaia.data.BookDeletion.remove(db, id) ?: return@withLock
            // The logical deletion is committed before cleanup; stale remote copies cannot resurrect it.
            if (CentralCatalogue.local(removed)) runCatching { LocalBookCopyRemover.delete(context.filesDir, removed) }
            prefs(context).edit().putStringSet("hashes", hashes(context) - removed.contentHash)
                .putStringSet("catalogue_hashes", catalogueHashes(context) - removed.contentHash).apply()
            changes.value += 1
        }
        schedule(context, immediate = true)
    }

    suspend fun evict(context: Context, db: AppDatabase, id: String) {
        if (namedFolderMode(context)) {
            val book = db.bookDao().findById(id) ?: error("Libro no encontrado.")
            evictSelection(context, db, requireNotNull(uri(context)), listOf(book))
            return
        }
        val result = sync(context, db)
        require(result.errors.isEmpty()) { "Sincronización incompleta; no se retirará el original." }
        withContext(Dispatchers.IO) {
            mutex.withLock {
                store(context).use { store ->
                val inv = inventory(store)
                val book = db.bookDao().findById(id) ?: error("Libro no encontrado.")
                require(inv.receipts[book.contentHash].orEmpty().any { receipt ->
                    val item = inv.resolve(receipt)
                    item != null && receipt.bytes == book.sizeBytes &&
                        runCatching { store.verify(item, book.contentHash, book.sizeBytes) }.getOrDefault(false)
                }) { "No se pudo comprobar el original central. Se conserva el archivo local." }
                publishLocalCover(store, book)
                LocalBookCopyRemover.delete(context.filesDir, book)
                check(db.bookDao().clearLocalPath(id, book.localPath) == 1)
                }
            }
        }
    }
    /** Local removal is independent of routine catalogue publication. Verify
     * only selected originals; publish a missing selected original if necessary. */
    internal suspend fun evictSelection(context: Context, db: AppDatabase, expectedUri: Uri,
                                        books: List<BookEntity>,
                                        onProgress: suspend (Int, Int) -> Unit = { _, _ -> },
                                        onVerification: suspend (Int, Int) -> Unit = { _, _ -> },
                                        cancelled: () -> Boolean = { false }): Int {
        require(books.isNotEmpty() && namedFolderMode(context))
        if (cancelled()) return 0
        return withContext(Dispatchers.IO) {
            mutex.withLock {
                require(uri(context) == expectedUri && namedFolderMode(context)) { "La ubicación de biblioteca ha cambiado." }
                val removed = store(context).use {
                    evictVerifiedBatch(it, db, context.filesDir, books,
                        repairOwner = ReadingPositionSafSync.deviceId(context),
                        onProgress = onProgress, onVerification = onVerification, cancelled = cancelled)
                }
                changes.value += 1
                removed
            }
        }.also {
            // Room retains notes, positions and catalogue; publish them separately.
            // A pending metadata/retention operation is not a failure of local eviction.
            schedule(context, immediate = true)
        }
    }
    /** Caller has just published the shared catalogue. Validate every remote
     * original again before removing any of this batch's temporary local files.
     * A separate backup is optional and is never a publication prerequisite.
     * Never touch a pre-existing downloaded copy (the importer rejects duplicates). */
    suspend fun evictVerifiedImports(context: Context, db: AppDatabase, expectedUri: Uri,
                                     books: List<BookEntity>) = withContext(Dispatchers.IO) {
        // ADR-010: the device keeps its copy of a book it has just added to read it.
        if (SYNC_DISABLED) return@withContext
        mutex.withLock {
            require(uri(context) == expectedUri) { "La ubicación de biblioteca ha cambiado." }
            store(context).use { store -> evictVerifiedBatch(store, db, context.filesDir, books) }
            changes.value += 1
        }.also { scheduleCovers(context) }
    }

    internal suspend fun evictVerifiedBatch(store: SharedStore, db: AppDatabase, filesDir: File,
                                            books: List<BookEntity>,
                                            repairOwner: String? = null,
                                            onProgress: suspend (Int, Int) -> Unit = { _, _ -> },
                                            onVerification: suspend (Int, Int) -> Unit = { _, _ -> },
                                            cancelled: () -> Boolean = { false }): Int {
        if (cancelled()) return 0
        require(repairOwner == null || store.namedOriginals)
        onVerification(0, books.size)
        var inv = inventory(store)
        // Import staging and legacy callers keep their strict preconditions.
        // For explicit local removal, an unrelated inventory warning is not
        // evidence that the exact selected original is unsafe to recover.
        if (repairOwner == null)
            require(inv.errors.isEmpty()) { "No se ha podido verificar la biblioteca." }
        suspend fun current(imported: BookEntity): BookEntity {
            val book = db.bookDao().findById(imported.id) ?: error("No se encuentra el libro seleccionado.")
            require(book.localPath == imported.localPath && book.contentHash == imported.contentHash &&
                book.sizeBytes == imported.sizeBytes && CentralCatalogue.local(book)) { "El original local ha cambiado." }
            return book
        }
        fun verified(book: BookEntity): Boolean =
            inv.receipts[book.contentHash].orEmpty().any { receipt ->
                receipt.bytes == book.sizeBytes && inv.resolve(receipt) != null
            }
        var latest = books.map { imported ->
            if (cancelled()) return 0
            current(imported)
        }
        val missing = mutableListOf<BookEntity>()
        for ((index, book) in latest.withIndex()) {
            if (cancelled()) return 0
            if (!verified(book)) missing.add(book)
            if ((index + 1) % 8 == 0 || index == latest.lastIndex)
                onVerification(index + 1, latest.size)
        }
        if (missing.isNotEmpty() && repairOwner != null) {
            // An incomplete inventory cannot establish safe deduplication for a
            // new publication. Keep every local copy in that case.
            require(inv.errors.isEmpty()) { "No se puede guardar el original seleccionado: catálogo compartido incompleto." }
            if (cancelled()) return 0
            syncStore(store, db, repairOwner, filesDir, verifyOriginals = false,
                requiredHashes = missing.map { it.contentHash }.toSet())
            if (cancelled()) return 0
            // Independent read-back after repair. Ignore unrelated retention
            // warnings but require fresh exact proof for every selected book.
            inv = inventory(store)
            latest = books.map { imported ->
                if (cancelled()) return 0
                current(imported)
            }
            onVerification(0, latest.size)
            for ((index, book) in latest.withIndex()) {
                if (cancelled()) return 0
                require(verified(book)) { "No se pudo comprobar el original central de " + book.title }
                if ((index + 1) % 8 == 0 || index == latest.lastIndex)
                    onVerification(index + 1, latest.size)
            }
        } else {
            require(missing.isEmpty()) { "No se pudo comprobar el original central de " + missing.first().title }
        }
        var removed = 0
        for (book in latest) {
            if (cancelled()) break
            // The verified remote original remains available to the independent
            // thumbnail worker; do not delay safe local removal on cover I/O.
            withContext(kotlinx.coroutines.NonCancellable) {
                LocalBookCopyRemover.delete(filesDir, book)
                check(db.bookDao().clearLocalPath(book.id, book.localPath) == 1)
            }
            removed++
            onProgress(removed, latest.size)
        }
        return removed
    }

    /** Independent portable ZIP export can recover non-downloaded originals
     * from the shared folder without changing the local download state. */
    internal fun stageFromStore(store: SharedStore, book: BookEntity, file: File) =
        verifiedCopy(store, inventory(store), book, file)

    suspend fun stageOriginal(context: Context, book: BookEntity, file: File) = withContext(Dispatchers.IO) {
        mutex.withLock {
            store(context).use { store -> verifiedCopy(store, inventory(store), book, file) }
        }
    }
    suspend fun stageOriginals(context: Context, books: List<BookEntity>, directory: File,
                               skipUnavailable: Boolean = false): Map<String, File> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                store(context).use { store ->
                    val inv = inventory(store)
                    books.mapNotNull { book ->
                        // A provider failure is not proof of absence. Only skip a book
                        // when inventory was read without errors and no receipt exists.
                        if (skipUnavailable && inv.receipts[book.contentHash].isNullOrEmpty() && inv.errors.isEmpty()) return@mapNotNull null
                        val target = File.createTempFile("central-original-", ".bin", directory)
                        verifiedCopy(store, inv, book, target)
                        book.contentHash to target
                    }.toMap()
                }
            }
        }
    internal suspend fun pullStore(store: SharedStore, db: AppDatabase, filesDir: File? = null): StoreResult =
        readCatalogueStore(store, db, filesDir, verifyOriginals = true)

    internal suspend fun readCatalogueStore(store: SharedStore, db: AppDatabase,
                                           filesDir: File? = null, verifyOriginals: Boolean = false): StoreResult {
        val inv = inventory(store)
        val errors = inv.errors.toMutableList()
        val manager = BackupManager(db, BuildConfig.VERSION_NAME, filesDir)
        for (json in inv.states) {
            try { manager.restoreJson(json, synchronize = true) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { errors.add(e.message ?: "Catálogo incompatible.") }
        }
        val activeHashes = db.backupDao().booksAll().map { it.contentHash }.toSet()
        val found = if (verifyOriginals) inv.availableHashes() else inv.listedHashes()
        return StoreResult(found.intersect(activeHashes), errors)
    }

    /** Merge metadata without opening original streams or updating verified hashes. */
    /** ADR-010: reading the Windows catalogue replaces every sync/refresh; nothing is written. */
    private suspend fun readPcCatalogue(context: Context, db: AppDatabase): Result = try {
        Result(PcCatalogue.refresh(context.applicationContext, db).books, emptyList())
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (e: Exception) { Result(0, listOf(e.message ?: "No se pudo leer el catálogo de Windows.")) }

    suspend fun refreshCatalogue(context: Context, db: AppDatabase): Result = withContext(Dispatchers.IO) {
        if (SYNC_DISABLED) return@withContext readPcCatalogue(context, db)
        // A foreground catalogue refresh must also wake the independent PC importer.
        schedulePcImports(context)
        mutex.withLock {
            val tree = uri(context) ?: error("Conecta una biblioteca central.")
            val result = store(context).use { source ->
                val result = readCatalogueStore(source, db, context.filesDir)
                if (source.namedOriginals && result.errors.isEmpty()) rememberCovers(tree, source.list())
                result
            }
            if (result.errors.isEmpty()) {
                prefs(context).edit().putStringSet("catalogue_hashes", result.hashes).apply()
                changes.value += 1
            }
            Result(result.hashes.size, result.errors)
        }
    }

    private fun publishLocalCover(store: SharedStore, book: BookEntity) {
        if (!store.namedOriginals || book.format == BookFormat.PDF || !CentralCatalogue.local(book)) return
        try {
            val listing = store.list()
            if (SharedCoverArt.read(store, listing, book.contentHash) != null) return
            val file = File(book.localPath)
            if (file.length() != book.sizeBytes ||
                OriginalLinker(file.parentFile ?: File(".")).sha256Hex(file) != book.contentHash) return
            val bitmap = BookCoverLoader.extract(book.format, file) ?: return
            val bytes = try { BookCoverLoader.jpeg(bitmap) } finally { bitmap.recycle() }
            if (bytes != null) SharedCoverArt.publish(store, book.contentHash, bytes, listing)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* Derived covers must not block verified originals. */ }
    }

    /** Progressive historical backfill outside the UI. Never download a book
     * merely because a grid cell is visible. Keep batches bounded. */
    internal suspend fun maintainCovers(context: Context, db: AppDatabase): CatalogRepairOutcome = withContext(Dispatchers.IO) {
        if (!namedFolderMode(context)) return@withContext CatalogRepairOutcome.DONE
        val tree = uri(context) ?: return@withContext CatalogRepairOutcome.DONE
        try {
            folderStore(context, tree, named = true).use { source ->
                val inv = inventory(source)
                if (inv.errors.isNotEmpty()) return@withContext CatalogRepairOutcome.RETRY
                val listed = inv.listedHashes()
                val already = inv.items.keys.mapNotNull(SharedCoverArt::bookHash).toHashSet()
                val absence = context.getSharedPreferences("cover_absence_v2", Context.MODE_PRIVATE)
                val retry = context.getSharedPreferences("cover_retry_v2", Context.MODE_PRIVATE)
                val books = db.backupDao().booksAll().filter {
                    it.format != BookFormat.PDF && it.contentHash !in already &&
                        System.currentTimeMillis() >= retry.getLong(it.contentHash, 0) &&
                        (CentralCatalogue.local(it) || it.contentHash in listed) &&
                        System.currentTimeMillis() - absence.getLong(it.contentHash, 0) > 7L * 24 * 60 * 60 * 1000
                }.sortedByDescending(CentralCatalogue::local)
                val deadline = android.os.SystemClock.elapsedRealtime() + 60_000L
                var attempted = 0
                for (book in books.take(16)) {
                    coroutineContext.ensureActive()
                    if (uri(context) != tree || android.os.SystemClock.elapsedRealtime() >= deadline) break
                    attempted++
                    var temp: File? = null
                    try {
                        val original = if (CentralCatalogue.local(book)) {
                            File(book.localPath).also {
                                require(it.length() == book.sizeBytes &&
                                    OriginalLinker(it.parentFile ?: File(".")).sha256Hex(it) == book.contentHash)
                            }
                        } else {
                            File.createTempFile("cover-original-", ".tmp", context.cacheDir).also {
                                temp = it
                                verifiedCopy(source, inv, book, it)
                            }
                        }
                        val bitmap = BookCoverLoader.extract(book.format, original)
                        if (bitmap == null) {
                            absence.edit().putLong(book.contentHash, System.currentTimeMillis()).apply()
                            continue
                        }
                        val bytes = try { BookCoverLoader.jpeg(bitmap) } finally { bitmap.recycle() }
                        if (bytes != null && uri(context) == tree) {
                            SharedCoverArt.publish(source, book.contentHash, bytes)
                            retry.edit().remove(book.contentHash).apply()
                        } else retry.edit().putLong(book.contentHash, System.currentTimeMillis() + 300_000L).apply()
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) {
                        // A failed book must not starve all later books in the queue.
                        retry.edit().putLong(book.contentHash, System.currentTimeMillis() + 300_000L).apply()
                    }
                    finally { temp?.delete() }
                }
                if (uri(context) == tree) rememberCovers(tree, source.list())
                if (uri(context) == tree && attempted < books.size) CatalogRepairOutcome.CONTINUE
                else CatalogRepairOutcome.DONE
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { CatalogRepairOutcome.RETRY /* Retry independently; no cover failure changes original integrity. */ }
    }

    /** Fichas cuyo título o autor sigue siendo un placeholder del defecto #155. */
    internal suspend fun placeholderBooks(db: AppDatabase): List<BookEntity> {
        val deleted = db.backupDao().deletedBooksAll().map { it.contentHash }.toSet()
        return db.backupDao().booksAll().filter { book ->
            book.format != BookFormat.PDF && book.contentHash !in deleted &&
                (BookMetadataPlaceholders.isPlaceholderTitle(book.title, book.fileName) ||
                    BookMetadataPlaceholders.isPlaceholderAuthors(book.authors))
        }
    }

    private suspend fun catalogRepairBooks(db: AppDatabase): List<BookEntity> {
        val placeholders = placeholderBooks(db)
        val deleted = db.backupDao().deletedBooksAll().map { it.contentHash }.toSet()
        return (placeholders + db.backupDao().booksAll().filter {
            it.format == BookFormat.EPUB && !it.publicationYearChecked && it.contentHash !in deleted
        }).distinctBy { it.id }
    }

    internal fun scheduleCatalogRepair(context: Context) {
        if (SYNC_DISABLED) return
        if (!namedFolderMode(context)) return
        val work = WorkManager.getInstance(context.applicationContext)
        work.enqueueUniqueWork("catalog-repair-v1", ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<CatalogRepairWorker>()
                .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS).build())
    }

    /**
     * Reparación automática y aditiva de los metadatos genéricos ya importados
     * (Issue #155): lee los metadatos internos del original verificado —local o
     * remoto— una sola vez por hash, completa solo los campos ausentes o
     * genéricos y conserva ediciones del usuario, notas, posiciones y demás
     * datos de lectura. Lotes acotados fuera del mutex: nunca bloquea la
     * navegación ni las sincronizaciones; es idempotente y reanudable.
     *
     * Los lotes sanos continúan sin aplicar backoff; los fallos de inventario se reintentan.
     */
    internal enum class CatalogRepairOutcome { DONE, CONTINUE, RETRY }

    internal suspend fun repairCatalogBatch(context: Context, db: AppDatabase): CatalogRepairOutcome = withContext(Dispatchers.IO) {
        if (!namedFolderMode(context)) return@withContext CatalogRepairOutcome.DONE
        val tree = uri(context) ?: return@withContext CatalogRepairOutcome.DONE
        try {
            val before = catalogRepairBooks(db).size
            if (before == 0) return@withContext CatalogRepairOutcome.DONE
            folderStore(context, tree, named = true).use { source ->
                val repairPrefs = context.getSharedPreferences("catalog_repair_v2", Context.MODE_PRIVATE)
                val pending = repairCatalogBatchStore(source, db, repairPrefs, context.cacheDir)
                if (uri(context) != tree) return@use CatalogRepairOutcome.DONE
                val after = catalogRepairBooks(db).size
                if (after < before) schedule(context, immediate = true)
                prefs(context).edit().putString("status", when {
                    pending == null -> "Reparación de catálogo pendiente: Drive no está disponible."
                    after > 0 -> "Reparación de catálogo: restan $after fichas por comprobar."
                    else -> "Metadatos del catálogo comprobados."
                }).apply()
                changes.value += 1
                when {
                    pending == null -> CatalogRepairOutcome.RETRY
                    pending > 0 -> CatalogRepairOutcome.CONTINUE
                    else -> CatalogRepairOutcome.DONE // Periodic sync retries unavailable originals later.
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            recordFailure(context, e)
            CatalogRepairOutcome.RETRY
        }
    }

    /** Continue healthy batches immediately, without growing WorkManager backoff. */
    internal fun continueCatalogRepair(context: Context) {
        if (!namedFolderMode(context)) return
        WorkManager.getInstance(context.applicationContext)
            .enqueueUniqueWork("catalog-repair-v1", ExistingWorkPolicy.APPEND_OR_REPLACE,
                OneTimeWorkRequestBuilder<CatalogRepairWorker>()
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS).build())
    }

    /**
     * Copia verificada de un original para la reparación: primero recibos
     * publicados; si no existen (importación interrumpida, sin catálogo),
     * candidatos por nombre/extension verificados por SHA-256 en la propia
     * copia [SharedStore.extract]. Una única lectura íntegra por original.
     */
    private fun repairCopy(source: SharedStore, listing: List<SharedDocumentStore.Item>,
                           inv: Inventory, book: BookEntity, target: File) {
        for (receipt in inv.receipts[book.contentHash].orEmpty()) {
            if (receipt.bytes != book.sizeBytes) continue
            for (item in inv.items[receipt.name].orEmpty()) {
                if (item.directory || (item.size >= 0 && item.size != receipt.bytes)) continue
                try { source.extract(item, target, book.contentHash, book.sizeBytes); return }
                catch (e: CancellationException) { target.delete(); throw e }
                catch (e: InterruptedException) { target.delete(); throw e }
                catch (_: Exception) { target.delete() }
            }
        }
        val fallback = SharedNamedOriginals.find(source, book, listing)
        if (fallback != null) {
            source.extract(fallback, target, book.contentHash, book.sizeBytes)
            return
        }
        throw IOException("No se encuentra un original central íntegro de " + book.title.take(80))
    }

    /**
     * Acción de solo lectura sobre el almacén compartido para catalogar sin
     * instalar originales (Issue #142). Devuelve null si la carpeta compartida
     * no está disponible ahora mismo; nunca bloquea la navegación.
     *
     * [block] recibe `originalFor(book, target)`: la copia local válida o una
     * extracción temporal verificada por SHA-256 que EL LLAMADOR debe borrar.
     */
    internal suspend fun <T> withStoreSession(
        context: Context,
        block: suspend (originalFor: suspend (BookEntity, File) -> File?) -> T,
    ): T? {
        if (!namedFolderMode(context)) return null
        val tree = uri(context) ?: return null
        return try {
            folderStore(context, tree, named = true).use { source ->
                val inv = inventory(source)
                if (inv.errors.isNotEmpty()) return null
                val listing = source.list()
                block { book, target ->
                    val localFile = File(book.localPath)
                    if (CentralCatalogue.local(book) && localFile.isFile &&
                        localFile.length() == book.sizeBytes &&
                        OriginalLinker(localFile.parentFile ?: File(".")).sha256Hex(localFile) == book.contentHash) {
                        localFile
                    } else try {
                        repairCopy(source, listing, inv, book, target)
                        target
                    } catch (e: CancellationException) { throw e }
                    catch (e: InterruptedException) { throw e }
                    catch (_: Exception) { target.delete(); null }
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
    }

    /**
     * Núcleo a nivel de almacén, reanudable e idempotente: procesa como máximo
     * 16 fichas o 60 s por invocación. Devuelve las fichas que siguen
     * pendientes de reparación (null si el inventario no está disponible).
     */
    internal suspend fun repairCatalogBatchStore(source: SharedStore, db: AppDatabase,
                                                 repairPrefs: android.content.SharedPreferences,
                                                 cacheDir: File? = null): Int? {
        val inv = inventory(source)
        if (inv.errors.isNotEmpty()) return null
        // Tras una importación interrumpida no hay recibos publicados: la
        // elegibilidad se decide por el listado real del almacén; la copia
        // [SharedStore.extract] verifica SHA-256 y tamaño antes de usar el dato.
        val listing = source.list()
        fun repairable(book: BookEntity): Boolean = CentralCatalogue.local(book) || listing.any { item ->
            !item.directory && SharedNamedOriginals.validName(item.name) &&
                item.name.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT) ==
                    book.format.name.lowercase(java.util.Locale.ROOT) &&
                (item.size < 0 || item.size == book.sizeBytes)
        }
        val editor = repairPrefs.edit()
        val books = catalogRepairBooks(db).filter { book ->
            System.currentTimeMillis() >= repairPrefs.getLong("retry:" + book.contentHash, 0L) &&
                repairable(book)
        }.sortedByDescending(CentralCatalogue::local)
        if (books.isEmpty()) return 0
        val deadline = android.os.SystemClock.elapsedRealtime() + 60_000L
        for (book in books.take(16)) {
            coroutineContext.ensureActive()
            if (android.os.SystemClock.elapsedRealtime() >= deadline) break
            var temp: File? = null
            try {
                val localFile = File(book.localPath)
                val original = if (CentralCatalogue.local(book) &&
                    localFile.length() == book.sizeBytes &&
                    OriginalLinker(localFile.parentFile ?: File(".")).sha256Hex(localFile) == book.contentHash) {
                    localFile
                } else if (repairable(book)) {
                    // Una única lectura verificada por hash: metadatos y portada.
                    requireNotNull(cacheDir) { "Falta el espacio temporal para leer el original." }
                    File.createTempFile("repair-original-", ".tmp", cacheDir).also {
                        temp = it
                        repairCopy(source, listing, inv, book, it)
                    }
                } else null
                if (original == null) {
                    // No disponible ahora mismo: reanudable sin reabrir originales una y otra vez.
                    editor.putLong("retry:" + book.contentHash,
                        System.currentTimeMillis() + 7L * 24 * 60 * 60 * 1000)
                    continue
                }
                val current = db.bookDao().findByHash(book.contentHash)
                if (current == null) {
                    editor.putBoolean("done:" + book.contentHash, true)
                    continue
                }
                val rich = BookRichMetadataParser.parse(book.format, original)
                val bibliographicRepair = BookMetadataPlaceholders.isPlaceholderTitle(current.title, current.fileName) ||
                    BookMetadataPlaceholders.isPlaceholderAuthors(current.authors)
                if (!bibliographicRepair) {
                    // Date-only pass: do not touch title, author, tags, synopsis or covers.
                    db.withTransaction {
                        val latest = db.bookDao().findById(current.id)
                        if (latest != null && latest.contentHash == current.contentHash &&
                            db.backupDao().deletedBooksAll().none { it.contentHash == latest.contentHash }) {
                            val dated = latest.copy(
                                originalPublicationYear = rich?.originalPublicationYear ?: latest.originalPublicationYear,
                                publicationYear = rich?.publicationYear ?: latest.publicationYear,
                                publicationYearChecked = true)
                            val plan = MetadataReconciler.plan(latest, dated)
                            if (plan.hasChanges) db.bookDao().update(MetadataReconciler.apply(latest, plan))
                        }
                    }
                    editor.putBoolean("done:" + book.contentHash, true)
                    continue
                }
                // The verified OPF is authoritative. A structured filename is
                // only a fallback when a bibliographic field is absent/generic.
                val stem = current.fileName.substringBeforeLast('.', current.fileName).trim()
                val separator = stem.lastIndexOf(" - ")
                val fallbackTitle = if (separator > 0) stem.substring(0, separator).trim() else stem
                val fallbackAuthors = if (separator > 0) stem.substring(separator + 3).trim() else null
                val incoming = current.copy(
                    title = rich?.title?.trim()?.takeUnless(BookMetadataPlaceholders::isGenericTitle)
                        ?: fallbackTitle,
                    authors = rich?.authorsJoined?.trim()?.takeUnless(BookMetadataPlaceholders::isPlaceholderAuthors)
                        ?: fallbackAuthors,
                    originalPublicationYear = rich?.originalPublicationYear ?: current.originalPublicationYear,
                    publicationYear = rich?.publicationYear ?: current.publicationYear,
                    publicationYearChecked = current.publicationYearChecked || book.format == BookFormat.EPUB,
                )
                db.withTransaction {
                    val latest = db.bookDao().findById(current.id)
                    if (latest != null && latest.contentHash == current.contentHash &&
                        db.backupDao().deletedBooksAll().none { it.contentHash == latest.contentHash }) {
                        val safe = MetadataReconciler.plan(latest, incoming)
                        if (safe.hasChanges) db.bookDao().update(MetadataReconciler.apply(latest, safe))
                    }
                }
                // Etiquetas y argumento del propio archivo, solo si faltan (#155).
                if (rich != null) {
                    val existingTagIds = db.refsDao().tagIdsForBook(current.id).toSet()
                    val knownTags = db.tagDao().allOnce()
                    for (name in rich.tags.take(32)) {
                        if (name.isBlank()) continue
                        val tagId = knownTags.firstOrNull { it.name == name }?.id ?: run {
                            val created = TagEntity(UUID.randomUUID().toString(), name)
                            db.tagDao().insert(created)
                            created.id
                        }
                        if (tagId !in existingTagIds) {
                            db.refsDao().addBookTag(BookTagCrossRef(current.id, tagId))
                        }
                    }
                    if (db.synopsisDao().byBook(current.id) == null) {
                        rich.description?.trim()?.takeIf { it.isNotEmpty() }?.let { text ->
                            db.synopsisDao().insertIgnore(listOf(BookSynopsisEntity(
                                bookId = current.id, text = text.take(100_000),
                                provider = MetadataReconciler.IMPORTED_SYNOPSIS_PROVIDER,
                                generatedAt = System.currentTimeMillis(), spoilerSafe = false)))
                        }
                    }
                }
                // La portada se deriva del original ya verificado: una sola lectura.
                if (SharedCoverArt.read(source, listing, book.contentHash) == null) {
                    val bitmap = BookCoverLoader.extract(book.format, original)
                    if (bitmap != null) {
                        val bytes = try { BookCoverLoader.jpeg(bitmap) } finally { bitmap.recycle() }
                        if (bytes != null) SharedCoverArt.publish(source, book.contentHash, bytes)
                    }
                }
                // A verified original without usable metadata must not starve the remaining batch.
                val repaired = db.bookDao().findByHash(book.contentHash)
                if (repaired != null && (BookMetadataPlaceholders.isPlaceholderTitle(repaired.title, repaired.fileName) ||
                        BookMetadataPlaceholders.isPlaceholderAuthors(repaired.authors))) {
                    editor.putLong("retry:" + book.contentHash, System.currentTimeMillis() + 7L * 24 * 60 * 60 * 1000)
                }
                editor.putBoolean("done:" + book.contentHash, true)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                // Un libro fallido no debe impedir reparar los siguientes.
                editor.putLong("retry:" + book.contentHash, System.currentTimeMillis() + 300_000L)
            }
            finally {
                editor.apply()
                temp?.delete()
            }
        }
        return catalogRepairBooks(db).count { book ->
            System.currentTimeMillis() >= repairPrefs.getLong("retry:" + book.contentHash, 0L) &&
                repairable(book)
        }
    }

    suspend fun pull(context: Context, db: AppDatabase): Result = withContext(Dispatchers.IO) {
        mutex.withLock {
            val result = store(context).use { pullStore(it, db, context.filesDir) }
            publishStatus(context, result.hashes, result.errors)
            Result(result.hashes.size, result.errors)
        }
    }

    // On leaving a reader, publish the already committed Room position now,
    // not just at the next periodic worker. One conflated queue prevents
    // simultaneous ZIP writers and redundant exit requests. The durable
    // WorkManager request remains the fallback for process death/offline.
    private val exitRequests = Channel<Context>(Channel.CONFLATED)
    private val exitPublisher = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    init {
        exitPublisher.launch {
            for (app in exitRequests) {
                if (!configured(app)) continue
                try { syncMetadata(app, AppDatabase.get(app)) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { recordFailure(app, e) }
            }
        }
    }
    fun publishReadingExit(context: Context) {
        val app = context.applicationContext
        if (SYNC_DISABLED) return
        if (!namedFolderMode(app)) ReadingPositionSafSync.requestPublish(app)
        if (!configured(app) || ReadingPositionSafSync.fastReady(app)) return
        schedule(app, immediate = true)
        exitRequests.trySend(app)
    }
    fun recordFailure(context: Context, error: Exception) {
        val edit = prefs(context).edit().putString("status", "Pendiente de sincronizar: " + (error.message ?: "error"))
        if (error is SharedOwnerMismatch) edit.putBoolean("owner_mismatch", true)
        edit.apply()
        changes.value += 1
    }
    private val requestLock = Any()
    internal fun revision(context: Context): Long = prefs(context).getLong("requested_revision", 0L)
    fun schedule(context: Context, immediate: Boolean = false, delaySeconds: Long = 3L) {
        if (SYNC_DISABLED || !configured(context)) return
        synchronized(requestLock) {
            val next = revision(context) + 1L
            prefs(context).edit().putLong("requested_revision", next).apply()
        }
        val work = WorkManager.getInstance(context.applicationContext)
        work.enqueueUniqueWork("shared-library-now", ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<SharedLibraryWorker>().setInitialDelay(if (immediate) 0L else delaySeconds, TimeUnit.SECONDS).build())
        work.enqueueUniquePeriodicWork("shared-library-periodic", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<SharedLibraryWorker>(15, TimeUnit.MINUTES).build())
        scheduleCovers(context)
        schedulePcImports(context)
        scheduleCatalogRepair(context)
    }
    internal fun schedulePcImports(context: Context) {
        if (SYNC_DISABLED) return
        if (!namedFolderMode(context)) return
        val work = WorkManager.getInstance(context.applicationContext)
        // Reset the legacy growing retry chain on update; the mutex protects in-flight work.
        work.cancelUniqueWork("shared-library-pc-imports")
        work.enqueueUniqueWork("shared-library-pc-imports-v2", ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<SharedPcImportWorker>()
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 15, TimeUnit.SECONDS).build())
    }
    internal fun continuePcImports(context: Context) {
        if (SYNC_DISABLED) return
        if (!namedFolderMode(context)) return
        WorkManager.getInstance(context.applicationContext)
            .enqueueUniqueWork("shared-library-pc-imports-v2", ExistingWorkPolicy.APPEND_OR_REPLACE,
                OneTimeWorkRequestBuilder<SharedPcImportWorker>()
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 15, TimeUnit.SECONDS).build())
    }
    internal fun continueCovers(context: Context) {
        if (SYNC_DISABLED) return
        if (!namedFolderMode(context)) return
        WorkManager.getInstance(context.applicationContext)
            .enqueueUniqueWork("shared-library-covers", ExistingWorkPolicy.APPEND_OR_REPLACE,
                OneTimeWorkRequestBuilder<SharedCoverWorker>()
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS).build())
    }
    internal fun scheduleCovers(context: Context) {
        if (SYNC_DISABLED) return
        if (!namedFolderMode(context)) return
        val work = WorkManager.getInstance(context.applicationContext)
        work.enqueueUniqueWork("shared-library-covers", ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<SharedCoverWorker>()
                .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS).build())
    }
}

class SharedLibraryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (SharedLibrary.SYNC_DISABLED) return Result.success()
        if (!SharedLibrary.configured(applicationContext)) return Result.success()
        return try {
            val revision = SharedLibrary.revision(applicationContext)
            val db = AppDatabase.get(applicationContext)
            val result = SharedLibrary.syncMetadata(applicationContext, db)
            SharedLibrary.scheduleCovers(applicationContext)
            SharedLibrary.schedulePcImports(applicationContext)
            // La reparación también se propaga: la sincronización publica las
            // correcciones y los peers reconcilian sus placeholders (#155).
            if (SharedLibrary.placeholderBooks(db).isNotEmpty())
                SharedLibrary.scheduleCatalogRepair(applicationContext)
            if (result.errors.isEmpty() && revision == SharedLibrary.revision(applicationContext)) {
                BackupRoutine.refreshOnLibraryOpen(applicationContext, BuildConfig.VERSION_NAME)
                Result.success()
            } else Result.retry()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            SharedLibrary.recordFailure(applicationContext, e)
            Result.retry()
        }
    }
}

/** Windows handoffs are independent from routine metadata and cover workers. */
class SharedPcImportWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = if (SharedLibrary.SYNC_DISABLED) Result.success() else try {
        when (SharedLibrary.consumePcImports(applicationContext, AppDatabase.get(applicationContext))) {
            SharedLibrary.CatalogRepairOutcome.DONE -> Result.success()
            SharedLibrary.CatalogRepairOutcome.RETRY -> Result.retry()
            SharedLibrary.CatalogRepairOutcome.CONTINUE -> {
                SharedLibrary.continuePcImports(applicationContext)
                Result.success()
            }
        }
    } catch (e: CancellationException) { throw e }
    catch (e: Exception) {
        SharedLibrary.pcImportStatus(applicationContext, "Error de recepción: " + (e.message ?: e.javaClass.simpleName).take(1000))
        Result.retry()
    }
}

/** Thumbnail work never holds the catalogue/download mutex and cannot delay metadata publication. */
class SharedCoverWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = if (SharedLibrary.SYNC_DISABLED) Result.success() else
        when (SharedLibrary.maintainCovers(applicationContext, AppDatabase.get(applicationContext))) {
            SharedLibrary.CatalogRepairOutcome.DONE -> Result.success()
            SharedLibrary.CatalogRepairOutcome.RETRY -> Result.retry()
            SharedLibrary.CatalogRepairOutcome.CONTINUE -> {
                SharedLibrary.continueCovers(applicationContext)
                Result.success()
            }
        }
}

/** Reparación incremental de fichas con placeholders (#155): lotes de 16/60 s, reanudable. */
class CatalogRepairWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = if (SharedLibrary.SYNC_DISABLED) Result.success() else
        when (SharedLibrary.repairCatalogBatch(applicationContext, AppDatabase.get(applicationContext))) {
            SharedLibrary.CatalogRepairOutcome.DONE -> Result.success()
            SharedLibrary.CatalogRepairOutcome.RETRY -> Result.retry()
            SharedLibrary.CatalogRepairOutcome.CONTINUE -> {
                SharedLibrary.continueCatalogRepair(applicationContext)
                Result.success()
            }
        }
}
