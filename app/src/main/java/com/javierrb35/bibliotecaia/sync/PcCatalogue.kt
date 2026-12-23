package com.javierrb35.bibliotecaia.sync

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.provider.DocumentsContract
import android.util.JsonReader
import androidx.room.withTransaction
import com.javierrb35.bibliotecaia.ui.LibraryIndex
import com.javierrb35.bibliotecaia.backup.CentralCatalogue
import com.javierrb35.bibliotecaia.backup.MetadataReconciler
import com.javierrb35.bibliotecaia.backup.OriginalLinker
import com.javierrb35.bibliotecaia.backup.TempReadingCache
import com.javierrb35.bibliotecaia.analytics.PerfLog
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.BookCategoryCrossRef
import com.javierrb35.bibliotecaia.data.BookEntity
import com.javierrb35.bibliotecaia.data.BookFormat
import com.javierrb35.bibliotecaia.data.BookSynopsisEntity
import com.javierrb35.bibliotecaia.data.BookTagCrossRef
import com.javierrb35.bibliotecaia.data.CategoryEntity
import com.javierrb35.bibliotecaia.data.TagEntity
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * ADR-010: every device is independent. Windows publishes a read-only catalogue
 * in `_Catalogo/` once (the bulk load); every device reads it, adds the books to
 * its own Room as not downloaded, and downloads an original only when asked,
 * verifying SHA-256 and size. Books added on a device are uploaded to
 * `_Libros/NN/MM` and listed in that device's own catalogue file, which every
 * other device reads too. No existing file is ever overwritten. Personal data
 * (positions, notes, collections…) stays local.
 */
internal object PcCatalogue {
    const val FOLDER = "_Catalogo"
    const val LIBROS = "_Libros"
    /** Per-device catalogue files live here, not among Windows' ~200 files in `_Catalogo`. */
    const val DEVICES = "_Dispositivos"
    private const val MAX_OWN_COVER = 24 * 1024
    private const val MAX_POINTER = 8L * 1024 * 1024
    private const val MAX_PACK = 128L * 1024 * 1024
    private const val MAX_SHARD = 128L * 1024 * 1024
    private const val MAX_COVER = 256 * 1024
    private const val COVER_CACHE_BYTES = 256L * 1024 * 1024
    private const val REFRESH_INTERVAL_MS = 10L * 60 * 1000
    private val pointerPattern = Regex("bia-catalogo-v1-([1-9][0-9]{0,18})-([a-f0-9]{64})\\.json")
    private val packPattern = Regex("bia-pack-v1-([a-f0-9]{64})\\.json\\.gz")
    private val shardPattern = Regex("bia-covers-v1-([a-f0-9]{64})\\.zip")
    private val hashPattern = Regex("[a-f0-9]{64}")
    private val segmentPattern = Regex("[A-Za-z0-9_]{1,32}")
    private val devicePattern = Regex("bia-dispositivo-v1-([a-f0-9]{8,32})-([1-9][0-9]{0,18})-([a-f0-9]{64})\\.json\\.gz")
    private const val MAX_DEVICE = 128L * 1024 * 1024
    private const val DIR_MIME = DocumentsContract.Document.MIME_TYPE_DIR
    private const val PREFS = "pc_catalogue_v2"

    val changes = MutableStateFlow(0)
    private val mutex = Mutex()
    private val coverLock = Any()
    private val shardLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()
    @Volatile private var cachedHashes: Pair<Int, Set<String>>? = null
    @Volatile private var version = 0

    data class Doc(val name: String, val documentId: String, val size: Long, val directory: Boolean)
    data class Outcome(val pointer: String?, val books: Int, val added: Int,
                       val devices: DeviceReport = DeviceReport())

    /**
     * Other devices' catalogue files in one refresh: found (newest per device,
     * own excluded), already read before, read now and failed (with the phase
     * and exception class; never book content or private URIs).
     */
    data class DeviceReport(val folderVisible: Boolean = true, val found: Int = 0, val own: Int = 0,
                            val alreadyRead: Int = 0, val read: Int = 0, val failures: List<String> = emptyList())

    private data class DeviceFile(val device: String, val seq: Long, val sha: String, val doc: Doc, val parentId: String)

    // ------------------------------------------------------------------ SAF

    /** Test seam: a plain directory tree standing in for the SAF provider. */
    internal interface Source {
        val rootId: String
        fun children(parentId: String): List<Doc>
        fun open(doc: Doc): InputStream
        fun create(parentId: String, name: String, directory: Boolean): Doc = throw UnsupportedOperationException()
        fun write(doc: Doc): java.io.OutputStream = throw UnsupportedOperationException()
        fun delete(doc: Doc): Boolean = throw UnsupportedOperationException()
    }
    @Volatile internal var testSource: Source? = null
    /** Pauses before re-listing and retrying a pack Drive failed to open; shortened by tests. */
    @Volatile internal var packRetryPausesMs: List<Long> = listOf(3_000L, 10_000L, 30_000L)

    private fun tree(context: Context): Uri? =
        if (testSource != null) Uri.parse("file:///pc-catalogue-test") else SharedLibrary.uri(context)

    private fun rootId(tree: Uri): String = testSource?.rootId ?: DocumentsContract.getTreeDocumentId(tree)

