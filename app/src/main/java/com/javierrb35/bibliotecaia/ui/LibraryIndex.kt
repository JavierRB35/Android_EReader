package com.javierrb35.bibliotecaia.ui

import androidx.sqlite.db.SimpleSQLiteQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import androidx.sqlite.db.SupportSQLiteDatabase
import com.javierrb35.bibliotecaia.analytics.PerfLog
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.CatalogSearchDocument

/**
 * #193 large-library mode. A rebuildable FTS4 index (accent/case-insensitive
 * unicode61) kept current by SQLite triggers, plus windowed SQL queries with the
 * same filters as [LibrarySearch]. Nothing is loaded beyond the requested window:
 * 160.000 books never materialise in the Java heap. It is derived data only
 * (never synced or backed up) and is rebuilt whenever it disagrees with `books`.
 *
 * Small libraries keep [LibrarySearch] (typo tolerance, interior substrings).
 * Large mode matches word prefixes; documented trade-off for bounded memory.
 */
internal object LibraryIndex {
    const val LARGE_LIBRARY = 5000
    const val WINDOW = 300
    private const val VERSION = 2
    // The text index is unchanged (rebuilding it takes minutes at 150k books).
    private const val TABLE = "library_search_v1"
    // Series names in a small index of their own, so adding them needs no text-index rebuild.
    private const val SERIES = "library_series_v1"
    // Sort keys with real indices, so the first window needs no full sort.
    // v1 table kept (its LOCALIZED title/author indexes take minutes to rebuild); v2 adds columns.
    private const val RANK = "library_rank_v1"
    // Books with a device copy or ever opened: a handful out of 152.604. Finding them
    // by scanning every book row delayed the device view on each start. Always joined
    // back to books with the real condition, so an extra row here is harmless.
    private const val SHELF = "library_shelf_v1"
    private const val ON_SHELF = "(localPath != '' OR lastOpenedAt IS NOT NULL)"
    private const val YEAR = "coalesce(originalPublicationYear, publicationYear)"
    // ya/yd: year with unknown years last in either direction; sk/ser/si: books in a series first, in order.
    private const val RANK_ROW = "SELECT rowid, lastOpenedAt IS NULL, coalesce(lastOpenedAt,0), addedAt, id, title, coalesce(authors,''), " +
        "coalesce($YEAR, 99999), coalesce($YEAR, -99999), coalesce(series,'') = '', coalesce(series,''), coalesce(seriesIndex, 1e9) FROM books"
    // v1 triggers that write the 7-column sort row; replaced by `_bi2`/`_bu2`/`_bd2`.
    private val LEGACY_TRIGGERS = listOf("library_rank_v1_bi", "library_rank_v1_bu", "library_search_v1_bd")
    private const val RANK_KEYS = "ya INTEGER NOT NULL DEFAULT 99999, yd INTEGER NOT NULL DEFAULT -99999, " +
        "sk INTEGER NOT NULL DEFAULT 1, ser TEXT NOT NULL DEFAULT '', si REAL NOT NULL DEFAULT 1e9"
    private const val SERIES_ROW = "SELECT rowid, series FROM books WHERE coalesce(series,'') != ''"

    private const val SYNOPSIS = "(SELECT s.text FROM book_synopses s WHERE s.bookId=b.id)"

    // Same projection as BookDao.searchDocuments, one window at a time.
    private const val PROJECTION = """
        SELECT b.*,
          (SELECT group_concat(c.name, char(10)) FROM book_categories bc
            JOIN categories c ON c.id=bc.categoryId WHERE bc.bookId=b.id) AS categories,
          (SELECT group_concat(t.name, char(10)) FROM book_tags bt
            JOIN tags t ON t.id=bt.tagId WHERE bt.bookId=b.id) AS tags,
          (SELECT group_concat(c.name, char(10)) FROM collection_books cb
            JOIN collections c ON c.id=cb.collectionId WHERE cb.bookId=b.id) AS collections,
          (SELECT group_concat(cb.collectionId, char(10)) FROM collection_books cb
            WHERE cb.bookId=b.id) AS collectionIds,
          $SYNOPSIS AS synopsis,
          (SELECT e.payload FROM reading_analytics_edits e WHERE e.id='book-profile:' || b.contentHash AND e.kind='BOOK_PROFILE') AS readingProfile
        FROM books b"""

