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
    private val segmentPattern = Regex("[A-Za-z0-9_]{1,32}")
    private const val PREFS = "pc_catalogue_v2"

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

    /** v2 (subfolders): a fresh index; the books already in Room are kept. */
    private class Index(context: Context) : SQLiteOpenHelper(context.applicationContext, "pc_catalogue_v2.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE entries(hash TEXT PRIMARY KEY, dir TEXT NOT NULL, file TEXT NOT NULL, size INTEGER NOT NULL, shard INTEGER, pack TEXT NOT NULL)")
            db.execSQL("CREATE TABLE shards(n INTEGER PRIMARY KEY, name TEXT NOT NULL, sha TEXT NOT NULL, bytes INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE docs(parent TEXT NOT NULL, name TEXT NOT NULL, docId TEXT NOT NULL, size INTEGER NOT NULL, folder INTEGER NOT NULL, PRIMARY KEY(parent, name))")
            db.execSQL("CREATE TABLE applied(pack TEXT PRIMARY KEY)")
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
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

    private data class PackBook(val hash: String, val size: Long, val dir: String, val file: String, val format: String,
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
        var h = ""; var s = -1L; var p = ""; var n = ""; var f = ""; var t = ""; var a = ""; var d = ""
        val g = ArrayList<String>(); val c = ArrayList<String>(); var cv: Int? = null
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
                else -> r.skipValue()
            }
        }
        r.endObject()
        return PackBook(h, s, p, n, f, t.take(2000), a.take(2000), d.take(100_000), g.take(64), c.take(32), cv)
    }

    private suspend fun apply(context: Context, db: AppDatabase, local: SQLiteDatabase, packSha: String,
                              file: File, deleted: Set<String>, names: Names): Int {
        val books = ArrayList<PackBook>()
        readPack(file) { book ->
            if (hashPattern.matches(book.hash) && book.size > 0 && SharedNamedOriginals.validName(book.file) &&
                validDir(book.dir) &&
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
                values.put("hash", book.hash); values.put("dir", book.dir)
                values.put("file", book.file); values.put("size", book.size)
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
