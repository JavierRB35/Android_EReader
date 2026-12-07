package com.javierrb35.bibliotecaia.backup

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.javierrb35.bibliotecaia.backup.CataloguePages.Section
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.BookEntity
import com.javierrb35.bibliotecaia.data.CategoryEntity
import com.javierrb35.bibliotecaia.data.TagEntity
import java.io.Closeable
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

/** Private disposable identity index, never a second library or a remote coordinator. */
internal class CatalogueIdentityIndex private constructor(private val file: File,
                                                         private val index: SQLiteDatabase) : Closeable {
    private data class BookIdentity(val id: String, val hash: String, val addedAt: Long)
    private fun Cursor.nullable(column: Int): String? = if (isNull(column)) null else getString(column)

    fun beginPlan() = index.beginTransaction()
    fun finishPlan(success: Boolean) {
        try { if (success) index.setTransactionSuccessful() } finally { index.endTransaction() }
    }

    private fun schema() {
        index.execSQL("PRAGMA cache_size=-4096")
        index.execSQL("PRAGMA temp_store=FILE")
        index.execSQL("CREATE TABLE source_books(id TEXT PRIMARY KEY, hash TEXT NOT NULL UNIQUE, added INTEGER NOT NULL, size INTEGER NOT NULL, target TEXT, excluded INTEGER NOT NULL DEFAULT 0)")
        index.execSQL("CREATE TABLE source_categories(id TEXT PRIMARY KEY, name TEXT NOT NULL, parent TEXT, target TEXT)")
        index.execSQL("CREATE TABLE source_tags(id TEXT PRIMARY KEY, name TEXT NOT NULL, target TEXT)")
        index.execSQL("CREATE TABLE source_notes(id TEXT PRIMARY KEY, book_id TEXT, excluded INTEGER NOT NULL DEFAULT 0)")
        index.execSQL("CREATE INDEX notes_book ON source_notes(book_id)")
        index.execSQL("CREATE TABLE existing_categories(id TEXT PRIMARY KEY, name TEXT NOT NULL, parent TEXT, norm TEXT NOT NULL, ordinal INTEGER NOT NULL)")
        index.execSQL("CREATE INDEX category_normal ON existing_categories(norm,parent,ordinal)")
        index.execSQL("CREATE TABLE existing_tags(id TEXT PRIMARY KEY, name TEXT NOT NULL, norm TEXT NOT NULL, ordinal INTEGER NOT NULL)")
        index.execSQL("CREATE INDEX tag_normal ON existing_tags(norm,ordinal)")
        index.execSQL("CREATE TABLE removals(id TEXT PRIMARY KEY, metadata TEXT NOT NULL, path TEXT NOT NULL)")
    }

    private fun collect(snapshot: LibrarySnapshot) {
        snapshot.books.forEach { book ->
            require(book.contentHash.matches(HASH)) { "Catálogo con identidad SHA-256 no válida." }
            index.execSQL("INSERT INTO source_books(id,hash,added,size) VALUES(?,?,?,?)", arrayOf(book.id, book.contentHash, book.addedAt, book.sizeBytes))
        }
        snapshot.categories.forEach {
            index.execSQL("INSERT INTO source_categories(id,name,parent) VALUES(?,?,?)", arrayOf(it.id, it.name, it.parentId))
        }
        snapshot.tags.forEach { index.execSQL("INSERT INTO source_tags(id,name) VALUES(?,?)", arrayOf(it.id, it.name)) }
        snapshot.annotations.forEach {
            index.execSQL("INSERT INTO source_notes(id,book_id) VALUES(?,?)", arrayOf(it.id, it.bookId))
        }
    }

    private fun validateReceipts(rows: List<CataloguePages.Row>) {
        val receipts = rows.map(CatalogueReceiptCodec::decode)
        val hashes = receipts.map { it.hash }.distinct()
        val sizes = HashMap<String, Long>()
        val placeholders = hashes.joinToString(",") { "?" }
        index.rawQuery("SELECT hash,size FROM source_books WHERE hash IN ($placeholders)",
            hashes.toTypedArray()).use { cursor ->
            while (cursor.moveToNext()) sizes[cursor.getString(0)] = cursor.getLong(1)
        }
        require(receipts.all { sizes[it.hash] == it.bytes }) {
            "Recibo sin identidad y tamaño de libro coincidentes."
        }
    }

    /** Called under the destination Room transaction, after applying incoming tombstones. */
    suspend fun mapIdentities(db: AppDatabase) {
        check(db.inTransaction())
        val context = currentCoroutineContext()
        val dao = db.backupDao()
        // CursorWindow bounds these scans; copying ordered identities into the
        // private index preserves the legacy planner's last matching name rule.
        db.openHelper.readableDatabase.query("SELECT id,name,parentId FROM categories ORDER BY sortOrder").use { cursor ->
            var ordinal = 0L
            while (cursor.moveToNext()) {
                context.ensureActive()
                index.execSQL(
                "INSERT INTO existing_categories VALUES(?,?,?,?,?)",
                arrayOf(cursor.getString(0), cursor.getString(1), cursor.nullable(2),
                    RestoreIdentityPlanner.normalName(cursor.getString(1)), ordinal++))
            }
        }
        db.openHelper.readableDatabase.query("SELECT id,name FROM tags ORDER BY name").use { cursor ->
            var ordinal = 0L
            while (cursor.moveToNext()) {
                context.ensureActive()
                index.execSQL("INSERT INTO existing_tags VALUES(?,?,?,?)",
                arrayOf(cursor.getString(0), cursor.getString(1), RestoreIdentityPlanner.normalName(cursor.getString(1)), ordinal++))
            }
        }
        index.rawQuery("SELECT id,hash,added FROM source_books ORDER BY hash", null).use { cursor ->
            while (!cursor.isAfterLast) {
                context.ensureActive()
                val batch = ArrayList<BookIdentity>(32)
                while (batch.size < 32 && cursor.moveToNext()) batch.add(BookIdentity(cursor.getString(0), cursor.getString(1), cursor.getLong(2)))
                if (batch.isEmpty()) break
                val ids = dao.booksByIds(batch.map { it.id }).associateBy { it.id }
                val hashes = dao.booksByHashes(batch.map { it.hash }).associateBy { it.contentHash }
                val deleted = dao.deletedBooksByHashes(batch.map { it.hash }).associate { it.contentHash to it.deletedAt }
                for (incoming in batch) {
                    val excluded = incoming.addedAt <= (deleted[incoming.hash] ?: Long.MIN_VALUE)
                    val target = if (excluded) incoming.id else RestoreIdentityPlanner.bookTarget(
                        incoming.id, incoming.hash, ids[incoming.id], hashes[incoming.hash])
                    index.execSQL("UPDATE source_books SET target=?,excluded=? WHERE id=?",
                        arrayOf(target, if (excluded) 1 else 0, incoming.id))
                }
            }
        }
        index.rawQuery("SELECT id,name,parent FROM source_categories ORDER BY id", null).use { cursor ->
            while (cursor.moveToNext()) {
                context.ensureActive()
                val incoming = CategoryEntity(cursor.getString(0), cursor.getString(1), cursor.nullable(2))
                val sameId = category("id=?", arrayOf(incoming.id))
                val root = category("norm=? AND parent IS NULL", arrayOf(RestoreIdentityPlanner.normalName(incoming.name)))
                // Resolve all aliases first, including parents in later pages.
                // Validate locations only after every parent has its target ID.
                val target = sameId?.id ?: if (incoming.parentId == null) root?.id ?: incoming.id else incoming.id
                index.execSQL("UPDATE source_categories SET target=? WHERE id=?", arrayOf(target, incoming.id))
            }
        }
        index.rawQuery("SELECT s.id,s.name,COALESCE(p.target,s.parent),s.target FROM source_categories s LEFT JOIN source_categories p ON p.id=s.parent ORDER BY s.id", null).use { cursor ->
            while (cursor.moveToNext()) {
                context.ensureActive()
                val incoming = CategoryEntity(cursor.getString(3), cursor.getString(1), cursor.nullable(2))
                RestoreIdentityPlanner.categoryTarget(incoming, category("id=?", arrayOf(incoming.id)), null)
            }
        }
        index.rawQuery("SELECT id,name FROM source_tags ORDER BY id", null).use { cursor ->
            while (cursor.moveToNext()) {
                context.ensureActive()
                val incoming = TagEntity(cursor.getString(0), cursor.getString(1))
                val target = RestoreIdentityPlanner.tagTarget(incoming, tag("id=?", incoming.id),
                    tag("norm=?", RestoreIdentityPlanner.normalName(incoming.name)))
                index.execSQL("UPDATE source_tags SET target=? WHERE id=?", arrayOf(target, incoming.id))
            }
        }
        index.execSQL("UPDATE source_notes SET excluded=1 WHERE book_id IN (SELECT id FROM source_books WHERE excluded=1)")
    }

    private fun category(where: String, args: Array<String>): CategoryEntity? = index.rawQuery(
        "SELECT id,name,parent FROM existing_categories WHERE $where ORDER BY ordinal DESC LIMIT 1", args).use { cursor ->
        if (cursor.moveToFirst()) CategoryEntity(cursor.getString(0), cursor.getString(1), cursor.nullable(2)) else null
    }
    private fun tag(where: String, value: String): TagEntity? = index.rawQuery(
        "SELECT id,name FROM existing_tags WHERE $where ORDER BY ordinal DESC LIMIT 1", arrayOf(value)).use { cursor ->
        if (cursor.moveToFirst()) TagEntity(cursor.getString(0), cursor.getString(1)) else null
    }

    private fun targets(table: String, ids: List<String>, books: Boolean = false): Map<String, String?> {
        val result = HashMap<String, String?>()
        for (page in ids.distinct().chunked(400)) {
            val placeholders = page.joinToString(",") { "?" }
            val fields = if (books) "id,target,excluded" else "id,target"
            index.rawQuery("SELECT $fields FROM $table WHERE id IN ($placeholders)", page.toTypedArray()).use { cursor ->
                while (cursor.moveToNext()) result[cursor.getString(0)] = if (books && cursor.getInt(2) != 0) null
                else requireNotNull(cursor.nullable(1)) { "Identidad sin resolver." }
            }
        }
        return result
    }

    fun remap(snapshot: LibrarySnapshot): LibrarySnapshot {
        val bookIds = snapshot.books.map { it.id } + snapshot.bookCategories.map { it.bookId } +
            snapshot.bookTags.map { it.bookId } + snapshot.collectionBooks.map { it.bookId } +
            snapshot.annotations.mapNotNull { it.bookId } + snapshot.positions.map { it.bookId } +
            snapshot.synopses.map { it.bookId } + snapshot.classifications.map { it.bookId }
        val books = targets("source_books", bookIds, books = true)
        val categories = targets("source_categories", snapshot.categories.map { it.id } +
            snapshot.categories.mapNotNull { it.parentId } + snapshot.bookCategories.map { it.categoryId })
        val tags = targets("source_tags", snapshot.tags.map { it.id } + snapshot.bookTags.map { it.tagId })
        fun book(id: String): String? = if (books.containsKey(id)) books[id] else id
        fun category(id: String): String = categories[id] ?: id
        fun tag(id: String): String = tags[id] ?: id
        val excludedNotes = HashSet<String>()
        for (page in snapshot.versions.map { it.annotationId }.distinct().chunked(400)) {
            val placeholders = page.joinToString(",") { "?" }
            index.rawQuery("SELECT id FROM source_notes WHERE excluded=1 AND id IN ($placeholders)", page.toTypedArray()).use { cursor ->
                while (cursor.moveToNext()) excludedNotes.add(cursor.getString(0))
            }
        }
        return snapshot.copy(
        books = snapshot.books.mapNotNull { b -> book(b.id)?.let { b.copy(id = it) } },
        categories = snapshot.categories.map { it.copy(id = category(it.id),
            parentId = it.parentId?.let(::category)) }.distinctBy { it.id },
        tags = snapshot.tags.map { it.copy(id = tag(it.id)) }.distinctBy { it.id },
        bookCategories = snapshot.bookCategories.mapNotNull { ref -> book(ref.bookId)?.let {
            ref.copy(bookId = it, categoryId = category(ref.categoryId)) } },
        bookTags = snapshot.bookTags.mapNotNull { ref -> book(ref.bookId)?.let {
            ref.copy(bookId = it, tagId = tag(ref.tagId)) } },
        collectionBooks = snapshot.collectionBooks.mapNotNull { ref -> book(ref.bookId)?.let { ref.copy(bookId = it) } },
        annotations = snapshot.annotations.mapNotNull { note ->
            if (note.bookId == null) note else book(note.bookId)?.let { note.copy(bookId = it) }
        },
        versions = snapshot.versions.filterNot { it.annotationId in excludedNotes },
        positions = snapshot.positions.mapNotNull { p -> book(p.bookId)?.let { p.copy(bookId = it) } },
        synopses = snapshot.synopses.mapNotNull { s -> book(s.bookId)?.let { s.copy(bookId = it) } },
        classifications = snapshot.classifications.mapNotNull { c -> book(c.bookId)?.let { c.copy(bookId = it) } },
        )
    }

    fun deferRemoval(book: BookEntity) {
        if (book.localPath.isNotBlank()) index.execSQL("INSERT OR IGNORE INTO removals VALUES(?,?,?)",
            arrayOf(book.id, BackupCodec.bookJson(book).toString(), book.localPath))
    }

    suspend fun drainRemovals(consume: suspend (BookEntity) -> Unit) {
        index.rawQuery("SELECT metadata,path FROM removals ORDER BY id", null).use { cursor ->
            while (cursor.moveToNext()) {
                val row = CatalogueRows.row(Section.BOOKS, JSONObject(cursor.getString(0)))
                val book = CatalogueRows.decode(Section.BOOKS, listOf(row)).books.single().copy(localPath = cursor.getString(1))
                consume(book)
            }
        }
    }

    override fun close() {
        try { index.close() } finally { SQLiteDatabase.deleteDatabase(file) }
    }

    companion object {
        private val HASH = Regex("[a-f0-9]{64}")
        suspend fun create(staged: CataloguePages.Staged, privateParent: File,
                           allowReceipts: Boolean = false): CatalogueIdentityIndex {
            val context = currentCoroutineContext()
            require(allowReceipts || staged.manifest.references.none { it.section == Section.ORIGINALS }) {
                "Este reconciliador prepara solo metadatos; los recibos requieren integración completa."
            }
            val file = File.createTempFile("bia-identities-", ".sqlite", privateParent)
            val database = try { SQLiteDatabase.openOrCreateDatabase(file, null) }
            catch (failure: Throwable) { SQLiteDatabase.deleteDatabase(file); throw failure }
            val result = CatalogueIdentityIndex(file, database)
            try {
                result.schema()
                database.beginTransaction()
                try {
                    // Decodes every entity before any destination transaction.
                    // UNIQUE(id) catches a repeated book UUID even across hash pages.
                    staged.forEachPage { section, rows ->
                        context.ensureActive()
                        if (section == Section.ORIGINALS) result.validateReceipts(rows)
                        else result.collect(CatalogueRows.decode(section, rows))
                    }
                    database.setTransactionSuccessful()
                } finally { database.endTransaction() }
                return result
            } catch (failure: Throwable) { result.close(); throw failure }
        }
    }
}