    private const val ROW = """
        SELECT b.rowid, b.id, b.title, coalesce(b.authors,''), b.fileName,
          coalesce((SELECT group_concat(c.name, ' ') FROM book_categories bc JOIN categories c ON c.id=bc.categoryId WHERE bc.bookId=b.id),'') || ' ' ||
          coalesce((SELECT group_concat(t.name, ' ') FROM book_tags bt JOIN tags t ON t.id=bt.tagId WHERE bt.bookId=b.id),'') || ' ' ||
          coalesce((SELECT group_concat(c.name, ' ') FROM collection_books cb JOIN collections c ON c.id=cb.collectionId WHERE cb.bookId=b.id),''),
          coalesce((SELECT s.text FROM book_synopses s WHERE s.bookId=b.id),'')
        FROM books b"""

    private val shelfTriggers = listOf(
        // Outer statements' conflict clauses override a trigger's own: delete first.
        "CREATE TRIGGER IF NOT EXISTS ${SHELF}_bi AFTER INSERT ON books WHEN new.localPath != '' OR new.lastOpenedAt IS NOT NULL BEGIN " +
            "DELETE FROM $SHELF WHERE id=new.id; INSERT INTO $SHELF(id) VALUES (new.id); END",
        "CREATE TRIGGER IF NOT EXISTS ${SHELF}_bu AFTER UPDATE OF id, localPath, lastOpenedAt ON books BEGIN " +
            "DELETE FROM $SHELF WHERE id IN (old.id, new.id); " +
            "INSERT INTO $SHELF(id) SELECT new.id WHERE new.localPath != '' OR new.lastOpenedAt IS NOT NULL; END",
        "CREATE TRIGGER IF NOT EXISTS ${SHELF}_bd AFTER DELETE ON books BEGIN DELETE FROM $SHELF WHERE id=old.id; END",
    )

    private fun refresh(bookId: String) =
        "DELETE FROM $TABLE WHERE docid IN (SELECT rowid FROM books WHERE id=$bookId); " +
            "INSERT INTO $TABLE(docid,id,title,authors,file,meta,synopsis) $ROW WHERE b.id=$bookId;"