    private fun children(context: Context, tree: Uri, parentId: String): List<Doc> {
        testSource?.let { return it.children(parentId) }
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        return completeListing {
            context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)
        }
    }

    /**
     * Cloud providers (Google Drive) answer a large folder with a partial cursor
     * flagged EXTRA_LOADING and fill it in later. A partial listing must never be
     * taken as complete (it hid `_Catalogo` on a real 8.000-file library): query
     * again until the provider finishes, or fail with a retryable message.
     */
    internal fun completeListing(attempts: Int = 45, pauseMs: Long = 2000L,
                                 query: () -> android.database.Cursor?): List<Doc> {
        repeat(attempts) { attempt ->
            val cursor = query() ?: throw IOException("No se puede leer la carpeta de la biblioteca.")
            cursor.use { c ->
                val error = c.extras?.getString(DocumentsContract.EXTRA_ERROR)
                if (!error.isNullOrBlank()) throw IOException("Drive no puede leer la carpeta: $error")
                if (c.extras?.getBoolean(DocumentsContract.EXTRA_LOADING, false) != true) {
                    val result = ArrayList<Doc>(c.count)
                    while (c.moveToNext()) {
                        val name = c.getString(1) ?: continue
                        result += Doc(name, c.getString(0), if (c.isNull(2)) -1L else c.getLong(2),
                            c.getString(3) == DocumentsContract.Document.MIME_TYPE_DIR)
                    }
                    return result
                }
            }
            if (attempt < attempts - 1) Thread.sleep(pauseMs)
        }
        throw IOException("Drive sigue cargando la carpeta de la biblioteca; vuelve a intentarlo en unos minutos.")
    }

    private fun open(context: Context, tree: Uri, doc: Doc): InputStream =
        testSource?.open(doc) ?: context.contentResolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, doc.documentId))
            ?: throw IOException("No se puede abrir " + doc.name)

    /** Copy with SHA-256 and exact length verification; never leaves partial bytes. */
    internal fun verifiedCopy(input: InputStream, target: File, hash: String, size: Long, max: Long) {
        val digest = MessageDigest.getInstance("SHA-256")
        var count = 0L
        try {
            input.use { source ->
                target.outputStream().use { out ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException("Cancelado.")
                        val n = source.read(buffer)
                        if (n < 0) break
                        count += n
                        if (count > max || (size >= 0 && count > size)) throw IOException("Archivo mayor de lo esperado.")
                        digest.update(buffer, 0, n)
                        out.write(buffer, 0, n)
                    }
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if ((size >= 0 && count != size) || actual != hash) throw IOException("El archivo no está íntegro.")
        } catch (e: Throwable) {
            target.delete()
            throw e
        }
    }

    // ---------------------------------------------------------- local index

    /**
     * v2 (subfolders): a fresh index; the books already in Room are kept.
     * Schema 2 adds `own`/`covers` to indexes created before v0.1.309; schemas
     * 2 and 3 re-read the Windows packs once to complete the books already in
     * Room (year; then series and genres).
     */
    private class Index(private val app: Context) : SQLiteOpenHelper(app.applicationContext, "pc_catalogue_v2.db", null, 5) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE entries(hash TEXT PRIMARY KEY, dir TEXT NOT NULL, file TEXT NOT NULL, size INTEGER NOT NULL, shard INTEGER, pack TEXT NOT NULL)")
            db.execSQL("CREATE TABLE shards(n INTEGER PRIMARY KEY, name TEXT NOT NULL, sha TEXT NOT NULL, bytes INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE docs(parent TEXT NOT NULL, name TEXT NOT NULL, docId TEXT NOT NULL, size INTEGER NOT NULL, folder INTEGER NOT NULL, PRIMARY KEY(parent, name))")
            db.execSQL("CREATE TABLE applied(pack TEXT PRIMARY KEY)")
            createAdded(db)
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            createAdded(db)
            // Schema 5: the books other devices had already added join the register; their date is the one in Room (at = 0).
            if (oldVersion < 5) db.execSQL("INSERT OR IGNORE INTO arrivals(hash, device, at) " +
                "SELECT e.hash, f.device, 0 FROM entries e JOIN device_files f ON f.pack = e.pack")
            if (oldVersion < 3) {
                // Books already in Room lack year/series/genres: apply the Windows packs again (Room rows are only completed).
                db.execSQL("DELETE FROM applied WHERE pack NOT LIKE 'd:%' AND pack <> 'own'")
                PerfLog.record("Catálogo: relectura única programada (índice local $oldVersion → $newVersion)")
                app.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("pointer").commit()
            }
        }
        private fun createAdded(db: SQLiteDatabase) {
            // Books this device added to the library and its catalogue file (one per device).
            db.execSQL("CREATE TABLE IF NOT EXISTS own(hash TEXT PRIMARY KEY, entry TEXT NOT NULL, seq INTEGER NOT NULL)")
            // Thumbnails published by other devices inside their catalogue file.
            db.execSQL("CREATE TABLE IF NOT EXISTS covers(hash TEXT PRIMARY KEY, jpeg BLOB NOT NULL)")
            // Which device and sequence each applied device file (`d:<sha>`) belongs to (schema 4):
            // a device's older file is forgotten only when its newer one has been read.
            db.execSQL("CREATE TABLE IF NOT EXISTS device_files(pack TEXT PRIMARY KEY, device TEXT NOT NULL, seq INTEGER NOT NULL)")
            // Register of the books another device (the updater service, another Android) added to the
            // library, with the moment this device first saw them (schema 5). Kept even if the book later
            // moves to another catalogue file; `at` = 0 means "use the date of the Room row".
            db.execSQL("CREATE TABLE IF NOT EXISTS arrivals(hash TEXT PRIMARY KEY, device TEXT NOT NULL, at INTEGER NOT NULL)")
        }
    }

    @Volatile private var index: Index? = null
    private fun index(context: Context): SQLiteDatabase =
        (index ?: synchronized(this) {
            index ?: Index(context).also {
                index = it
                context.applicationContext.deleteDatabase("pc_catalogue.db") // v1, flat layout
                context.applicationContext.getSharedPreferences("pc_catalogue_v1", Context.MODE_PRIVATE).edit().clear().apply()
            }
        }).writableDatabase

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun pointer(context: Context): String? = prefs(context).getString("pointer", null)
    fun status(context: Context): String = prefs(context).getString("status", "") .orEmpty()
    fun active(context: Context): Boolean =
        testSource != null || SharedLibrary.configured(context)

    /** Test only: close the local index so the next use opens (and upgrades) it again. */
    internal fun closeIndexForTest() = synchronized(this) { index?.close(); index = null; cachedHashes = null }

    /** Test/reset only: forget the local catalogue index (Room is untouched). */
    internal fun resetForTest(context: Context) {
        index(context).apply { delete("entries", null, null); delete("shards", null, null)
            delete("docs", null, null); delete("applied", null, null)
            delete("own", null, null); delete("covers", null, null); delete("device_files", null, null)
            delete("arrivals", null, null) }
        prefs(context).edit().clear().apply()
        cachedHashes = null
    }

    /** Catalogue hashes ("Biblioteca completa"); cached per published pointer. */
    fun hashes(context: Context): Set<String> {
        val key = version
        cachedHashes?.let { if (it.first == key) return it.second }
        val set = HashSet<String>()
        index(context).rawQuery("SELECT hash FROM entries", null).use { c -> while (c.moveToNext()) set += c.getString(0) }
        cachedHashes = key to set
        return set
    }

    /** A book another device added to the library; [at] is when this device first saw it (0 = unknown, use Room's date). */
    data class Arrival(val hash: String, val device: String, val at: Long)

    /**
     * Register of the books added by other devices' catalogue files (the updater
     * service and any other device that adds books). Windows' bulk catalogue and
     * this device's own additions are not included. Read-only.
     */
    fun arrivals(context: Context): List<Arrival> {
        val out = ArrayList<Arrival>()
        index(context).rawQuery("SELECT hash, device, at FROM arrivals", null).use { c ->
            while (c.moveToNext()) out += Arrival(c.getString(0), c.getString(1), c.getLong(2))
        }
        return out
    }

    /** Number of books in the catalogue, without reading their hashes. */
    fun count(context: Context): Int =
        index(context).rawQuery("SELECT count(*) FROM entries", null).use { it.moveToFirst(); it.getInt(0) }

    /** One-book membership by primary key; never reads every hash (main-thread safe). */
    fun contains(context: Context, hash: String): Boolean {
        cachedHashes?.let { if (it.first == version) return hash in it.second }
        return index(context).rawQuery("SELECT 1 FROM entries WHERE hash=? LIMIT 1", arrayOf(hash))
            .use { it.moveToFirst() }
    }

    private fun saveDocs(db: SQLiteDatabase, parent: String, docs: List<Doc>) {
        db.beginTransaction()
        try {
            db.delete("docs", "parent=?", arrayOf(parent))
            val values = ContentValues()
            for (doc in docs) {
                values.clear()
                values.put("parent", parent); values.put("name", doc.name)
                values.put("docId", doc.documentId); values.put("size", doc.size)
                values.put("folder", if (doc.directory) 1 else 0)
                db.insertWithOnConflict("docs", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    private fun cachedDoc(db: SQLiteDatabase, parent: String, name: String): Doc? =
        db.rawQuery("SELECT docId, size, folder FROM docs WHERE parent=? AND name=?", arrayOf(parent, name)).use { c ->
            if (c.moveToFirst()) Doc(name, c.getString(0), c.getLong(1), c.getInt(2) == 1) else null
        }

    /**
     * Find one child of a large folder (the library root). Google Drive returns
     * only its first 200 children and keeps EXTRA_LOADING forever, so a partial
     * listing is accepted when it contains the child (folders come first).
     */
    internal fun findChild(attempts: Int = 15, pauseMs: Long = 2000L,
                           query: () -> android.database.Cursor?, name: String): Doc? {
        repeat(attempts) { attempt ->
            val cursor = query() ?: throw IOException("No se puede leer la carpeta de la biblioteca.")
            cursor.use { c ->
                val error = c.extras?.getString(DocumentsContract.EXTRA_ERROR)
                if (!error.isNullOrBlank()) throw IOException("Drive no puede leer la carpeta: $error")
                while (c.moveToNext()) if (c.getString(1) == name)
                    return Doc(name, c.getString(0), if (c.isNull(2)) -1L else c.getLong(2),
                        c.getString(3) == DocumentsContract.Document.MIME_TYPE_DIR)
                if (c.extras?.getBoolean(DocumentsContract.EXTRA_LOADING, false) != true) return null
            }
            if (attempt < attempts - 1) Thread.sleep(pauseMs)
        }
        throw IOException("Drive sigue cargando la carpeta de la biblioteca; vuelve a intentarlo en unos minutos.")
    }

    private fun rootChild(context: Context, tree: Uri, name: String): Doc? {
        val root = rootId(tree)
        testSource?.let { source -> return source.children(root).firstOrNull { it.name == name } }
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, root)
        return findChild(query = {
            context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)
        }, name = name)
    }

    /**
     * Read-only access check of a library folder (ADR-010: Android never writes).
     * Returns whether the Windows catalogue folder is visible.
     */
    internal fun checkAccess(context: Context, tree: Uri): Boolean = rootChild(context, tree, FOLDER)?.directory == true

    private fun catalogueFolder(context: Context, tree: Uri, refreshRoot: Boolean): Doc? {
        val saved = prefs(context).getString("folder_doc", null)
        if (saved != null && !refreshRoot) return Doc(FOLDER, saved, -1, true)
        val folder = rootChild(context, tree, FOLDER)?.takeIf { it.directory } ?: return null
        prefs(context).edit().putString("folder_doc", folder.documentId).apply()
        return folder
    }

    // -------------------------------------------------------------- refresh

    fun refreshAsync(context: Context, force: Boolean = false) {
        val app = context.applicationContext
        if (!active(app)) return
        val last = prefs(app).getLong("last_check", 0L)
        if (!force && System.currentTimeMillis() - last < REFRESH_INTERVAL_MS) return
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO).launch {
            try {
                val db = AppDatabase.get(app)
                refresh(app, db)
                if (needsPublish(app)) publishLocal(app, db, emptySet())
            }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { prefs(app).edit().putString("status", "Catálogo no actualizado: " + com.javierrb35.bibliotecaia.ui.UserMessage.of(e, "no se pudo leer la carpeta de la biblioteca.")).apply() }
        }
    }

    /** Read the newest valid pointer and apply only packs not yet applied. */
    suspend fun refresh(context: Context, db: AppDatabase): Outcome = withContext(Dispatchers.IO) {
        mutex.withLock {
            val app = context.applicationContext
            val tree = tree(app) ?: return@withLock Outcome(null, 0, 0)
            prefs(app).edit().putLong("last_check", System.currentTimeMillis()).apply()
            var folder = catalogueFolder(app, tree, refreshRoot = false)
                ?: return@withLock Outcome(null, 0, 0).also {
                    prefs(app).edit().putString("status", "No se encuentra la carpeta _Catalogo en la biblioteca conectada. Comprueba que la carpeta conectada es BibliotecaAI y que el importador de Windows ya ha publicado el catálogo.").apply()
                }
            val listing = try { children(app, tree, folder.documentId) } catch (e: Exception) {
                folder = catalogueFolder(app, tree, refreshRoot = true) ?: throw e
                children(app, tree, folder.documentId)
            }
            val local = index(app)
            saveDocs(local, "catalogue", listing)
            val byName = listing.associateBy { it.name }
            var added = 0
            var changed = false
            val deleted = db.backupDao().deletedBooksAll().map { it.contentHash }.toHashSet()
            val names = Names(db)
            val started = PerfLog.now()
            val tally = Tally()
            // 1) Initial catalogue published by Windows (bulk load; optional).
            val pointers = listing.mapNotNull { doc ->
                pointerPattern.matchEntire(doc.name)?.let { it.groupValues[1].toLong() to doc }
            }.sortedByDescending { it.first }
            var chosen: Pair<Doc, JSONObject>? = null
            for ((_, doc) in pointers) {
                if (doc.name == pointer(app)) break
                try {
                    val bytes = readBounded(app, tree, doc, MAX_POINTER)
                    val expected = pointerPattern.matchEntire(doc.name)!!.groupValues[2]
                    if (sha256(bytes) != expected) continue
                    chosen = doc to JSONObject(String(bytes, Charsets.UTF_8))
                    break
                } catch (e: CancellationException) { throw e } catch (_: Exception) { continue }
            }
            chosen?.let { (pointerDoc, json) ->
                require(json.getInt("version") == 1) { "Versión de catálogo no compatible." }
                val packs = json.getJSONArray("packs")
                val current = HashSet<String>()
                for (i in 0 until packs.length()) {
                    currentCoroutineContext().ensureActive()
                    val pack = packs.getJSONObject(i)
                    val name = pack.getString("name")
                    val sha = requireNotNull(packPattern.matchEntire(name)).groupValues[1]
                    require(sha == pack.getString("sha256"))
                    current += sha
                    if (applied(local, sha)) continue
                    var doc = byName[name] ?: throw IOException("Falta un paquete del catálogo; espera a que Drive termine de subirlo.")
                    val file = File(app.cacheDir, "pc-pack-$sha.gz")
                    try {
                        val download = PerfLog.now()
                        // Google Drive sometimes fails to open a file it has just listed ("Cello error 2"):
                        // wait, list the folder again and retry before giving up. Applied packs are kept.
                        var attempt = 0
                        while (true) {
                            try {
                                val current = doc
                                runInterruptible { verifiedCopy(open(app, tree, current), file, sha, pack.getLong("bytes"), MAX_PACK) }
                                break
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) {
                                if (attempt >= packRetryPausesMs.size) throw IOException("Drive no pudo entregar el paquete " +
                                    "${i + 1}/${packs.length()} del catálogo (${e.message ?: e.javaClass.simpleName}). " +
                                    "Lo ya leído se conserva: vuelve a pulsar «Actualizar catálogo de la biblioteca» en unos minutos y seguirá donde lo dejó.", e)
                                PerfLog.record("Paquete ${sha.take(8)}: Drive falló al abrirlo (${e.message ?: e.javaClass.simpleName}); reintento ${attempt + 1}")
                                kotlinx.coroutines.delay(packRetryPausesMs[attempt++])
                                doc = children(app, tree, folder.documentId).firstOrNull { it.name == name }
                                    ?: throw IOException("El catálogo de Windows ha cambiado mientras se leía; vuelve a pulsar «Actualizar catálogo de la biblioteca».")
                            }
                        }
                        tally.download += PerfLog.now() - download
                        added += apply(app, db, local, sha, file, deleted, names, tally)
                    } finally { file.delete() }
                    prefs(app).edit().putString("status", "Actualizando catálogo: ${i + 1}/${packs.length()} paquetes…").apply()
                }
                // Forget Windows packs no longer published (the last pack is replaced).
                local.beginTransaction()
                try {
                    val keep = current.joinToString(",") { "'$it'" }.ifEmpty { "''" }
                    local.execSQL("DELETE FROM entries WHERE pack NOT LIKE 'd:%' AND pack <> 'own' AND pack NOT IN ($keep)")
                    local.execSQL("DELETE FROM applied WHERE pack NOT LIKE 'd:%' AND pack NOT IN ($keep)")
                    local.delete("shards", null, null)
                    val covers = json.getJSONArray("covers")
                    val values = ContentValues()
                    for (i in 0 until covers.length()) {
                        val shard = covers.getJSONObject(i)
                        val name = shard.getString("name")
                        val sha = requireNotNull(shardPattern.matchEntire(name)).groupValues[1]
                        require(sha == shard.getString("sha256"))
                        values.clear()
                        values.put("n", shard.getInt("n")); values.put("name", name)
                        values.put("sha", sha); values.put("bytes", shard.getLong("bytes"))
                        local.insertWithOnConflict("shards", null, values, SQLiteDatabase.CONFLICT_REPLACE)
                    }
                    local.setTransactionSuccessful()
                } finally { local.endTransaction() }
                prefs(app).edit().putString("pointer", pointerDoc.name).apply()
                changed = true
            }
            // 2) Books added from Android: one catalogue file per device, newest wins.
            val devices = readDevices(app, db, tree, local, folder, listing, deleted, names, tally)
            added += devices.second
            if (devices.second > 0 || devices.first.read > 0) changed = true
            val report = devices.first
            if (chosen == null && pointer(app) == null && report.found == 0 && pointers.isNotEmpty())
                prefs(app).edit().putString("status", "Catálogo no disponible todavía; espera a que Drive termine de subirlo.").apply()
            if (changed) {
                version++
                cachedHashes = null
                prefs(app).edit().putString("status", "Biblioteca: ${count(app)} libros.").apply()
                changes.value += 1
                SharedLibrary.changes.value += 1
                SharedLibrary.coverChanges.value += 1
            }
            if (tally.packs > 0) PerfLog.record("Catálogo leído: ${tally.packs} paquetes, ${tally.books} libros, $added nuevos, " +
                "${tally.completed} completados en ${PerfLog.seconds(started)} (descarga de Drive " +
                String.format(Locale.ROOT, "%.1f s", tally.download / 1000.0) + ")")
            if (report.failures.isNotEmpty()) prefs(app).edit().putString("status",
                "Catálogo leído con avisos: " + report.failures.joinToString(" · ").take(600)).apply()
            Outcome(pointer(app), count(app), added, report)
        }
    }

    /**
     * Read the newest catalogue file of every other device (`_Dispositivos`, and
     * `_Catalogo` itself for files of older versions). A file Drive fails to open
     * is retried after listing its folder again; a failure is reported (phase and
     * exception class) and that device's books already read are kept. Books are
     * never forgotten because a file or the folder is temporarily missing.
     */
    private suspend fun readDevices(app: Context, db: AppDatabase, tree: Uri, local: SQLiteDatabase, folder: Doc,
                                    listing: List<Doc>, deleted: Set<String>, names: Names, tally: Tally): Pair<DeviceReport, Int> {
        val own = DeviceIdentity.id(app)
        val devicesDir = listing.firstOrNull { it.name == DEVICES && it.directory }
        val failures = ArrayList<String>()
        val subListing = devicesDir?.let { dir ->
            try { children(app, tree, dir.documentId) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { failures += "carpeta $DEVICES: no se pudo listar (${describe(e)})"; null }
        }.orEmpty()
        fun parse(doc: Doc, parentId: String) = devicePattern.matchEntire(doc.name)?.let { m ->
            DeviceFile(m.groupValues[1], m.groupValues[2].toLong(), m.groupValues[3], doc, parentId) }
        val files = listing.mapNotNull { parse(it, folder.documentId) } +
            subListing.mapNotNull { doc -> devicesDir?.let { parse(doc, it.documentId) } }
        val latest = files.filter { it.device != own }.groupBy { it.device }.mapValues { (_, all) -> all.maxBy { it.seq } }
        val readBefore = local.rawQuery("SELECT count(*) FROM applied WHERE pack LIKE 'd:%'", null)
            .use { it.moveToFirst(); it.getInt(0) }
        if (devicesDir == null && readBefore > 0)
            failures += "la carpeta $DEVICES no aparece en el listado de Drive; se conservan los $readBefore catálogos ya leídos"
        var added = 0
        var already = 0
        var read = 0
        for ((device, entry) in latest) {
            currentCoroutineContext().ensureActive()
            val key = "d:${entry.sha}"
            val label = "dispositivo ${device.take(5)} n.º ${entry.seq}"
            if (applied(local, key)) { remember(local, key, device, entry.seq); already++; continue }
            val file = File(app.cacheDir, "pc-device-${entry.sha}.gz")
            var phase = "abrir"
            try {
                var doc = entry.doc
                var attempt = 0
                while (true) {
                    try {
                        val current = doc
                        runInterruptible { verifiedCopy(open(app, tree, current), file, entry.sha, -1L, MAX_DEVICE) }
                        break
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        if (attempt >= packRetryPausesMs.size) throw e
                        PerfLog.record("Catálogo de $label: Drive falló al abrirlo (${describe(e)}); reintento ${attempt + 1}")
                        kotlinx.coroutines.delay(packRetryPausesMs[attempt++])
                        doc = children(app, tree, entry.parentId).firstOrNull { it.name == entry.doc.name }
                            ?: throw IOException("ya no está en la carpeta (sustituido por uno más reciente)")
                    }
                }
                phase = "aplicar"
                added += apply(app, db, local, key, file, deleted, names, tally, device)
                remember(local, key, device, entry.seq)
                read++
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                failures += "$label: no se pudo $phase (${describe(e)})"
                PerfLog.record("Catálogo de $label: no se pudo $phase (${describe(e)}); se conservan sus libros ya leídos")
            } finally { file.delete() }
        }
        // Legacy files read before schema 4 have no device: forget them only after a clean, complete read.
        if (failures.isEmpty() && devicesDir != null) {
            val keep = latest.values.joinToString(",") { "'d:${it.sha}'" }.ifEmpty { "''" }
            val orphan = "pack LIKE 'd:%' AND pack NOT IN ($keep) AND pack NOT IN (SELECT pack FROM device_files)"
            local.execSQL("DELETE FROM entries WHERE $orphan")
            local.execSQL("DELETE FROM applied WHERE $orphan")
        }
        return DeviceReport(devicesDir != null, latest.size, files.count { it.device == own }, already, read, failures) to added
    }

    private fun describe(e: Throwable) = e.javaClass.simpleName + (e.message?.let { ": " + it.take(160) } ?: "")

    /** Map a device file to its device; that device's older files (and their books) are replaced. */
    private fun remember(local: SQLiteDatabase, key: String, device: String, seq: Long) {
        local.beginTransaction()
        try {
            val older = "SELECT pack FROM device_files WHERE device=? AND pack<>? AND seq<?"
            val args = arrayOf<Any>(device, key, seq)
            local.execSQL("DELETE FROM entries WHERE pack IN ($older)", args)
            local.execSQL("DELETE FROM applied WHERE pack IN ($older)", args)
            local.execSQL("DELETE FROM device_files WHERE device=? AND pack<>? AND seq<?", args)
            local.insertWithOnConflict("device_files", null, ContentValues().apply {
                put("pack", key); put("device", device); put("seq", seq) }, SQLiteDatabase.CONFLICT_REPLACE)
            local.setTransactionSuccessful()
        } finally { local.endTransaction() }
    }

    private fun applied(local: SQLiteDatabase, key: String) =
        local.rawQuery("SELECT 1 FROM applied WHERE pack=?", arrayOf(key)).use { it.moveToFirst() }

    private fun readBounded(context: Context, tree: Uri, doc: Doc, max: Long): ByteArray =
        open(context, tree, doc).use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() > max) throw IOException("Archivo de catálogo demasiado grande.")
            }
            out.toByteArray()
        }

    private fun sha256(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** Tag/category ids by case-insensitive name, created on demand. */
    private class Names(private val db: AppDatabase) {
        var tags: MutableMap<String, String>? = null
        var categories: MutableMap<String, String>? = null
        var nextCategory = 0
        suspend fun load() {
            if (tags == null) tags = db.tagDao().allOnce().associate { it.name.lowercase() to it.id }.toMutableMap()
            if (categories == null) {
                val all = db.categoryDao().allOnce()
                categories = all.associate { it.name.lowercase() to it.id }.toMutableMap()
                nextCategory = (all.maxOfOrNull { it.sortOrder } ?: 0) + 1
            }
        }
        suspend fun tag(name: String): String = tags!!.getOrPut(name.lowercase()) {
            UUID.randomUUID().toString().also { db.tagDao().insert(TagEntity(it, name)) }
        }
        suspend fun category(name: String): String = categories!!.getOrPut(name.lowercase()) {
            UUID.randomUUID().toString().also { db.categoryDao().insert(CategoryEntity(it, name, null, nextCategory++)) }
        }
    }

    private data class PackBook(val hash: String, val size: Long, val dir: String, val file: String, val format: String,
                                val title: String, val authors: String, val synopsis: String,
                                val tags: List<String>, val categories: List<String>, val shard: Int?,
                                val cover: ByteArray? = null, val year: Int? = null,
                                val series: String? = null, val seriesIndex: Double? = null)

    private val yearPattern = Regex("(?<![0-9])([0-9]{4})(?![0-9])")

    /** Year from the extended metadata (`x`): «año de publicación», else «fecha de publicación». */
    internal fun yearOf(extended: List<Pair<String, String>>): Int? {
        fun find(prefix: String) = extended.firstNotNullOfOrNull { (key, value) ->
            if (!key.trim().lowercase(Locale.ROOT).startsWith(prefix)) null
            else yearPattern.find(value)?.groupValues?.get(1)?.toInt()?.takeIf { it in 1..2100 }
        }
        return find("año de publicaci") ?: find("fecha de publicaci")
    }

    /** Series name and number from the extended metadata (`serie`, `número de serie`). */
    internal fun seriesOf(extended: List<Pair<String, String>>): Pair<String, Double?>? {
        fun value(key: String) = extended.firstOrNull { it.first.trim().lowercase(Locale.ROOT) == key }?.second?.trim()
        val name = value("serie")?.takeIf { it.isNotBlank() } ?: return null
        val number = value("número de serie")?.replace(',', '.')?.toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..100_000.0 }
        return name.take(512) to number
    }

    private fun readPack(file: File, consume: (PackBook) -> Unit) {
        JsonReader(InputStreamReader(GZIPInputStream(file.inputStream().buffered()), Charsets.UTF_8)).use { r ->
            r.beginObject()
            while (r.hasNext()) {
                when (r.nextName()) {
                    "version" -> require(r.nextInt() == 1) { "Paquete de catálogo no compatible." }
                    "books" -> {
                        r.beginArray()
                        while (r.hasNext()) consume(readBook(r))
                        r.endArray()
                    }
                    else -> r.skipValue()
                }
            }
            r.endObject()
        }
    }

    private fun readBook(r: JsonReader): PackBook {
        var h = ""; var s = -1L; var p = ""; var n = ""; var f = ""; var t = ""; var a = ""; var d = ""
        val g = ArrayList<String>(); val c = ArrayList<String>(); var cv: Int? = null; var cover: ByteArray? = null
        val x = ArrayList<Pair<String, String>>()
        fun strings(into: MutableList<String>) { r.beginArray(); while (r.hasNext()) into += r.nextString().take(512); r.endArray() }
        r.beginObject()
        while (r.hasNext()) {
            when (r.nextName()) {
                "h" -> h = r.nextString()
                "s" -> s = r.nextLong()
                "n" -> n = r.nextString()
                "p" -> p = r.nextString()
                "f" -> f = r.nextString()
                "t" -> t = r.nextString()
                "a" -> a = r.nextString()
                "d" -> d = r.nextString()
                "g" -> strings(g)
                "c" -> strings(c)
                "cv" -> cv = r.nextInt()
                "cv64" -> cover = runCatching { android.util.Base64.decode(r.nextString(), android.util.Base64.DEFAULT) }
                    .getOrNull()?.takeIf { it.size in 1..MAX_COVER }
                "x" -> {
                    r.beginArray()
                    while (r.hasNext()) {
                        r.beginArray()
                        val key = if (r.hasNext() && r.peek() == android.util.JsonToken.STRING) r.nextString().take(64) else ""
                        val value = if (r.hasNext() && r.peek() == android.util.JsonToken.STRING) r.nextString().take(512) else ""
                        while (r.hasNext()) r.skipValue()
                        r.endArray()
                        if (x.size < 32) x += key to value
                    }
                    r.endArray()
                }
                else -> r.skipValue()
            }
        }
        r.endObject()
        return PackBook(h, s, p, n, f, t.take(2000), a.take(2000), d.take(100_000), g.take(64), c.take(32), cv, cover, yearOf(x),
            seriesOf(x)?.first, seriesOf(x)?.second)
    }

    /** Counts for the timing log (PerfLog); no book content. */
    private class Tally { var packs = 0; var books = 0; var completed = 0; var download = 0L }

    private suspend fun apply(context: Context, db: AppDatabase, local: SQLiteDatabase, packSha: String,
                              file: File, deleted: Set<String>, names: Names, tally: Tally? = null,
                              device: String? = null): Int {
        val started = PerfLog.now()
        var completedHere = 0
        val books = ArrayList<PackBook>()
        readPack(file) { book ->
            if (hashPattern.matches(book.hash) && book.size > 0 && SharedNamedOriginals.validName(book.file) &&
                validDir(book.dir) &&
                book.format in setOf("EPUB", "MOBI")) books += book
        }
        var added = 0
        val arrived = ArrayList<String>()
        val now = System.currentTimeMillis()
        for (chunk in books.chunked(500)) {
            currentCoroutineContext().ensureActive()
            db.withTransaction {
                names.load()
                for (book in chunk) {
                    if (book.hash in deleted) continue
                    val existing = db.bookDao().findByHash(book.hash)
                    val genres = CatalogueGenres.genresOf(book.tags)
                    if (existing != null) {
                        // Complete only what is missing; never overwrite the user's own data.
                        var completed = existing
                        if (book.year != null && existing.publicationYear == null && existing.originalPublicationYear == null)
                            completed = completed.copy(publicationYear = book.year)
                        if (book.series != null && existing.series == null)
                            completed = completed.copy(series = book.series, seriesIndex = book.seriesIndex)
                        var touched = completed != existing
                        if (touched) db.bookDao().update(completed)
                        // A newer catalogue file may carry the synopsis/tags the first one lacked: empty fields only.
                        if (book.synopsis.isNotBlank() && db.synopsisDao().byBook(existing.id) == null) {
                            db.synopsisDao().save(BookSynopsisEntity(existing.id, book.synopsis,
                                MetadataReconciler.IMPORTED_SYNOPSIS_PROVIDER, now, false))
                            touched = true
                        }
                        if (book.tags.any { it.isNotBlank() } && db.refsDao().tagNamesForBook(existing.id).isEmpty()) {
                            for (tag in book.tags.filter { it.isNotBlank() }.distinct())
                                db.refsDao().addBookTag(BookTagCrossRef(existing.id, names.tag(tag.trim())))
                            touched = true
                        }
                        if (genres.isNotEmpty()) {
                            val has = db.refsDao().categoryNamesForBook(existing.id).map { it.lowercase(Locale.ROOT) }.toHashSet()
                            for (genre in genres) if (genre.lowercase(Locale.ROOT) !in has) {
                                db.refsDao().addBookCategory(BookCategoryCrossRef(existing.id, names.category(genre)))
                                touched = true
                            }
                        }
                        if (touched) completedHere++
                        continue
                    }
                    val id = UUID.nameUUIDFromBytes(("bia-pc:" + book.hash).toByteArray()).toString()
                    db.bookDao().insert(BookEntity(id = id, title = book.title.ifBlank { book.file.substringBeforeLast('.') },
                        authors = book.authors.ifBlank { null }, format = BookFormat.valueOf(book.format),
                        fileName = book.file, localPath = "", contentHash = book.hash, sizeBytes = book.size,
                        addedAt = now, publicationYear = book.year, series = book.series, seriesIndex = book.seriesIndex))
                    if (book.synopsis.isNotBlank()) db.synopsisDao().save(BookSynopsisEntity(id, book.synopsis,
                        MetadataReconciler.IMPORTED_SYNOPSIS_PROVIDER, now, false))
                    for (tag in book.tags.filter { it.isNotBlank() }.distinct())
                        db.refsDao().addBookTag(BookTagCrossRef(id, names.tag(tag.trim())))
                    for (category in (book.categories.map { it.trim() } + genres).filter { it.isNotBlank() }
                            .distinctBy { it.lowercase(Locale.ROOT) })
                        db.refsDao().addBookCategory(BookCategoryCrossRef(id, names.category(category)))
                    added++
                    arrived += book.hash
                }
            }
        }
        local.beginTransaction()
        try {
            val values = ContentValues()
            for (book in books) {
                values.clear()
                values.put("hash", book.hash); values.put("dir", book.dir)
                values.put("file", book.file); values.put("size", book.size)
                if (book.shard != null) values.put("shard", book.shard) else values.putNull("shard")
                values.put("pack", packSha)
                local.insertWithOnConflict("entries", null, values, SQLiteDatabase.CONFLICT_REPLACE)
                if (book.cover != null) local.insertWithOnConflict("covers", null,
                    ContentValues().apply { put("hash", book.hash); put("jpeg", book.cover) }, SQLiteDatabase.CONFLICT_REPLACE)
            }
            local.insertWithOnConflict("applied", null, ContentValues().apply { put("pack", packSha) },
                SQLiteDatabase.CONFLICT_REPLACE)
            // Register of what another device added: only records new on this device, first sighting kept.
            if (device != null) for (hash in arrived) local.insertWithOnConflict("arrivals", null,
                ContentValues().apply { put("hash", hash); put("device", device); put("at", now) },
                SQLiteDatabase.CONFLICT_IGNORE)
            local.setTransactionSuccessful()
        } finally { local.endTransaction() }
        tally?.let { it.packs++; it.books += books.size; it.completed += completedHere }
        PerfLog.record("Paquete ${packSha.take(8)}: ${books.size} libros, $added nuevos, $completedHere completados en ${PerfLog.seconds(started)}")
        return added
    }

    // --------------------------------------------------------------- originals

    internal fun validDir(dir: String): Boolean =
        dir.isEmpty() || dir.split('/').let { parts -> parts.size <= 3 && parts.all { segmentPattern.matches(it) } }

    /** Document of a small folder (`_Libros/NN/MM`), walking and caching each level. */
    private fun folderDoc(context: Context, tree: Uri, dir: String): Doc {
        val local = index(context)
        var parentKey = ""
        var parent = Doc("", rootId(tree), -1, true)
        for (segment in dir.split('/')) {
            val key = if (parentKey.isEmpty()) segment else "$parentKey/$segment"
            parent = cachedDoc(local, "dir:$parentKey", segment)?.takeIf { it.directory }
                ?: (if (parentKey.isEmpty()) rootChild(context, tree, segment) else listFolder(context, tree, parentKey, parent)
                    .firstOrNull { it.name == segment })?.takeIf { it.directory }?.also {
                    if (parentKey.isEmpty()) saveDocs(local, "dir:", listOf(it))
                }
                ?: throw IOException("No se encuentra la carpeta «$key» en la biblioteca; espera a que Drive termine de subirla.")
            parentKey = key
        }
        return parent
    }

    private fun listFolder(context: Context, tree: Uri, key: String, folder: Doc): List<Doc> =
        children(context, tree, folder.documentId).also { saveDocs(index(context), "dir:$key", it) }

    /** Locate the original by exact name and size: its small folder, or the root (legacy). */
    private fun locate(context: Context, tree: Uri, book: BookEntity, fresh: Boolean = false): Doc {
        val local = index(context)
        val dir = local.rawQuery("SELECT dir FROM entries WHERE hash=?", arrayOf(book.contentHash))
            .use { if (it.moveToFirst()) it.getString(0) else "" }
        fun fits(doc: Doc?) = doc != null && !doc.directory && (doc.size < 0 || doc.size == book.sizeBytes)
        if (!fresh) cachedDoc(local, "dir:$dir", book.fileName)?.takeIf { fits(it) }?.let { return it }
        val found = if (dir.isEmpty()) rootChild(context, tree, book.fileName)
            else listFolder(context, tree, dir, folderDoc(context, tree, dir)).firstOrNull { it.name == book.fileName }
        return found?.takeIf { fits(it) }
            ?: throw IOException("No se encuentra el original «${book.fileName}» en la biblioteca; si se acaba de importar, espera a que Drive termine de subirlo.")
    }

    private fun copyOriginal(context: Context, book: BookEntity, target: File) {
        val tree = tree(context) ?: throw IOException("Conecta primero la carpeta de la biblioteca.")
        require(book.format != BookFormat.PDF) { "PDF histórico; no se descarga desde el lector." }
        val doc = locate(context, tree, book)
        try {
            verifiedCopy(open(context, tree, doc), target, book.contentHash, book.sizeBytes, book.sizeBytes)
        } catch (e: IOException) {
            // The cached document id may be stale (file moved or replaced): list again once.
            val fresh = locate(context, tree, book, fresh = true)
            if (fresh.documentId == doc.documentId) throw e
            verifiedCopy(open(context, tree, fresh), target, book.contentHash, book.sizeBytes, book.sizeBytes)
        }
    }

    /** SHA-256 and size verified copy of a library original (backup export, catalogue work). */
    internal fun copyVerified(context: Context, book: BookEntity, target: File) = copyOriginal(context, book, target)

    /**
     * The original is in the catalogue and listed, with its name and size, in
     * its library folder right now (fresh listing). Required before removing
     * the only local copy; bytes were verified when the book was published.
     */
    internal fun listed(context: Context, book: BookEntity): Boolean {
        val tree = tree(context) ?: return false
        if (!contains(context, book.contentHash)) return false
        return try { locate(context, tree, book, fresh = true); true }
        catch (e: InterruptedException) { throw e }
        catch (_: IOException) { false }
    }

    suspend fun fetchTemp(context: Context, book: BookEntity, onPhase: suspend (String) -> Unit = {}) =
        withContext(Dispatchers.IO) {
            onPhase("Descargando y verificando el original…")
            runInterruptible {
                TempReadingCache.publish(context.cacheDir, book.contentHash, book.sizeBytes) { part ->
                    copyOriginal(context, book, part)
                }
            }
        }

    suspend fun downloadBatch(context: Context, db: AppDatabase, hashes: List<String>,
                              onPhase: suspend (String) -> Unit = {},
                              onProgress: suspend (Int, Int, String) -> Unit = { _, _, _ -> }): SharedLibrary.DownloadResult =
        withContext(Dispatchers.IO) {
            val unique = hashes.distinct()
            var completed = 0
            val failures = mutableListOf<String>()
            val filesDir = context.filesDir
            for ((i, hash) in unique.withIndex()) {
                currentCoroutineContext().ensureActive()
                val book = db.bookDao().findByHash(hash)
                val title = book?.title ?: "Libro no encontrado"
                onProgress(i, unique.size, title)
                try {
                    requireNotNull(book) { "Libro no encontrado." }
                    if (!CentralCatalogue.local(book) || OriginalLinker(filesDir).sha256Hex(File(book.localPath)) != hash) {
                        val cached = TempReadingCache.cached(context.cacheDir, book)
                        val file = cached ?: File.createTempFile("pc-download-", ".tmp", context.cacheDir)
                        try {
                            if (cached == null) {
                                onPhase("Descargando y verificando el original…")
                                runInterruptible { copyOriginal(context, book, file) }
                            }
                            onPhase("Guardando el libro en el dispositivo…")
                            withContext(NonCancellable) {
                                val current = db.bookDao().findByHash(hash) ?: error("El libro ya no pertenece a la biblioteca.")
                                val linked = OriginalLinker(filesDir).link(file, listOf(current))
                                    ?: error("No se puede colocar el original en el dispositivo.")
                                check(db.bookDao().setLocalPath(linked.id, linked.contentHash, linked.localPath) == 1) {
                                    "El libro ya no pertenece a la biblioteca."
                                }
                            }
                            if (cached != null) TempReadingCache.retire(context.cacheDir, setOf(hash))
                        } finally { if (cached == null) file.delete() }
                    }
                    completed++
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { failures += title.take(80) + ": " + com.javierrb35.bibliotecaia.ui.UserMessage.of(e, "No se pudo descargar.") }
                onProgress(i + 1, unique.size, "")
            }
            SharedLibrary.changes.value += 1
            SharedLibrary.DownloadResult(completed, failures)
        }

    // ------------------------------------------------- books added on Android

    /** `_Libros/NN/MM`, the same layout as the Windows importer (64×64 folders). */
    internal fun shardDir(hash: String): String = "%s/%02d/%02d".format(Locale.ROOT, LIBROS,
        hash.substring(0, 2).toInt(16) shr 2, hash.substring(2, 4).toInt(16) shr 2)

    private fun pending(context: Context): Set<String> =
        prefs(context).getStringSet("pending_add", emptySet()).orEmpty().toSet()
    private fun setPending(context: Context, hashes: Set<String>) {
        check(prefs(context).edit().putStringSet("pending_add", hashes).commit()) { "No se pudo anotar la subida pendiente." }
    }
    private fun pendingWork(context: Context) = pending(context).isNotEmpty() || prefs(context).getBoolean("own_dirty", false)

    private fun createDoc(context: Context, tree: Uri, parentId: String, name: String, mime: String): Doc {
        val directory = mime == DIR_MIME
        testSource?.let { return it.create(parentId, name, directory) }
        val uri = DocumentsContract.createDocument(context.contentResolver,
            DocumentsContract.buildDocumentUriUsingTree(tree, parentId), mime, name)
            ?: throw IOException("Drive no permite crear «$name» en la biblioteca.")
        val actual = runCatching {
            context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()
        return Doc(actual ?: name, DocumentsContract.getDocumentId(uri), if (directory) -1L else 0L, directory)
    }

    private fun writeDoc(context: Context, tree: Uri, doc: Doc): java.io.OutputStream =
        testSource?.write(doc) ?: context.contentResolver.openOutputStream(
            DocumentsContract.buildDocumentUriUsingTree(tree, doc.documentId), "wt")
            ?: throw IOException("No se puede escribir «${doc.name}» en la biblioteca.")

    /** Only for a file this device has just created and failed to verify. */
    private fun discardCreated(context: Context, tree: Uri, doc: Doc) {
        runCatching {
            testSource?.delete(doc) ?: DocumentsContract.deleteDocument(context.contentResolver,
                DocumentsContract.buildDocumentUriUsingTree(tree, doc.documentId))
        }
    }

    private fun digest(input: InputStream, max: Long): Pair<String, Long> {
        val md = MessageDigest.getInstance("SHA-256")
        var count = 0L
        input.use { source ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException("Cancelado.")
                val n = source.read(buffer)
                if (n < 0) break
                count += n
                if (count > max) throw IOException("Archivo mayor de lo esperado.")
                md.update(buffer, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) } to count
    }

    private fun sameContent(context: Context, tree: Uri, doc: Doc, hash: String, size: Long): Boolean =
        digest(open(context, tree, doc), size) == (hash to size)

    private fun cacheDoc(local: SQLiteDatabase, parent: String, doc: Doc) {
        local.insertWithOnConflict("docs", null, ContentValues().apply {
            put("parent", parent); put("name", doc.name); put("docId", doc.documentId)
            put("size", doc.size); put("folder", if (doc.directory) 1 else 0)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /**
     * A root folder, created only when a complete listing proves it is absent
     * (a partial Drive listing throws instead, so a folder is never duplicated).
     */
    private fun ensureRootFolder(context: Context, tree: Uri, name: String): Doc {
        val local = index(context)
        cachedDoc(local, "dir:", name)?.takeIf { it.directory }?.let { return it }
        val found = rootChild(context, tree, name)
        if (found != null && !found.directory) throw IOException("«$name» existe en la biblioteca pero no es una carpeta.")
        return (found ?: createDoc(context, tree, rootId(tree), name, DIR_MIME)).also { cacheDoc(local, "dir:", it) }
    }

    /** `_Libros/NN/MM`, creating the small missing levels. */
    private fun ensureDir(context: Context, tree: Uri, dir: String): Doc {
        val local = index(context)
        val segments = dir.split('/')
        var parent = ensureRootFolder(context, tree, segments.first())
        var key = segments.first()
        for (segment in segments.drop(1)) {
            val child = "$key/$segment"
            parent = cachedDoc(local, "dir:$key", segment)?.takeIf { it.directory }
                ?: listFolder(context, tree, key, parent).firstOrNull { it.name == segment }?.also {
                    if (!it.directory) throw IOException("«$child» existe en la biblioteca pero no es una carpeta.")
                }
                ?: createDoc(context, tree, parent.documentId, segment, DIR_MIME).also { cacheDoc(local, "dir:$key", it) }
            key = child
        }
        return parent
    }

    private fun mime(format: BookFormat) = when (format) {
        BookFormat.EPUB -> "application/epub+zip"
        BookFormat.MOBI -> "application/x-mobipocket-ebook"
        BookFormat.PDF -> "application/pdf"
    }

    /**
     * Upload one verified local original to its small folder with its original
     * name. Never overwrites: an identical existing file is reused, another
     * file with the same name keeps it and this one becomes `Name (2).epub`.
     * The upload is read back and its SHA-256 and size checked.
     */
    private fun upload(context: Context, tree: Uri, book: BookEntity, source: File): Pair<String, String> {
        val dir = shardDir(book.contentHash)
        val folder = ensureDir(context, tree, dir)
        val listing = listFolder(context, tree, dir, folder)
        val ext = book.format.name.lowercase(Locale.ROOT)
        val original = if (SharedNamedOriginals.validName(book.fileName) &&
            book.fileName.substringAfterLast('.').lowercase(Locale.ROOT) == ext) book.fileName else {
            val stem = book.fileName.substringBeforeLast('.', book.fileName)
                .map { if (it == '/' || it == '\\' || it.isISOControl()) '_' else it }.joinToString("")
                .trim().trimStart('.').take(220).ifBlank { "Libro" }
            "$stem.$ext"
        }
        val candidates = listing.filter { !it.directory && (it.size < 0 || it.size == book.sizeBytes) &&
            it.name.lowercase(Locale.ROOT).endsWith(".$ext") }
            .sortedBy { if (it.name == original) 0 else 1 }
        for (doc in candidates) {
            val same = try { sameContent(context, tree, doc, book.contentHash, book.sizeBytes) }
                catch (e: InterruptedException) { throw e } catch (_: IOException) { false }
            if (same) return dir to doc.name
        }
        val used = listing.map { it.name.lowercase(Locale.ROOT) }.toHashSet()
        var name = original
        var attempt = 2
        while (name.lowercase(Locale.ROOT) in used) {
            name = original.substringBeforeLast('.').take(220) + " (" + attempt++ + ")." + ext
            if (attempt > 10_000) throw IOException("No hay un nombre libre para «$original».")
        }
        val doc = createDoc(context, tree, folder.documentId, name, mime(book.format))
        try {
            writeDoc(context, tree, doc).use { out -> source.inputStream().use { it.copyTo(out, 256 * 1024) } }
            if (!sameContent(context, tree, doc, book.contentHash, book.sizeBytes))
                throw IOException("El original subido no coincide con el del dispositivo.")
        } catch (e: Throwable) {
            discardCreated(context, tree, doc)
            throw e
        }
        cacheDoc(index(context), "dir:$dir", doc.copy(size = book.sizeBytes))
        return dir to doc.name
    }

    private suspend fun thumbnail(context: Context, book: BookEntity): ByteArray? = try {
        com.javierrb35.bibliotecaia.ui.BookCoverLoader.load(context, book)?.let { bitmap ->
            val scale = minOf(180f / bitmap.width, 270f / bitmap.height, 1f)
            val scaled = if (scale < 1f) android.graphics.Bitmap.createScaledBitmap(bitmap,
                maxOf(1, (bitmap.width * scale).toInt()), maxOf(1, (bitmap.height * scale).toInt()), true) else bitmap
            java.io.ByteArrayOutputStream().also { scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 65, it) }
                .toByteArray().takeIf { it.size in 1..MAX_OWN_COVER }
        }
    } catch (e: CancellationException) { throw e } catch (_: Exception) { null }

    private suspend fun entryJson(context: Context, db: AppDatabase, book: BookEntity, dir: String, name: String,
                                  cover: String? = null): String {
        val json = JSONObject().put("h", book.contentHash).put("s", book.sizeBytes).put("p", dir).put("n", name)
            .put("f", book.format.name).put("t", book.title.take(2000))
        book.authors?.takeIf { it.isNotBlank() }?.let { json.put("a", it.take(2000)) }
        db.synopsisDao().byBook(book.id)?.text?.takeIf { it.isNotBlank() }?.let { json.put("d", it.take(100_000)) }
        db.refsDao().tagNamesForBook(book.id).filter { it.isNotBlank() }.take(64)
            .takeIf { it.isNotEmpty() }?.let { json.put("g", org.json.JSONArray(it)) }
        db.refsDao().categoryNamesForBook(book.id).filter { it.isNotBlank() }.take(32)
            .takeIf { it.isNotEmpty() }?.let { json.put("c", org.json.JSONArray(it)) }
        val extended = org.json.JSONArray()
        (book.originalPublicationYear ?: book.publicationYear)?.let {
            extended.put(org.json.JSONArray().put("año de publicación").put(it.toString()))
        }
        book.series?.takeIf { it.isNotBlank() }?.let { series ->
            extended.put(org.json.JSONArray().put("serie").put(series))
            book.seriesIndex?.let { extended.put(org.json.JSONArray().put("número de serie").put(it.toString())) }
        }
        if (extended.length() > 0) json.put("x", extended)
        (cover ?: thumbnail(context, book)?.let { android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) })
            ?.let { json.put("cv64", it) }
        return json.toString()
    }

    private fun canonical(json: JSONObject): String =
        json.keys().asSequence().sorted().joinToString("\u0000") { it + "=" + json.get(it).toString() }

    /**
     * A book this device published is listed with the metadata it had at upload
     * time (the synopsis and subjects of an EPUB are filled in later). Complete
     * the empty fields from the local original's own metadata (never replacing
     * what the user wrote), then republish entries that changed. Only this
     * device's file is ever rewritten.
     */
    private suspend fun refreshOwnEntries(context: Context, db: AppDatabase, local: SQLiteDatabase): Boolean {
        val rows = local.rawQuery("SELECT hash, entry FROM own", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) } }
        var changed = false
        for ((hash, entry) in rows) {
            currentCoroutineContext().ensureActive()
            val book = db.bookDao().findByHash(hash) ?: continue // removed here: its published entry is kept
            completeFromOriginal(db, book)
            val old = runCatching { JSONObject(entry) }.getOrNull() ?: continue
            val fresh = JSONObject(entryJson(context, db, book, old.optString("p"), old.optString("n"),
                old.optString("cv64").ifBlank { null }))
            if (canonical(fresh) == canonical(old)) continue
            local.update("own", ContentValues().apply { put("entry", fresh.toString()) }, "hash=?", arrayOf(hash))
            changed = true
        }
        if (changed) check(prefs(context).edit().putBoolean("own_dirty", true).commit())
        return changed
    }

    /** Synopsis and subjects from the local EPUB/MOBI metadata, into empty fields only. */
    private suspend fun completeFromOriginal(db: AppDatabase, book: BookEntity) {
        val file = File(book.localPath)
        if (book.localPath.isBlank() || !file.isFile) return
        val hasSynopsis = db.synopsisDao().byBook(book.id)?.text?.isNotBlank() == true
        val hasTags = db.refsDao().tagNamesForBook(book.id).isNotEmpty()
        if (hasSynopsis && hasTags) return
        val rich = runInterruptible { com.javierrb35.bibliotecaia.importer.BookRichMetadataParser.parse(book.format, file) } ?: return
        db.withTransaction {
            if (!hasSynopsis && !rich.description.isNullOrBlank() && db.synopsisDao().byBook(book.id) == null)
                db.synopsisDao().save(BookSynopsisEntity(book.id, rich.description.trim().take(100_000),
                    MetadataReconciler.IMPORTED_SYNOPSIS_PROVIDER, System.currentTimeMillis(), false))
            val subjects = rich.tags.map { it.trim().take(512) }.filter { it.isNotBlank() }.distinctBy { it.lowercase(Locale.ROOT) }.take(64)
            if (!hasTags && subjects.isNotEmpty() && db.refsDao().tagNamesForBook(book.id).isEmpty()) {
                val names = Names(db).also { it.load() }
                for (tag in subjects) db.refsDao().addBookTag(BookTagCrossRef(book.id, names.tag(tag)))
            }
        }
    }

    /** This device has books to upload, or books it published whose entries may need completing. */
    internal fun needsPublish(context: Context): Boolean = pendingWork(context) ||
        index(context).rawQuery("SELECT 1 FROM own LIMIT 1", null).use { it.moveToFirst() }

    /**
     * Rewrite this device's catalogue file (every book it has added), verify it
     * and only then delete this device's previous files. Other devices' and
     * Windows' files are never touched.
     */
    private fun writeDeviceCatalogue(context: Context, tree: Uri) {
        val local = index(context)
        val id = DeviceIdentity.id(context)
        val folder = catalogueFolder(context, tree, refreshRoot = false)
            ?: ensureRootFolder(context, tree, FOLDER).also { prefs(context).edit().putString("folder_doc", it.documentId).apply() }
        val listing = children(context, tree, folder.documentId)
        val devices = listing.firstOrNull { it.name == DEVICES }?.also {
            if (!it.directory) throw IOException("«$FOLDER/$DEVICES» existe pero no es una carpeta.")
        } ?: createDoc(context, tree, folder.documentId, DEVICES, DIR_MIME)
        // Older versions wrote straight into `_Catalogo`; those files are this device's too.
        val mine = (listing + children(context, tree, devices.documentId)).mapNotNull { doc -> devicePattern.matchEntire(doc.name)
            ?.takeIf { it.groupValues[1] == id }?.let { it.groupValues[2].toLong() to doc } }
        val seq = maxOf(prefs(context).getLong("own_seq", 0L), mine.maxOfOrNull { it.first } ?: 0L) + 1
        val file = File(context.cacheDir, "pc-own-$seq.gz")
        try {
            java.util.zip.GZIPOutputStream(file.outputStream().buffered()).bufferedWriter(Charsets.UTF_8).use { w ->
                w.write("{\"version\":1,\"device\":\"$id\",\"books\":[")
                var first = true
                local.rawQuery("SELECT entry FROM own ORDER BY hash", null).use { c ->
                    while (c.moveToNext()) { if (!first) w.write(","); w.write(c.getString(0)); first = false }
                }
                w.write("]}")
            }
            if (file.length() > MAX_DEVICE) throw IOException("El catálogo de este dispositivo es demasiado grande.")
            val sha = digest(file.inputStream(), MAX_DEVICE).first
            val doc = createDoc(context, tree, devices.documentId, "bia-dispositivo-v1-$id-$seq-$sha.json.gz", "application/gzip")
            try {
                writeDoc(context, tree, doc).use { out -> file.inputStream().use { it.copyTo(out) } }
                if (!sameContent(context, tree, doc, sha, file.length()))
                    throw IOException("El catálogo de este dispositivo no se ha guardado íntegro.")
            } catch (e: Throwable) { discardCreated(context, tree, doc); throw e }
            check(prefs(context).edit().putLong("own_seq", seq).putBoolean("own_dirty", false).commit())
            for ((_, old) in mine) discardCreated(context, tree, old)
        } finally { file.delete() }
    }

    /**
     * Add books imported on this device to the shared library: upload the
     * verified original to `_Libros/NN/MM` and list it in this device's
     * catalogue file. Pending books are retried automatically on next refresh.
     */
    suspend fun publishLocal(context: Context, db: AppDatabase, selected: Set<String>): SharedLibrary.Result =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val app = context.applicationContext
                val tree = tree(app) ?: return@withLock SharedLibrary.Result(0,
                    listOf("Conecta primero la carpeta de la biblioteca."))
                val local = index(app)
                if (selected.isNotEmpty()) setPending(app, pending(app) + selected.filter { hashPattern.matches(it) })
                val errors = ArrayList<String>()
                var added = false
                for (hash in pending(app)) {
                    currentCoroutineContext().ensureActive()
                    val book = db.bookDao().findByHash(hash)
                    try {
                        val known = local.rawQuery("SELECT 1 FROM entries WHERE hash=?", arrayOf(hash)).use { it.moveToFirst() }
                        if (book != null && !known) {
                            val file = File(book.localPath)
                            require(book.localPath.isNotBlank() && file.isFile && file.length() == book.sizeBytes &&
                                OriginalLinker(app.filesDir).sha256Hex(file) == hash) { "Original local no íntegro." }
                            prefs(app).edit().putString("status", "Subiendo a la biblioteca: ${book.title.take(80)}…").apply()
                            val (dir, name) = runInterruptible { upload(app, tree, book, file) }
                            val entry = entryJson(app, db, book, dir, name)
                            local.beginTransaction()
                            try {
                                local.insertWithOnConflict("own", null, ContentValues().apply {
                                    put("hash", hash); put("entry", entry); put("seq", 0) }, SQLiteDatabase.CONFLICT_REPLACE)
                                local.insertWithOnConflict("entries", null, ContentValues().apply {
                                    put("hash", hash); put("dir", dir); put("file", name); put("size", book.sizeBytes)
                                    putNull("shard"); put("pack", "own") }, SQLiteDatabase.CONFLICT_REPLACE)
                                local.setTransactionSuccessful()
                            } finally { local.endTransaction() }
                            check(prefs(app).edit().putBoolean("own_dirty", true).commit())
                            added = true
                        }
                        setPending(app, pending(app) - hash)
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { errors += (book?.title ?: hash.take(12)).take(80) + ": " + com.javierrb35.bibliotecaia.ui.UserMessage.of(e, "No se pudo subir.") }
                }
                try { refreshOwnEntries(app, db, local) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { errors += "Fichas de este dispositivo: " + com.javierrb35.bibliotecaia.ui.UserMessage.of(e, "no se pudieron guardar.") }
                val rewrite = prefs(app).getBoolean("own_dirty", false)
                if (rewrite) {
                    try { runInterruptible { writeDeviceCatalogue(app, tree) } }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { errors += "Catálogo de este dispositivo: " + com.javierrb35.bibliotecaia.ui.UserMessage.of(e, "no se pudo guardar.") }
                }
                if (added) {
                    version++
                    cachedHashes = null
                    changes.value += 1
                    SharedLibrary.changes.value += 1
                }
                val confirmed = if (prefs(app).getBoolean("own_dirty", false)) emptySet()
                    else selected.intersect(hashes(app))
                // Leave the refresh's own status (and its warnings) alone when nothing was done here.
                if (added || rewrite || errors.isNotEmpty())
                    prefs(app).edit().putString("status", if (errors.isEmpty()) "Biblioteca: ${count(app)} libros."
                        else "Subida pendiente; se reintentará: " + errors.joinToString(" · ").take(600)).apply()
                SharedLibrary.Result(confirmed.size, errors)
            }
        }

    // --------------------------------------------------------- diagnosis

    /** Read-only report (copiable); [missing] rows can be recovered, [removed] only on explicit request. */
    data class Diagnosis(val text: String, val missing: Int, val removed: List<Pair<String, String>>)

    private data class EntryRow(val hash: String, val pack: String, val file: String)

    private fun inRoom(db: AppDatabase, hashes: List<String>): Set<String> {
        if (hashes.isEmpty()) return emptySet()
        val marks = hashes.joinToString(",") { "?" }
        return db.openHelper.readableDatabase.query("SELECT contentHash FROM books WHERE contentHash IN ($marks)",
            hashes.toTypedArray<Any>()).use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }
    }

    /** Catalogue entries without a Room row, by primary-key pages (never the whole catalogue in memory). */
    private fun missingInRoom(db: AppDatabase, local: SQLiteDatabase): List<EntryRow> {
        val missing = ArrayList<EntryRow>()
        var after = ""
        while (true) {
            val page = local.rawQuery("SELECT hash, pack, file FROM entries WHERE hash > ? ORDER BY hash LIMIT 500", arrayOf(after))
                .use { c -> buildList { while (c.moveToNext()) add(EntryRow(c.getString(0), c.getString(1), c.getString(2))) } }
            if (page.isEmpty()) break
            val present = inRoom(db, page.map { it.hash })
            page.filterTo(missing) { it.hash !in present }
            after = page.last().hash
        }
        return missing
    }

    private fun localOnlyCount(db: AppDatabase, local: SQLiteDatabase): Int {
        var count = 0
        var after = ""
        val room = db.openHelper.readableDatabase
        while (true) {
            val page = room.query("SELECT contentHash FROM books WHERE contentHash > ? ORDER BY contentHash LIMIT 500", arrayOf<Any>(after))
                .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
            if (page.isEmpty()) break
            val marks = page.joinToString(",") { "?" }
            val known = local.rawQuery("SELECT hash FROM entries WHERE hash IN ($marks)", page.toTypedArray())
                .use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }
            count += page.count { it !in known }
            after = page.last()
        }
        return count
    }

    private fun sourceOf(local: SQLiteDatabase, pack: String): String = when {
        pack == "own" -> "este dispositivo"
        pack.startsWith("d:") -> local.rawQuery("SELECT device, seq FROM device_files WHERE pack=?", arrayOf(pack)).use { c ->
            if (c.moveToFirst()) "dispositivo ${c.getString(0).take(5)} n.º ${c.getLong(1)}" else "dispositivo (archivo ${pack.drop(2).take(8)})" }
        else -> "Windows (paquete ${pack.take(8)})"
    }

    /**
     * What this device sees and has, for the owner to copy: the catalogue files
     * Drive lists, the local index, Room and, for each search term, every
     * matching book with where it stands. Reads only; changes nothing.
     */
    suspend fun diagnose(context: Context, db: AppDatabase, terms: List<String>): Diagnosis = withContext(Dispatchers.IO) {
        mutex.withLock {
            val app = context.applicationContext
            val local = index(app)
            val own = DeviceIdentity.id(app)
            val out = StringBuilder()
            fun line(text: String) { out.append(text).append('\n') }
            fun yes(value: Boolean?) = when (value) { true -> "sí"; false -> "no"; null -> "—" }
            line("Diagnóstico del catálogo · BibliotecaAI ${com.javierrb35.bibliotecaia.BuildConfig.VERSION_NAME}")
            line("Este dispositivo: ${own.take(5)}")
            val tree = tree(app)
            if (tree == null) line("Sin carpeta de biblioteca conectada.") else try {
                val folder = catalogueFolder(app, tree, refreshRoot = true)
                if (folder == null) line("Drive no muestra la carpeta $FOLDER en la biblioteca conectada.") else {
                    val listing = children(app, tree, folder.documentId)
                    val pointers = listing.mapNotNull { pointerPattern.matchEntire(it.name)?.groupValues?.get(1)?.toLong() }.sorted()
                    val dir = listing.firstOrNull { it.name == DEVICES && it.directory }
                    line("$FOLDER según Drive: ${listing.size} elementos (${listing.count { packPattern.matches(it.name) }} paquetes, " +
                        "${listing.count { shardPattern.matches(it.name) }} archivos de portadas, ${pointers.size} punteros, " +
                        (if (dir != null) "carpeta $DEVICES visible)" else "SIN carpeta $DEVICES)"))
                    if (listing.size >= 200) line("Aviso: Drive en Android enumera como máximo 200 elementos por carpeta; con 200 o más puede ocultar alguno.")
                    line("Punteros de Windows visibles: ${pointers.joinToString(", ").ifEmpty { "ninguno" }}; aplicado: " +
                        (pointer(app)?.let { pointerPattern.matchEntire(it)?.groupValues?.get(1) } ?: "ninguno"))
                    val sub = dir?.let { children(app, tree, it.documentId) }.orEmpty()
                    val files = (listing.map { it to FOLDER } + sub.map { it to "$FOLDER/$DEVICES" }).mapNotNull { (doc, where) ->
                        devicePattern.matchEntire(doc.name)?.let { m -> Triple(m, doc, where) } }
                    line("Catálogos de dispositivos visibles: ${files.size}")
                    for ((m, _, where) in files.sortedWith(compareBy({ it.first.groupValues[1] }, { it.first.groupValues[2].toLong() }))) {
                        val device = m.groupValues[1]
                        val state = when {
                            device == own -> "propio (no se lee)"
                            applied(local, "d:" + m.groupValues[3]) -> "leído"
                            else -> "SIN LEER"
                        }
                        line("· ${device.take(5)} n.º ${m.groupValues[2]} (huella ${m.groupValues[3].take(8)}) en $where: $state")
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { line("No se pudo listar la biblioteca: ${describe(e)}") }

            val bySource = local.rawQuery("SELECT CASE WHEN pack='own' THEN 2 WHEN pack LIKE 'd:%' THEN 1 ELSE 0 END, count(*) " +
                "FROM entries GROUP BY 1", null).use { c -> buildMap { while (c.moveToNext()) put(c.getInt(0), c.getInt(1)) } }
            line("Índice local del catálogo: ${bySource.values.sum()} libros (Windows ${bySource[0] ?: 0}, " +
                "otros dispositivos ${bySource[1] ?: 0}, este dispositivo ${bySource[2] ?: 0})")
            local.rawQuery("SELECT e.pack, count(*) FROM entries e WHERE e.pack LIKE 'd:%' GROUP BY e.pack", null).use { c ->
                while (c.moveToNext()) line("· ${sourceOf(local, c.getString(0))}: ${c.getInt(1)} libros") }
            val roomTotal = db.openHelper.readableDatabase.query("SELECT count(*) FROM books").use { it.moveToFirst(); it.getInt(0) }
            line("Fichas en este dispositivo: $roomTotal")
            val deleted = db.backupDao().deletedBooksAll().map { it.contentHash }.toHashSet()
            val missing = missingInRoom(db, local)
            val (removed, lost) = missing.partition { it.hash in deleted }
            line("En el catálogo sin ficha aquí: ${missing.size} (quitados por ti: ${removed.size}; sin ficha: ${lost.size})")
            for (row in lost.take(20)) line("· sin ficha: ${row.hash.take(8)} · ${row.file.take(80)} · ${sourceOf(local, row.pack)}")
            for (row in removed.take(20)) line("· quitado: ${row.hash.take(8)} · ${row.file.take(80)} · ${sourceOf(local, row.pack)}")
            line("Fichas que no están en el catálogo compartido (solo de este dispositivo): ${localOnlyCount(db, local)}")

            for (term in terms.map { it.trim() }.filter { it.length >= 2 }.take(10)) {
                val like = "%" + term.replace("\\", "").replace("%", "") + "%"
                val hashes = LinkedHashSet<String>()
                db.openHelper.readableDatabase.query("SELECT contentHash FROM books WHERE title LIKE ? OR authors LIKE ? OR fileName LIKE ? LIMIT 20",
                    arrayOf<Any>(like, like, like)).use { c -> while (c.moveToNext()) hashes += c.getString(0) }
                local.rawQuery("SELECT hash FROM entries WHERE file LIKE ? OR hash LIKE ? LIMIT 20",
                    arrayOf(like, term.lowercase(Locale.ROOT) + "%")).use { c -> while (c.moveToNext()) hashes += c.getString(0) }
                line("Búsqueda «$term»: ${hashes.size} resultado(s)")
                for (hash in hashes) {
                    val entry = local.rawQuery("SELECT pack, file FROM entries WHERE hash=?", arrayOf(hash))
                        .use { if (it.moveToFirst()) it.getString(0) to it.getString(1) else null }
                    val book = db.bookDao().findByHash(hash)
                    val ownRow = local.rawQuery("SELECT 1 FROM own WHERE hash=?", arrayOf(hash)).use { it.moveToFirst() }
                    line("· ${hash.take(8)} · ${(book?.title ?: entry?.second ?: "").take(80)} · ${book?.authors.orEmpty().take(60)}" +
                        " · origen: ${entry?.let { sourceOf(local, it.first) } ?: "—"} · leído: ${yes(entry?.let { applied(local, it.first) || it.first == "own" })}" +
                        " · propio: ${yes(ownRow)} · índice del catálogo: ${yes(entry != null)} · ficha: ${yes(book != null)}" +
                        " · quitado: ${yes(hash in deleted)} · índice de búsqueda: ${yes(book?.let { LibraryIndex.indexed(db, it.id) })}")
                }
            }
            Diagnosis(out.toString().trimEnd(), lost.size, removed.map { it.hash to it.file })
        }
    }

    /**
     * Recover the books listed in the catalogue that have no record here: their
     * packs or device files are read again (Room rows are only added, never
     * replaced). Books the user removed stay removed unless listed in [restore].
     * Originals are not downloaded.
     */
    suspend fun recoverMissing(context: Context, db: AppDatabase, restore: Set<String>): Outcome {
        val app = context.applicationContext
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val local = index(app)
                restore.filter { hashPattern.matches(it) }.chunked(500).forEach { db.backupDao().forgetDeletedBooks(it) }
                val deleted = db.backupDao().deletedBooksAll().map { it.contentHash }.toHashSet()
                val missing = missingInRoom(db, local).filter { it.hash !in deleted }
                val packs = missing.map { it.pack }.toSet()
                PerfLog.record("Catálogo: recuperación de ${missing.size} fichas en ${packs.size} fuentes" +
                    (if (restore.isNotEmpty()) " (${restore.size} quitados vuelven a mostrarse)" else ""))
                for (pack in packs - "own") local.delete("applied", "pack=?", arrayOf(pack))
                if (packs.any { it != "own" && !it.startsWith("d:") }) prefs(app).edit().remove("pointer").commit()
                val ownHashes = missing.filter { it.pack == "own" }.map { it.hash }.toSet()
                if (ownHashes.isNotEmpty()) {
                    val file = File(app.cacheDir, "pc-own-recover.gz")
                    try {
                        java.util.zip.GZIPOutputStream(file.outputStream().buffered()).bufferedWriter(Charsets.UTF_8).use { w ->
                            w.write("{\"version\":1,\"books\":[")
                            var first = true
                            local.rawQuery("SELECT hash, entry FROM own", null).use { c ->
                                while (c.moveToNext()) if (c.getString(0) in ownHashes) {
                                    if (!first) w.write(","); w.write(c.getString(1)); first = false
                                }
                            }
                            w.write("]}")
                        }
                        apply(app, db, local, "own", file, deleted, Names(db), null)
                        local.delete("applied", "pack='own'", null)
                    } finally { file.delete() }
                }
            }
        }
        return refresh(app, db)
    }

    // ------------------------------------------------------------------ covers

    /** Thumbnail from the cover shard of this book (downloaded once, LRU cache). */
    fun readCover(context: Context, hash: String): ByteArray? {
        if (!active(context) || !hashPattern.matches(hash)) return null
        val local = index(context)
        local.rawQuery("SELECT jpeg FROM covers WHERE hash=?", arrayOf(hash)).use { c ->
            if (c.moveToFirst()) return c.getBlob(0)
        }
        val shard = local.rawQuery("SELECT s.name, s.sha, s.bytes FROM entries e JOIN shards s ON s.n = e.shard WHERE e.hash=?",
            arrayOf(hash)).use { c -> if (c.moveToFirst()) Triple(c.getString(0), c.getString(1), c.getLong(2)) else null }
            ?: return null
        val dir = File(context.cacheDir, "pc-covers").apply { mkdirs() }
        val file = File(dir, shard.second + ".zip")
        // Un cerrojo por paquete: descargar uno desde Drive no detiene las
        // carátulas de los paquetes que ya están en el dispositivo.
        synchronized(shardLocks.computeIfAbsent(shard.second) { Any() }) {
            if (!(file.isFile && file.length() == shard.third)) {
                val tree = tree(context) ?: return null
                val doc = cachedDoc(local, "catalogue", shard.first) ?: return null
                val part = File(dir, shard.second + ".part")
                verifiedCopy(open(context, tree, doc), part, shard.second, shard.third, MAX_SHARD)
                if (!part.renameTo(file)) { part.delete(); return null }
                synchronized(coverLock) { trimCovers(dir) }
            }
            file.setLastModified(System.currentTimeMillis())
        }
        return ZipFile(file).use { zip ->
            val entry = zip.getEntry("$hash.jpg") ?: return null
            if (entry.size !in 1..MAX_COVER) return null
            zip.getInputStream(entry).use { it.readBytes() }
        }
    }

    private fun trimCovers(dir: File) {
        val files = dir.listFiles().orEmpty().filter { it.name.endsWith(".zip") }
        var total = files.sumOf { it.length() }
        for (file in files.sortedBy { it.lastModified() }) {
            if (total <= COVER_CACHE_BYTES) break
            val size = file.length()
            if (file.delete()) total -= size
        }
    }
}
