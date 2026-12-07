package com.javierrb35.bibliotecaia.sync

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.provider.DocumentsContract
import android.util.JsonReader
import androidx.room.withTransaction
import com.javierrb35.bibliotecaia.backup.CentralCatalogue
import com.javierrb35.bibliotecaia.backup.MetadataReconciler
import com.javierrb35.bibliotecaia.backup.OriginalLinker
import com.javierrb35.bibliotecaia.backup.TempReadingCache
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
 * in `_Catalogo/` (few large immutable files); this device reads it, adds the
 * books to its own Room as not downloaded, and downloads an original only when
 * asked, verifying SHA-256 and size. Nothing is ever written to the library.
 * Personal data (positions, notes, categories, collections…) stays local.
 */
internal object PcCatalogue {
    const val FOLDER = "_Catalogo"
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
    private const val PREFS = "pc_catalogue_v1"

    val changes = MutableStateFlow(0)
    private val mutex = Mutex()
    private val coverLock = Any()
    @Volatile private var cachedHashes: Pair<String, Set<String>>? = null

    data class Doc(val name: String, val documentId: String, val size: Long, val directory: Boolean)
    data class Outcome(val pointer: String?, val books: Int, val added: Int)

    // ------------------------------------------------------------------ SAF

    /** Test seam: a plain directory tree standing in for the SAF provider. */
    internal interface Source {
        val rootId: String
        fun children(parentId: String): List<Doc>
        fun open(doc: Doc): InputStream
    }
    @Volatile internal var testSource: Source? = null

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

    private class Index(context: Context) : SQLiteOpenHelper(context.applicationContext, "pc_catalogue.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE entries(hash TEXT PRIMARY KEY, file TEXT NOT NULL, size INTEGER NOT NULL, shard INTEGER, pack TEXT NOT NULL)")
            db.execSQL("CREATE TABLE shards(n INTEGER PRIMARY KEY, name TEXT NOT NULL, sha TEXT NOT NULL, bytes INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE docs(parent TEXT NOT NULL, name TEXT NOT NULL, docId TEXT NOT NULL, size INTEGER NOT NULL, PRIMARY KEY(parent, name))")
            db.execSQL("CREATE TABLE applied(pack TEXT PRIMARY KEY)")
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    @Volatile private var index: Index? = null
    private fun index(context: Context): SQLiteDatabase =
        (index ?: synchronized(this) { index ?: Index(context).also { index = it } }).writableDatabase

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun pointer(context: Context): String? = prefs(context).getString("pointer", null)
    fun status(context: Context): String = prefs(context).getString("status", "") .orEmpty()
    fun active(context: Context): Boolean =
        SharedLibrary.SYNC_DISABLED && (testSource != null || SharedLibrary.configured(context))

    /** Test/reset only: forget the local catalogue index (Room is untouched). */
    internal fun resetForTest(context: Context) {
        index(context).apply { delete("entries", null, null); delete("shards", null, null)
            delete("docs", null, null); delete("applied", null, null) }
        prefs(context).edit().clear().apply()
        cachedHashes = null
    }

    /** Catalogue hashes ("Biblioteca completa"); cached per published pointer. */
    fun hashes(context: Context): Set<String> {
        val key = pointer(context) ?: return emptySet()
        cachedHashes?.let { if (it.first == key) return it.second }
        val set = HashSet<String>()
        index(context).rawQuery("SELECT hash FROM entries", null).use { c -> while (c.moveToNext()) set += c.getString(0) }
        cachedHashes = key to set
        return set
    }