    private val triggers = listOf(
        "CREATE TRIGGER IF NOT EXISTS ${TABLE}_bi AFTER INSERT ON books BEGIN ${refresh("new.id")} END",
        "CREATE TRIGGER IF NOT EXISTS ${TABLE}_bu AFTER UPDATE OF title, authors, fileName ON books BEGIN ${refresh("new.id")} END",
        // `_bd2`: the v1 `_bd` also deleted from the dropped v1 sort table.
        "CREATE TRIGGER IF NOT EXISTS ${TABLE}_bd2 AFTER DELETE ON books BEGIN DELETE FROM $TABLE WHERE docid=old.rowid; " +
            "DELETE FROM $RANK WHERE r=old.rowid; DELETE FROM $SERIES WHERE docid=old.rowid; END",
        "CREATE TRIGGER IF NOT EXISTS ${SERIES}_bi AFTER INSERT ON books WHEN coalesce(new.series,'') != '' BEGIN " +
            "DELETE FROM $SERIES WHERE docid=new.rowid; INSERT INTO $SERIES(docid, series) VALUES (new.rowid, new.series); END",
        "CREATE TRIGGER IF NOT EXISTS ${SERIES}_bu AFTER UPDATE OF series ON books BEGIN DELETE FROM $SERIES WHERE docid=new.rowid; " +
            "INSERT INTO $SERIES(docid, series) $SERIES_ROW AND rowid=new.rowid; END",
        // Outer statements' conflict clauses override a trigger's own: delete first.
        "CREATE TRIGGER IF NOT EXISTS ${RANK}_bi2 AFTER INSERT ON books BEGIN DELETE FROM $RANK WHERE r=new.rowid; INSERT INTO $RANK $RANK_ROW WHERE rowid=new.rowid; END",
        "CREATE TRIGGER IF NOT EXISTS ${RANK}_bu2 AFTER UPDATE OF lastOpenedAt, addedAt, title, authors, originalPublicationYear, publicationYear, series, seriesIndex ON books BEGIN DELETE FROM $RANK WHERE r=new.rowid; INSERT INTO $RANK $RANK_ROW WHERE rowid=new.rowid; END",
        "CREATE TRIGGER IF NOT EXISTS ${TABLE}_si AFTER INSERT ON book_synopses BEGIN ${refresh("new.bookId")} END",
        "CREATE TRIGGER IF NOT EXISTS ${TABLE}_su AFTER UPDATE ON book_synopses BEGIN ${refresh("new.bookId")} END",
        "CREATE TRIGGER IF NOT EXISTS ${TABLE}_sd AFTER DELETE ON book_synopses BEGIN ${refresh("old.bookId")} END",
        "CREATE TRIGGER IF NOT EXISTS ${TABLE}_ti AFTER INSERT ON book_tags BEGIN ${refresh("new.bookId")} END",
        "CREATE TRIGGER IF NOT EXISTS ${TABLE}_td AFTER DELETE ON book_tags BEGIN ${refresh("old.bookId")} END",
        "CREATE TRIGGER IF NOT EXISTS ${TABLE}_ci AFTER INSERT ON book_categories BEGIN ${refresh("new.bookId")} END",
        "CREATE TRIGGER IF NOT EXISTS ${TABLE}_cd AFTER DELETE ON book_categories BEGIN ${refresh("old.bookId")} END",
        "CREATE TRIGGER IF NOT EXISTS ${TABLE}_ki AFTER INSERT ON collection_books BEGIN ${refresh("new.bookId")} END",
        "CREATE TRIGGER IF NOT EXISTS ${TABLE}_kd AFTER DELETE ON collection_books BEGIN ${refresh("old.bookId")} END",
        // Renames touch every linked book; rare user action, bounded by its links.
        "CREATE TRIGGER IF NOT EXISTS ${TABLE}_tu AFTER UPDATE OF name ON tags BEGIN " +
            "DELETE FROM $TABLE WHERE docid IN (SELECT b.rowid FROM books b JOIN book_tags x ON x.bookId=b.id WHERE x.tagId=new.id); " +
            "INSERT INTO $TABLE(docid,id,title,authors,file,meta,synopsis) $ROW WHERE b.id IN (SELECT bookId FROM book_tags WHERE tagId=new.id); END",
        "CREATE TRIGGER IF NOT EXISTS ${TABLE}_gu AFTER UPDATE OF name ON categories BEGIN " +
            "DELETE FROM $TABLE WHERE docid IN (SELECT b.rowid FROM books b JOIN book_categories x ON x.bookId=b.id WHERE x.categoryId=new.id); " +
            "INSERT INTO $TABLE(docid,id,title,authors,file,meta,synopsis) $ROW WHERE b.id IN (SELECT bookId FROM book_categories WHERE categoryId=new.id); END",
        "CREATE TRIGGER IF NOT EXISTS ${TABLE}_lu AFTER UPDATE OF name ON collections BEGIN " +
            "DELETE FROM $TABLE WHERE docid IN (SELECT b.rowid FROM books b JOIN collection_books x ON x.bookId=b.id WHERE x.collectionId=new.id); " +
            "INSERT INTO $TABLE(docid,id,title,authors,file,meta,synopsis) $ROW WHERE b.id IN (SELECT bookId FROM collection_books WHERE collectionId=new.id); END",
    )

    private val ready = java.util.WeakHashMap<AppDatabase, Boolean>()
    private val shelfReady = java.util.WeakHashMap<AppDatabase, Boolean>()

    /** Tests: forget the per-process check so ensure() and the shelf look again. */
    internal fun forget(db: AppDatabase) {
        synchronized(this) { ready.remove(db) }
        synchronized(shelfReady) { shelfReady.remove(db) }
    }

    /** Names in `CREATE … IF NOT EXISTS <name>` statements. */
    private fun created(statements: List<String>) =
        statements.map { it.substringAfter("IF NOT EXISTS ").substringBefore(' ') }
    private val rankIndexes = listOf("recent", "title", "author", "added", "ya", "yd", "series").map { "${RANK}_$it" }
    private val expected by lazy { listOf(TABLE, SERIES, RANK) + rankIndexes + created(triggers) }
    private val shelfExpected by lazy { listOf(SHELF) + created(shelfTriggers) }

