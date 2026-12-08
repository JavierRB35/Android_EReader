package com.javierrb35.bibliotecaia.ui

import androidx.sqlite.db.SimpleSQLiteQuery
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
    // v2 adds series to the search text and year/series sort keys.
    private const val TABLE = "library_search_v2"
    // Sort keys with real indices, so the first window needs no full sort.
    private const val RANK = "library_rank_v2"
    private const val YEAR = "coalesce(originalPublicationYear, publicationYear)"
    // ya/yd: year with unknown years last in either direction; sk/ser/si: books in a series first, in order.
    private const val RANK_ROW = "SELECT rowid, lastOpenedAt IS NULL, coalesce(lastOpenedAt,0), addedAt, id, title, coalesce(authors,''), " +
        "coalesce($YEAR, 99999), coalesce($YEAR, -99999), coalesce(series,'') = '', coalesce(series,''), coalesce(seriesIndex, 1e9) FROM books"
    private val LEGACY = listOf("library_search_v1", "library_rank_v1")
    private val LEGACY_TRIGGERS = listOf("library_search_v1_bi", "library_search_v1_bu", "library_search_v1_bd",
        "library_rank_v1_bi", "library_rank_v1_bu", "library_search_v1_si", "library_search_v1_su", "library_search_v1_sd",
        "library_search_v1_ti", "library_search_v1_td", "library_search_v1_ci", "library_search_v1_cd",
        "library_search_v1_ki", "library_search_v1_kd", "library_search_v1_tu", "library_search_v1_gu", "library_search_v1_lu")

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
          (SELECT s.text FROM book_synopses s WHERE s.bookId=b.id) AS synopsis,
          (SELECT e.payload FROM reading_analytics_edits e WHERE e.id='book-profile:' || b.contentHash AND e.kind='BOOK_PROFILE') AS readingProfile
        FROM books b"""

    private const val ROW = """
        SELECT b.rowid, b.id, b.title, coalesce(b.authors,''), b.fileName,
          coalesce(b.series,'') || ' ' ||
          coalesce((SELECT group_concat(c.name, ' ') FROM book_categories bc JOIN categories c ON c.id=bc.categoryId WHERE bc.bookId=b.id),'') || ' ' ||
          coalesce((SELECT group_concat(t.name, ' ') FROM book_tags bt JOIN tags t ON t.id=bt.tagId WHERE bt.bookId=b.id),'') || ' ' ||
          coalesce((SELECT group_concat(c.name, ' ') FROM collection_books cb JOIN collections c ON c.id=cb.collectionId WHERE cb.bookId=b.id),''),
          coalesce((SELECT s.text FROM book_synopses s WHERE s.bookId=b.id),'')
        FROM books b"""

    private fun refresh(bookId: String) =
        "DELETE FROM $TABLE WHERE docid IN (SELECT rowid FROM books WHERE id=$bookId); " +
            "INSERT INTO $TABLE(docid,id,title,authors,file,meta,synopsis) $ROW WHERE b.id=$bookId;"

    private val triggers = listOf(
        "CREATE TRIGGER IF NOT EXISTS ${TABLE}_bi AFTER INSERT ON books BEGIN ${refresh("new.id")} END",
        "CREATE TRIGGER IF NOT EXISTS ${TABLE}_bu AFTER UPDATE OF title, authors, fileName, series ON books BEGIN ${refresh("new.id")} END",
        "CREATE TRIGGER IF NOT EXISTS ${TABLE}_bd AFTER DELETE ON books BEGIN DELETE FROM $TABLE WHERE docid=old.rowid; DELETE FROM $RANK WHERE r=old.rowid; END",
        // Outer statements' conflict clauses override a trigger's own: delete first.
        "CREATE TRIGGER IF NOT EXISTS ${RANK}_bi AFTER INSERT ON books BEGIN DELETE FROM $RANK WHERE r=new.rowid; INSERT INTO $RANK $RANK_ROW WHERE rowid=new.rowid; END",
        "CREATE TRIGGER IF NOT EXISTS ${RANK}_bu AFTER UPDATE OF lastOpenedAt, addedAt, title, authors, originalPublicationYear, publicationYear, series, seriesIndex ON books BEGIN DELETE FROM $RANK WHERE r=new.rowid; INSERT INTO $RANK $RANK_ROW WHERE rowid=new.rowid; END",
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

    /** Tests: forget the per-process verification so ensure() re-checks. */
    @Synchronized internal fun forget(db: AppDatabase) { ready.remove(db) }

    fun bookCount(db: AppDatabase): Int = db.openHelper.readableDatabase
        .query("SELECT count(*) FROM books").use { it.moveToFirst(); it.getInt(0) }

    /** Create, verify (row-for-row identity with books) and rebuild if needed. Idempotent. */
    @Synchronized fun ensure(db: AppDatabase) {
        if (ready[db] == true) return
        val started = PerfLog.now()
        var rebuilt = -1L
        val sql = db.openHelper.writableDatabase
        sql.beginTransaction()
        try {
            LEGACY_TRIGGERS.forEach { sql.execSQL("DROP TRIGGER IF EXISTS $it") }
            LEGACY.forEach { sql.execSQL("DROP TABLE IF EXISTS $it") }
            sql.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS $TABLE USING fts4(" +
                "id, title, authors, file, meta, synopsis, notindexed=id, tokenize=unicode61 \"remove_diacritics=1\")")
            sql.execSQL("CREATE TABLE IF NOT EXISTS $RANK(r INTEGER PRIMARY KEY, nul INTEGER NOT NULL, " +
                "opened INTEGER NOT NULL, added INTEGER NOT NULL, id TEXT NOT NULL, title TEXT NOT NULL, author TEXT NOT NULL, " +
                "ya INTEGER NOT NULL, yd INTEGER NOT NULL, sk INTEGER NOT NULL, ser TEXT NOT NULL, si REAL NOT NULL)")
            sql.execSQL("CREATE INDEX IF NOT EXISTS ${RANK}_recent ON $RANK(nul, opened DESC, added DESC, id)")
            sql.execSQL("CREATE INDEX IF NOT EXISTS ${RANK}_title ON $RANK(title COLLATE LOCALIZED, nul, opened DESC, added DESC, id)")
            sql.execSQL("CREATE INDEX IF NOT EXISTS ${RANK}_author ON $RANK(author COLLATE LOCALIZED, nul, opened DESC, added DESC, id)")
            sql.execSQL("CREATE INDEX IF NOT EXISTS ${RANK}_added ON $RANK(added DESC, nul, opened DESC, id)")
            sql.execSQL("CREATE INDEX IF NOT EXISTS ${RANK}_ya ON $RANK(ya, title COLLATE LOCALIZED, id)")
            sql.execSQL("CREATE INDEX IF NOT EXISTS ${RANK}_yd ON $RANK(yd DESC, title COLLATE LOCALIZED, id)")
            sql.execSQL("CREATE INDEX IF NOT EXISTS ${RANK}_series ON $RANK(sk, ser COLLATE LOCALIZED, si, title COLLATE LOCALIZED, id)")
            triggers.forEach(sql::execSQL)
            if (!consistent(sql)) {
                val rebuild = PerfLog.now()
                PerfLog.record("Índice de búsqueda v$VERSION: reconstrucción iniciada")
                sql.execSQL("DELETE FROM $TABLE")
                sql.execSQL("INSERT INTO $TABLE(docid,id,title,authors,file,meta,synopsis) $ROW")
                sql.execSQL("DELETE FROM $RANK")
                sql.execSQL("INSERT INTO $RANK $RANK_ROW")
                rebuilt = PerfLog.now() - rebuild
            }
            sql.setTransactionSuccessful()
        } finally { sql.endTransaction() }
        ready[db] = true
        val books = bookCount(db)
        PerfLog.record(if (rebuilt >= 0) "Índice de búsqueda v$VERSION reconstruido: $books libros; reconstrucción " +
            String.format(java.util.Locale.ROOT, "%.1f s", rebuilt / 1000.0) + ", total ${PerfLog.seconds(started)}"
            else "Índice de búsqueda v$VERSION comprobado sin reconstruir: $books libros en ${PerfLog.seconds(started)}")
    }

    private fun consistent(sql: SupportSQLiteDatabase): Boolean {
        fun count(q: String) = sql.query(q).use { it.moveToFirst(); it.getLong(0) }
        val books = count("SELECT count(*) FROM books")
        return count("SELECT count(*) FROM $TABLE") == books &&
            count("SELECT count(*) FROM $TABLE s JOIN books b ON b.rowid=s.docid AND b.id=s.id") == books &&
            count("SELECT count(*) FROM $RANK") == books &&
            count("SELECT count(*) FROM $RANK k JOIN books b ON b.rowid=k.r AND b.id=k.id") == books
    }

    /** Device view of a large library: only books with a local copy (a handful). */
    fun localDocuments(db: AppDatabase): List<CatalogSearchDocument> =
        db.bookDao().searchWindow(SimpleSQLiteQuery("$PROJECTION WHERE b.localPath != ''"))

    /** Filter dialog options without materialising the catalogue. */
    data class Names(val categories: List<String>, val tags: List<String>, val collections: List<String>,
                     val years: List<Int> = emptyList())
    fun names(db: AppDatabase): Names {
        fun list(sql: String) = db.query(SimpleSQLiteQuery(sql)).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
        return Names(
            list("SELECT DISTINCT c.name FROM categories c JOIN book_categories x ON x.categoryId=c.id ORDER BY c.name COLLATE LOCALIZED"),
            list("SELECT DISTINCT t.name FROM tags t JOIN book_tags x ON x.tagId=t.id ORDER BY t.name COLLATE LOCALIZED"),
            list("SELECT DISTINCT c.name FROM collections c JOIN collection_books x ON x.collectionId=c.id ORDER BY c.name COLLATE LOCALIZED"),
            // One row per decade (plus older years), not one per book.
            db.query(SimpleSQLiteQuery("SELECT DISTINCT CASE WHEN y < 1900 THEN y ELSE y / 10 * 10 END FROM " +
                "(SELECT coalesce(originalPublicationYear, publicationYear) AS y FROM books) WHERE y IS NOT NULL")).use { c ->
                buildList { while (c.moveToNext()) add(c.getInt(0)) } })
    }

    /** CentralCatalogue.missing over keyset batches; never a list of every book. */
    suspend fun missing(db: AppDatabase, verified: Set<String>?, limit: Int = 200): List<com.javierrb35.bibliotecaia.data.BookEntity> {
        val result = ArrayList<com.javierrb35.bibliotecaia.data.BookEntity>()
        var after = ""
        var inclusive = true
        while (result.size < limit) {
            val batch = db.backupDao().catalogueBooks(after, inclusive, 512)
            if (batch.isEmpty()) break
            batch.filterTo(result) { !com.javierrb35.bibliotecaia.backup.CentralCatalogue.local(it) &&
                (verified == null || it.contentHash !in verified) }
            after = batch.last().contentHash
            inclusive = false
        }
        return result.take(limit)
    }

    data class Request(val query: String, val status: String, val favorite: Boolean,
                       val collectionId: String, val filters: LibrarySearch.Filters)

    /** FTS expression of normalized word prefixes (AND); null for an empty query. */
    fun match(raw: String, column: String? = null): String? {
        val terms = LibrarySearch.normalize(raw).split(' ').filter { it.isNotEmpty() }.distinct()
        if (terms.isEmpty()) return null
        return terms.joinToString(" ") { (if (column != null) "$column:" else "") + it + "*" }
    }

    private fun where(request: Request, args: MutableList<Any>): String {
        val clauses = ArrayList<String>()
        match(request.query)?.let {
            clauses += "b.rowid IN (SELECT docid FROM $TABLE WHERE $TABLE MATCH ?)"; args += it
        }
        if (request.status != "ALL") { clauses += "b.readingStatus = ?"; args += request.status }
        if (request.favorite || request.filters.favorite) clauses += "b.favorite = 1"
        if (request.collectionId.isNotEmpty()) {
            clauses += "EXISTS (SELECT 1 FROM collection_books cb WHERE cb.bookId=b.id AND cb.collectionId=?)"
            args += request.collectionId
        }
        val f = request.filters
        if (f.category.isNotEmpty()) {
            clauses += "EXISTS (SELECT 1 FROM book_categories x JOIN categories c ON c.id=x.categoryId WHERE x.bookId=b.id AND c.name=?)"
            args += f.category
        }
        if (f.tag.isNotEmpty()) {
            clauses += "EXISTS (SELECT 1 FROM book_tags x JOIN tags t ON t.id=x.tagId WHERE x.bookId=b.id AND t.name=?)"
            args += f.tag
        }
        if (f.collection.isNotEmpty()) {
            clauses += "EXISTS (SELECT 1 FROM collection_books x JOIN collections c ON c.id=x.collectionId WHERE x.bookId=b.id AND c.name=?)"
            args += f.collection
        }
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
            "year_asc" -> if (ranked) "k.ya, k.title COLLATE LOCALIZED, k.id"
                else "coalesce(b.originalPublicationYear, b.publicationYear, 99999), b.title COLLATE LOCALIZED, b.id"
            "year_desc" -> if (ranked) "k.yd DESC, k.title COLLATE LOCALIZED, k.id"
                else "coalesce(b.originalPublicationYear, b.publicationYear, -99999) DESC, b.title COLLATE LOCALIZED, b.id"
            "series" -> if (ranked) "k.sk, k.ser COLLATE LOCALIZED, k.si, k.title COLLATE LOCALIZED, k.id"
                else "coalesce(b.series,'') = '', coalesce(b.series,'') COLLATE LOCALIZED, coalesce(b.seriesIndex, 1e9), b.title COLLATE LOCALIZED, b.id"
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
        val filter = where(request, args)
        // Text queries are driven by the FTS row set; browsing by indexed sort keys.
        val ranked = match(request.query) == null
        val sort = order(request, args, ranked)
        args += limit; args += offset
        // Two phases: sort/slice only row ids (cheap), then project the bounded
        // window. Projecting first would evaluate every correlated subquery for
        // all books before sorting (4,2 s at 160k on a Pixel 7a emulator).
        val inner = if (ranked) "SELECT k.r AS r FROM $RANK k JOIN books b ON b.rowid = k.r$filter$sort LIMIT ? OFFSET ?"
            else "SELECT b.rowid AS r FROM books b$filter$sort LIMIT ? OFFSET ?"
        val outer = order(request, args)
        return db.bookDao().searchWindow(SimpleSQLiteQuery(
            "$PROJECTION JOIN ($inner) w ON w.r = b.rowid$outer", args.toTypedArray()))
    }
}