    private fun saveDocs(db: SQLiteDatabase, parent: String, docs: List<Doc>) {
        db.beginTransaction()
        try {
            db.delete("docs", "parent=?", arrayOf(parent))
            val values = ContentValues()
            for (doc in docs) {
                if (doc.directory) continue
                values.clear()
                values.put("parent", parent); values.put("name", doc.name)
                values.put("docId", doc.documentId); values.put("size", doc.size)
                db.insertWithOnConflict("docs", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    private fun cachedDoc(db: SQLiteDatabase, parent: String, name: String): Doc? =
        db.rawQuery("SELECT docId, size FROM docs WHERE parent=? AND name=?", arrayOf(parent, name)).use { c ->
            if (c.moveToFirst()) Doc(name, c.getString(0), c.getLong(1), false) else null
        }

    private fun rootDocs(context: Context, tree: Uri): Pair<String, List<Doc>> {
        val root = rootId(tree)
        val docs = children(context, tree, root)
        saveDocs(index(context), "root", docs)
        return root to docs
    }

    private fun catalogueFolder(context: Context, tree: Uri, refreshRoot: Boolean): Doc? {
        val saved = prefs(context).getString("folder_doc", null)
        if (saved != null && !refreshRoot) return Doc(FOLDER, saved, -1, true)
        val (_, docs) = rootDocs(context, tree)
        val folder = docs.firstOrNull { it.directory && it.name == FOLDER } ?: return null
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
            try { refresh(app, AppDatabase.get(app)) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { prefs(app).edit().putString("status", "Catálogo no actualizado: " + (e.message ?: "error")).apply() }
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
            val pointers = listing.mapNotNull { doc ->
                pointerPattern.matchEntire(doc.name)?.let { it.groupValues[1].toLong() to doc }
            }.sortedByDescending { it.first }
            var chosen: Pair<Doc, JSONObject>? = null
            for ((_, doc) in pointers) {
                if (doc.name == pointer(app)) return@withLock Outcome(doc.name, hashes(app).size, 0)
                try {
                    val bytes = readBounded(app, tree, doc, MAX_POINTER)
                    val expected = pointerPattern.matchEntire(doc.name)!!.groupValues[2]
                    if (sha256(bytes) != expected) continue
                    chosen = doc to JSONObject(String(bytes, Charsets.UTF_8))
                    break
                } catch (e: CancellationException) { throw e } catch (_: Exception) { continue }
            }
            val (pointerDoc, json) = chosen ?: return@withLock Outcome(null, 0, 0).also {
                prefs(app).edit().putString("status", "Catálogo de Windows no disponible todavía; espera a que Drive termine de subirlo.").apply()
            }
            require(json.getInt("version") == 1) { "Versión de catálogo no compatible." }
            val packs = json.getJSONArray("packs")
            val current = HashSet<String>()
            var added = 0
            val deleted = db.backupDao().deletedBooksAll().map { it.contentHash }.toHashSet()
            val names = Names(db)
            for (i in 0 until packs.length()) {
                currentCoroutineContext().ensureActive()
                val pack = packs.getJSONObject(i)
                val name = pack.getString("name")
                val sha = requireNotNull(packPattern.matchEntire(name)).groupValues[1]
                require(sha == pack.getString("sha256"))
                current += sha
                val already = local.rawQuery("SELECT 1 FROM applied WHERE pack=?", arrayOf(sha)).use { it.moveToFirst() }
                if (already) continue
                val doc = byName[name] ?: throw IOException("Falta un paquete del catálogo; espera a que Drive termine de subirlo.")
                val file = File(app.cacheDir, "pc-pack-$sha.gz")
                try {
                    runInterruptible { verifiedCopy(open(app, tree, doc), file, sha, pack.getLong("bytes"), MAX_PACK) }
                    added += apply(app, db, local, sha, file, deleted, names)
                } finally { file.delete() }
                prefs(app).edit().putString("status", "Actualizando catálogo: ${i + 1}/${packs.length()} paquetes…").apply()
            }
            // Forget entries of packs that are no longer published (replaced last pack).
            local.beginTransaction()
            try {
                val keep = current.joinToString(",") { "'$it'" }
                local.execSQL(if (keep.isEmpty()) "DELETE FROM entries" else "DELETE FROM entries WHERE pack NOT IN ($keep)")
                local.execSQL(if (keep.isEmpty()) "DELETE FROM applied" else "DELETE FROM applied WHERE pack NOT IN ($keep)")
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
            cachedHashes = null
            prefs(app).edit().putString("pointer", pointerDoc.name)
                .putString("status", "Catálogo de Windows: ${json.getInt("books")} libros.").apply()
            changes.value += 1
            SharedLibrary.changes.value += 1
            SharedLibrary.coverChanges.value += 1
            Outcome(pointerDoc.name, hashes(app).size, added)
        }
    }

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

    private data class PackBook(val hash: String, val size: Long, val file: String, val format: String,
                                val title: String, val authors: String, val synopsis: String,
                                val tags: List<String>, val categories: List<String>, val shard: Int?)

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
        var h = ""; var s = -1L; var n = ""; var f = ""; var t = ""; var a = ""; var d = ""
        val g = ArrayList<String>(); val c = ArrayList<String>(); var cv: Int? = null
        fun strings(into: MutableList<String>) { r.beginArray(); while (r.hasNext()) into += r.nextString().take(512); r.endArray() }
        r.beginObject()
        while (r.hasNext()) {
            when (r.nextName()) {
                "h" -> h = r.nextString()
                "s" -> s = r.nextLong()
                "n" -> n = r.nextString()
                "f" -> f = r.nextString()
                "t" -> t = r.nextString()
                "a" -> a = r.nextString()
                "d" -> d = r.nextString()
                "g" -> strings(g)
                "c" -> strings(c)
                "cv" -> cv = r.nextInt()
                else -> r.skipValue()
            }
        }
        r.endObject()
        return PackBook(h, s, n, f, t.take(2000), a.take(2000), d.take(100_000), g.take(64), c.take(32), cv)
    }

    private suspend fun apply(context: Context, db: AppDatabase, local: SQLiteDatabase, packSha: String,
                              file: File, deleted: Set<String>, names: Names): Int {
        val books = ArrayList<PackBook>()
        readPack(file) { book ->
            if (hashPattern.matches(book.hash) && book.size > 0 && SharedNamedOriginals.validName(book.file) &&
                book.format in setOf("EPUB", "MOBI")) books += book
        }
        var added = 0
        val now = System.currentTimeMillis()
        for (chunk in books.chunked(500)) {
            currentCoroutineContext().ensureActive()
            db.withTransaction {
                names.load()
                for (book in chunk) {
                    if (book.hash in deleted || db.bookDao().findByHash(book.hash) != null) continue
                    val id = UUID.nameUUIDFromBytes(("bia-pc:" + book.hash).toByteArray()).toString()
                    db.bookDao().insert(BookEntity(id = id, title = book.title.ifBlank { book.file.substringBeforeLast('.') },
                        authors = book.authors.ifBlank { null }, format = BookFormat.valueOf(book.format),
                        fileName = book.file, localPath = "", contentHash = book.hash, sizeBytes = book.size,
                        addedAt = now))
                    if (book.synopsis.isNotBlank()) db.synopsisDao().save(BookSynopsisEntity(id, book.synopsis,
                        MetadataReconciler.IMPORTED_SYNOPSIS_PROVIDER, now, false))
                    for (tag in book.tags.filter { it.isNotBlank() }.distinct())
                        db.refsDao().addBookTag(BookTagCrossRef(id, names.tag(tag.trim())))
                    for (category in book.categories.filter { it.isNotBlank() }.distinct())
                        db.refsDao().addBookCategory(BookCategoryCrossRef(id, names.category(category.trim())))
                    added++
                }
            }
        }
        local.beginTransaction()
        try {
            val values = ContentValues()
            for (book in books) {
                values.clear()
                values.put("hash", book.hash); values.put("file", book.file); values.put("size", book.size)
                if (book.shard != null) values.put("shard", book.shard) else values.putNull("shard")
                values.put("pack", packSha)
                local.insertWithOnConflict("entries", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            }
            local.insertWithOnConflict("applied", null, ContentValues().apply { put("pack", packSha) },
                SQLiteDatabase.CONFLICT_REPLACE)
            local.setTransactionSuccessful()
        } finally { local.endTransaction() }
        return added
    }

    // --------------------------------------------------------------- originals

    /** Locate the original by its exact name and size in the library root. */
    private fun locate(context: Context, tree: Uri, book: BookEntity): Doc {
        val local = index(context)
        cachedDoc(local, "root", book.fileName)?.takeIf { it.size < 0 || it.size == book.sizeBytes }?.let { return it }
        val (_, docs) = rootDocs(context, tree)
        return docs.firstOrNull { !it.directory && it.name == book.fileName && (it.size < 0 || it.size == book.sizeBytes) }
            ?: throw IOException("No se encuentra el original «${book.fileName}» en la biblioteca.")
    }

    private fun copyOriginal(context: Context, book: BookEntity, target: File) {
        val tree = tree(context) ?: throw IOException("Conecta primero la carpeta de la biblioteca.")
        require(book.format != BookFormat.PDF) { "PDF histórico; no se descarga desde el lector." }
        val doc = locate(context, tree, book)
        try {
            verifiedCopy(open(context, tree, doc), target, book.contentHash, book.sizeBytes, book.sizeBytes)
        } catch (e: IOException) {
            // The cached document id may be stale (file replaced): list again once.
            index(context).delete("docs", "parent='root' AND name=?", arrayOf(book.fileName))
            val fresh = locate(context, tree, book)
            if (fresh.documentId == doc.documentId) throw e
            verifiedCopy(open(context, tree, fresh), target, book.contentHash, book.sizeBytes, book.sizeBytes)
        }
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
                catch (e: Exception) { failures += title.take(80) + ": " + (e.message ?: "No se pudo descargar.") }
                onProgress(i + 1, unique.size, "")
            }
            SharedLibrary.changes.value += 1
            SharedLibrary.DownloadResult(completed, failures)
        }

    // ------------------------------------------------------------------ covers

    /** Thumbnail from the cover shard of this book (downloaded once, LRU cache). */
    fun readCover(context: Context, hash: String): ByteArray? {
        if (!active(context) || !hashPattern.matches(hash)) return null
        val local = index(context)
        val shard = local.rawQuery("SELECT s.name, s.sha, s.bytes FROM entries e JOIN shards s ON s.n = e.shard WHERE e.hash=?",
            arrayOf(hash)).use { c -> if (c.moveToFirst()) Triple(c.getString(0), c.getString(1), c.getLong(2)) else null }
            ?: return null
        val dir = File(context.cacheDir, "pc-covers").apply { mkdirs() }
        val file = File(dir, shard.second + ".zip")
        synchronized(coverLock) {
            if (!(file.isFile && file.length() == shard.third)) {
                val tree = tree(context) ?: return null
                val doc = cachedDoc(local, "catalogue", shard.first) ?: return null
                val part = File(dir, shard.second + ".part")
                verifiedCopy(open(context, tree, doc), part, shard.second, shard.third, MAX_SHARD)
                if (!part.renameTo(file)) { part.delete(); return null }
                trimCovers(dir)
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