    private fun objects(sql: SupportSQLiteDatabase): Set<String> =
        sql.query("SELECT name FROM sqlite_master WHERE name LIKE 'library~_%' ESCAPE '~'").use { c ->
            buildSet { while (c.moveToNext()) add(c.getString(0)) } }

    /** Diagnostics: whether a book has its row in the search index; null when the index does not exist. */
    internal fun indexed(db: AppDatabase, bookId: String): Boolean? = try {
        db.openHelper.readableDatabase.query("SELECT 1 FROM $TABLE WHERE docid=(SELECT rowid FROM books WHERE id=?)",
            arrayOf<Any>(bookId)).use { it.moveToFirst() }
    } catch (_: android.database.sqlite.SQLiteException) { null }

    fun bookCount(db: AppDatabase): Int = db.openHelper.readableDatabase
        .query("SELECT count(*) FROM books").use { it.moveToFirst(); it.getInt(0) }

    /** Whether the library needs large mode, without counting every book. */
    fun isLarge(db: AppDatabase): Boolean = db.openHelper.readableDatabase
        .query("SELECT 1 FROM books LIMIT 1 OFFSET $LARGE_LIBRARY").use { it.moveToFirst() }

    /**
     * Make the index usable. SQLite triggers keep it current inside each write, so
     * when every table, index and trigger is in place it is used at once. Comparing
     * its rows with books read hundreds of MB before the first list of every process;
     * that comparison is now [verify], run after the list is on screen.
     */
    @Synchronized fun ensure(db: AppDatabase) {
        if (ready[db] == true) return
        val present = objects(db.openHelper.readableDatabase)
        if (present.containsAll(expected) && LEGACY_TRIGGERS.none { it in present }) ready[db] = true
        else build(db)
    }

    /** Compare the derived tables with books and repair what disagrees; true when something was repaired. */
    fun verify(db: AppDatabase): Boolean {
        if (!isLarge(db)) return false
        val started = PerfLog.now()
        val sql = db.openHelper.readableDatabase
        ensure(db)
        ensureShelf(db)
        // Plain reads: a book written in between can only cause a needless second look,
        // because both repairs compare again inside their own transaction.
        val index = !(textConsistent(sql) && rankConsistent(sql) && seriesConsistent(sql)) && build(db)
        val shelf = !shelfConsistent(sql) && buildShelf(db)
        PerfLog.record("Índice de búsqueda comprobado en segundo plano en ${PerfLog.seconds(started)}" +
            if (index || shelf) "; reparado" else "")
        return index || shelf
    }

    /** Create what is missing and rebuild the parts that disagree with books; true if any was rebuilt. */
    @Synchronized private fun build(db: AppDatabase): Boolean {
        val started = PerfLog.now()
        var rebuilt = -1L
        var rebuiltParts = ""
        var upgraded = false
        val sql = db.openHelper.writableDatabase
        sql.beginTransaction()
        try {
            LEGACY_TRIGGERS.forEach { sql.execSQL("DROP TRIGGER IF EXISTS $it") }
            sql.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS $SERIES USING fts4(series, tokenize=unicode61 \"remove_diacritics=1\")")
            sql.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS $TABLE USING fts4(" +
                "id, title, authors, file, meta, synopsis, notindexed=id, tokenize=unicode61 \"remove_diacritics=1\")")
            sql.execSQL("CREATE TABLE IF NOT EXISTS $RANK(r INTEGER PRIMARY KEY, nul INTEGER NOT NULL, " +
                "opened INTEGER NOT NULL, added INTEGER NOT NULL, id TEXT NOT NULL, title TEXT NOT NULL, author TEXT NOT NULL, $RANK_KEYS)")
            // A v1 table gains the year/series keys in place, filled from books (no index rebuild).
            val columns = sql.query("PRAGMA table_info($RANK)").use { c ->
                buildSet { while (c.moveToNext()) add(c.getString(c.getColumnIndexOrThrow("name"))) } }
            if ("ya" !in columns) {
                upgraded = true
                RANK_KEYS.split(", ").forEach { sql.execSQL("ALTER TABLE $RANK ADD COLUMN $it") }
                sql.execSQL("UPDATE $RANK SET " +
                    "ya = coalesce((SELECT $YEAR FROM books WHERE rowid = r), 99999), " +
                    "yd = coalesce((SELECT $YEAR FROM books WHERE rowid = r), -99999), " +
                    "sk = coalesce((SELECT coalesce(series,'') = '' FROM books WHERE rowid = r), 1), " +
                    "ser = coalesce((SELECT series FROM books WHERE rowid = r), ''), " +
                    "si = coalesce((SELECT seriesIndex FROM books WHERE rowid = r), 1e9)")
            }
            sql.execSQL("CREATE INDEX IF NOT EXISTS ${RANK}_recent ON $RANK(nul, opened DESC, added DESC, id)")
            sql.execSQL("CREATE INDEX IF NOT EXISTS ${RANK}_title ON $RANK(title COLLATE LOCALIZED, nul, opened DESC, added DESC, id)")
            sql.execSQL("CREATE INDEX IF NOT EXISTS ${RANK}_author ON $RANK(author COLLATE LOCALIZED, nul, opened DESC, added DESC, id)")
            sql.execSQL("CREATE INDEX IF NOT EXISTS ${RANK}_added ON $RANK(added DESC, nul, opened DESC, id)")
            // NOCASE, not LOCALIZED: building a LOCALIZED index over 150k rows takes minutes on a phone.
            sql.execSQL("CREATE INDEX IF NOT EXISTS ${RANK}_ya ON $RANK(ya, title COLLATE NOCASE, id)")
            sql.execSQL("CREATE INDEX IF NOT EXISTS ${RANK}_yd ON $RANK(yd DESC, title COLLATE NOCASE, id)")
            sql.execSQL("CREATE INDEX IF NOT EXISTS ${RANK}_series ON $RANK(sk, ser COLLATE NOCASE, si, title COLLATE NOCASE, id)")
            triggers.forEach(sql::execSQL)
            // Each part is rebuilt on its own: the text index only when it is the one that disagrees.
            val rebuild = PerfLog.now()
            val parts = mutableListOf<String>()
            if (upgraded) parts += "claves de año y serie añadidas"
            if (!textConsistent(sql)) {
                parts += "texto"
                PerfLog.record("Índice de búsqueda v$VERSION: reconstrucción del texto iniciada")
                sql.execSQL("DELETE FROM $TABLE")
                sql.execSQL("INSERT INTO $TABLE(docid,id,title,authors,file,meta,synopsis) $ROW")
            }
            if (!rankConsistent(sql)) {
                parts += "orden"
                sql.execSQL("DELETE FROM $RANK")
                sql.execSQL("INSERT INTO $RANK $RANK_ROW")
            }
            if (!seriesConsistent(sql)) {
                parts += "series"
                sql.execSQL("DELETE FROM $SERIES")
                sql.execSQL("INSERT INTO $SERIES(docid, series) $SERIES_ROW")
            }
            if (parts.isNotEmpty()) { rebuilt = PerfLog.now() - rebuild; rebuiltParts = parts.joinToString(", ") }
            sql.setTransactionSuccessful()
        } finally { sql.endTransaction() }
        ready[db] = true
        val books = bookCount(db)
        PerfLog.record(if (rebuilt >= 0) "Índice de búsqueda v$VERSION reconstruido ($rebuiltParts): $books libros; reconstrucción " +
            String.format(java.util.Locale.ROOT, "%.1f s", rebuilt / 1000.0) + ", total ${PerfLog.seconds(started)}"
            else "Índice de búsqueda v$VERSION comprobado sin reconstruir: $books libros en ${PerfLog.seconds(started)}")
        return rebuilt >= 0
    }

    private fun ensureShelf(db: AppDatabase) = synchronized(shelfReady) {
        if (shelfReady[db] != true) {
            if (!objects(db.openHelper.readableDatabase).containsAll(shelfExpected)) buildShelf(db)
            shelfReady[db] = true
        }
    }

    private fun buildShelf(db: AppDatabase): Boolean {
        val sql = db.openHelper.writableDatabase
        sql.beginTransaction()
        try {
            sql.execSQL("CREATE TABLE IF NOT EXISTS $SHELF(id TEXT PRIMARY KEY NOT NULL) WITHOUT ROWID")
            shelfTriggers.forEach(sql::execSQL)
            val repair = !shelfConsistent(sql)
            if (repair) {
                sql.execSQL("DELETE FROM $SHELF")
                sql.execSQL("INSERT INTO $SHELF(id) SELECT id FROM books WHERE $ON_SHELF")
            }
            sql.setTransactionSuccessful()
            return repair
        } finally { sql.endTransaction() }
    }

    /** No downloaded or opened book is missing; leftovers are filtered by the queries. */
    private fun shelfConsistent(sql: SupportSQLiteDatabase) =
        count(sql, "SELECT count(*) FROM books WHERE $ON_SHELF AND id NOT IN (SELECT id FROM $SHELF)") == 0L

    private fun count(sql: SupportSQLiteDatabase, q: String) = sql.query(q).use { it.moveToFirst(); it.getLong(0) }
    private fun textConsistent(sql: SupportSQLiteDatabase): Boolean {
        val books = count(sql, "SELECT count(*) FROM books")
        // FTS4 keeps one small row per document in its docsize table. Reading the index
        // itself also reads every synopsis (800 MB at 152.604 books). That a row id still
        // means the same book is checked against the sort table, written by the same changes.
        return count(sql, "SELECT count(*) FROM ${TABLE}_docsize") == books &&
            count(sql, "SELECT count(*) FROM ${TABLE}_docsize d CROSS JOIN books b WHERE b.rowid=d.docid") == books
    }
    private fun rankConsistent(sql: SupportSQLiteDatabase): Boolean {
        val books = count(sql, "SELECT count(*) FROM books")
        return count(sql, "SELECT count(*) FROM $RANK") == books &&
            count(sql, "SELECT count(*) FROM $RANK k NOT INDEXED CROSS JOIN books b WHERE b.rowid=k.r AND b.id=k.id") == books
    }
    private fun seriesConsistent(sql: SupportSQLiteDatabase): Boolean {
        val books = count(sql, "SELECT count(*) FROM books WHERE coalesce(series,'') != ''")
        return count(sql, "SELECT count(*) FROM $SERIES") == books &&
            count(sql, "SELECT count(*) FROM $SERIES s JOIN books b ON b.rowid=s.docid AND b.series=s.series") == books
    }

    /** Device view of a large library: only books with a local copy (a handful). */
    fun localDocuments(db: AppDatabase): List<CatalogSearchDocument> {
        ensureShelf(db)
        return db.bookDao().searchWindow(SimpleSQLiteQuery(
            "$PROJECTION WHERE b.id IN (SELECT id FROM $SHELF) AND b.localPath != ''"))
    }

    /** BackupDao.recentlyOpened for a large library, without reading every book row. */
    fun recentlyOpened(db: AppDatabase, limit: Int): List<com.javierrb35.bibliotecaia.data.BookEntity> {
        ensureShelf(db)
        return db.bookDao().searchWindow(SimpleSQLiteQuery("SELECT b.*, NULL AS categories, NULL AS tags, " +
            "NULL AS collections, NULL AS collectionIds, NULL AS synopsis, NULL AS readingProfile FROM books b " +
            "WHERE b.id IN (SELECT id FROM $SHELF) AND b.lastOpenedAt IS NOT NULL ORDER BY b.lastOpenedAt DESC LIMIT ?",
            arrayOf<Any>(limit))).map { it.book }
    }

    /** Filter dialog names without materialising the catalogue; unsorted, only those some book uses. */
    data class Names(val categories: List<String>, val tags: List<String>, val collections: List<String>)
    fun names(db: AppDatabase): Names {
        // IN, not JOIN: one pass over the links, with no name read and compared per book.
        fun list(table: String, links: String, key: String) = db.query(SimpleSQLiteQuery(
            "SELECT DISTINCT name FROM $table WHERE id IN (SELECT $key FROM $links)")).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
        return Names(list("categories", "book_categories", "categoryId"), list("tags", "book_tags", "tagId"),
            list("collections", "collection_books", "collectionId"))
    }

    /** Years with books, jumping from one to the next in the sort index instead of reading every book. */
    fun years(db: AppDatabase): List<Int> {
        ensure(db)
        return db.query(SimpleSQLiteQuery("SELECT v FROM (WITH RECURSIVE y(v) AS (SELECT min(ya) FROM $RANK UNION ALL " +
            "SELECT (SELECT min(ya) FROM $RANK WHERE ya > v) FROM y WHERE v IS NOT NULL) SELECT v FROM y) WHERE v < 99999"))
            .use { c -> buildList { while (c.moveToNext()) add(c.getInt(0)) } }
    }

    /**
     * CentralCatalogue.missing over keyset batches; never a list of every book.
     * Runs on Dispatchers.IO (hash set included) and scans only hash and local path:
     * with 152.604 books it ran on the main thread on every list refresh (ANR).
     */
    suspend fun missing(db: AppDatabase, verified: () -> Set<String>?, limit: Int = 200):
        List<com.javierrb35.bibliotecaia.data.BookEntity> = withContext(Dispatchers.IO) {
        val known = verified()
        val hashes = ArrayList<String>()
        var after = ""
        var inclusive = true
        while (hashes.size < limit) {
            var last: String? = null
            db.query(SimpleSQLiteQuery("SELECT contentHash, localPath FROM books WHERE contentHash " +
                (if (inclusive) ">=" else ">") + " ? ORDER BY contentHash LIMIT 2048", arrayOf<Any>(after))).use { c ->
                while (c.moveToNext()) {
                    val hash = c.getString(0); last = hash
                    val path = c.getString(1).orEmpty()
                    val local = path.isNotBlank() && java.io.File(path).isFile
                    if (!local && (known == null || hash !in known) && hashes.size < limit) hashes += hash
                }
            }
            after = last ?: break
            inclusive = false
            ensureActive()
        }
        hashes.mapNotNull { db.backupDao().catalogueBooks(it, true, 1).firstOrNull()?.takeIf { b -> b.contentHash == it } }
    }

    data class Request(val query: String, val status: String, val favorite: Boolean,
                       val collectionId: String, val filters: LibrarySearch.Filters)

    /** FTS expression of normalized word prefixes (AND); null for an empty query. */
    fun match(raw: String, column: String? = null): String? {
        val terms = LibrarySearch.normalize(raw).split(' ').filter { it.isNotEmpty() }.distinct()
        if (terms.isEmpty()) return null
        return terms.joinToString(" ") { (if (column != null) "$column:" else "") + it + "*" }
    }

    /** [id]: the book id column; the sort index has its own, so other books are skipped before reading them. */
    private fun where(request: Request, args: MutableList<Any>, id: String = "b.id"): String {
        val clauses = ArrayList<String>()
        match(request.query)?.let {
            clauses += "(b.rowid IN (SELECT docid FROM $TABLE WHERE $TABLE MATCH ?) OR " +
                "b.rowid IN (SELECT docid FROM $SERIES WHERE $SERIES MATCH ?))"
            args += it; args += it
        }
        if (request.status != "ALL") { clauses += "b.readingStatus = ?"; args += request.status }
        if (request.favorite || request.filters.favorite) clauses += "b.favorite = 1"
        // A set of book ids read once, not a lookup per book: a tag few books have went
        // through every row of the catalogue before its list appeared.
        if (request.collectionId.isNotEmpty()) {
            clauses += "$id IN (SELECT bookId FROM collection_books WHERE collectionId=?)"
            args += request.collectionId
        }
        val f = request.filters
        fun named(name: String, links: String, key: String, table: String) {
            if (name.isEmpty()) return
            clauses += "$id IN (SELECT bookId FROM $links WHERE $key IN (SELECT id FROM $table WHERE name=?))"
            args += name
        }
        named(f.category, "book_categories", "categoryId", "categories")
        named(f.tag, "book_tags", "tagId", "tags")
        named(f.collection, "collection_books", "collectionId", "collections")
        if (f.format.isNotEmpty()) { clauses += "b.format = ?"; args += f.format }
        LibrarySearch.range(f.decade)?.let {
            clauses += "coalesce(b.originalPublicationYear, b.publicationYear) BETWEEN ? AND ?"
            args += it.first; args += it.last
        }
        when (f.availability) {
            "local" -> clauses += "b.localPath != ''"
            "remote" -> clauses += "b.localPath = ''"
        }
        return if (clauses.isEmpty()) "" else " WHERE " + clauses.joinToString(" AND ")
    }

    private fun order(request: Request, args: MutableList<Any>, ranked: Boolean = false): String {
        val recent = if (ranked) "k.nul, k.opened DESC, k.added DESC, k.id"
            else "b.lastOpenedAt IS NULL, b.lastOpenedAt DESC, b.addedAt DESC, b.id"
        return " ORDER BY " + when (request.filters.sort) {
            "title" -> (if (ranked) "k.title" else "b.title") + " COLLATE LOCALIZED, $recent"
            "author" -> (if (ranked) "k.author" else "coalesce(b.authors,'')") + " COLLATE LOCALIZED, $recent"
            "added" -> if (ranked) "k.added DESC, k.nul, k.opened DESC, k.id" else "b.addedAt DESC, $recent"
            "year_asc" -> if (ranked) "k.ya, k.title COLLATE NOCASE, k.id"
                else "coalesce(b.originalPublicationYear, b.publicationYear, 99999), b.title COLLATE NOCASE, b.id"
            "year_desc" -> if (ranked) "k.yd DESC, k.title COLLATE NOCASE, k.id"
                else "coalesce(b.originalPublicationYear, b.publicationYear, -99999) DESC, b.title COLLATE NOCASE, b.id"
            "series" -> if (ranked) "k.sk, k.ser COLLATE NOCASE, k.si, k.title COLLATE NOCASE, k.id"
                else "coalesce(b.series,'') = '', coalesce(b.series,'') COLLATE NOCASE, coalesce(b.seriesIndex, 1e9), b.title COLLATE NOCASE, b.id"
            "recent" -> recent
            else -> {
                // Relevance: title, then author hits first; then recency.
                val title = match(request.query, "title")
                val author = match(request.query, "authors")
                if (title == null || author == null) recent else {
                    args += title; args += author
                    "(b.rowid IN (SELECT docid FROM $TABLE WHERE $TABLE MATCH ?)) DESC, " +
                        "(b.rowid IN (SELECT docid FROM $TABLE WHERE $TABLE MATCH ?)) DESC, $recent"
                }
            }
        }
    }

    fun count(db: AppDatabase, request: Request): Int {
        ensure(db)
        val args = ArrayList<Any>()
        val sql = "SELECT count(*) FROM books b" + where(request, args)
        return db.query(SimpleSQLiteQuery(sql, args.toTypedArray())).use { it.moveToFirst(); it.getInt(0) }
    }

    fun window(db: AppDatabase, request: Request, offset: Int, limit: Int = WINDOW): List<CatalogSearchDocument> {
        require(offset >= 0 && limit in 1..1000)
        ensure(db)
        val args = ArrayList<Any>()
        // Text queries are driven by the FTS row set; browsing by indexed sort keys.
        val ranked = match(request.query) == null
        val filter = where(request, args, if (ranked) "k.id" else "b.id")
        val sort = order(request, args, ranked)
        args += limit; args += offset
        // Two phases: sort/slice only row ids (cheap), then project the bounded
        // window. Projecting first would evaluate every correlated subquery for
        // all books before sorting (4,2 s at 160k on a Pixel 7a emulator).
        val inner = if (ranked) "SELECT k.r AS r FROM $RANK k JOIN books b ON b.rowid = k.r$filter$sort LIMIT ? OFFSET ?"
            else "SELECT b.rowid AS r FROM books b$filter$sort LIMIT ? OFFSET ?"
        val outer = order(request, args)
        // Browsing never shows the synopsis: skip its 300 scattered reads.
        val projection = if (ranked) PROJECTION.replace(SYNOPSIS, "NULL") else PROJECTION
        return db.bookDao().searchWindow(SimpleSQLiteQuery(
            "$projection JOIN ($inner) w ON w.r = b.rowid$outer", args.toTypedArray()))
    }
}
