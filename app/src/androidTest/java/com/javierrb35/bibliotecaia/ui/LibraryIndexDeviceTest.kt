package com.javierrb35.bibliotecaia.ui

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.data.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** #193 large-library index: same filters as LibrarySearch, bounded windows. */
@RunWith(AndroidJUnit4::class)
class LibraryIndexDeviceTest {
    private fun hash(i: Int) = "%064x".format(i)
    private fun book(i: Int, title: String, authors: String, status: ReadingStatus = ReadingStatus.PENDING,
                     favorite: Boolean = false, local: String = "", format: BookFormat = BookFormat.EPUB) =
        BookEntity("b$i", title, authors, format, "Archivo $i.${format.name.lowercase()}", local, hash(i), 10L + i, i.toLong(),
            readingStatus = status, favorite = favorite)

    private fun ids(db: AppDatabase, q: String, filters: LibrarySearch.Filters = LibrarySearch.Filters(sort = "recent"),
                    status: String = "ALL", favorite: Boolean = false, collection: String = "") =
        LibraryIndex.window(db, LibraryIndex.Request(q, status, favorite, collection, filters), 0, 1000).map { it.book.id }.toSet()

    @Test fun yearAndSeriesSortsPeriodFilterAndSeriesSearch() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val dao = db.backupDao()
            dao.insertBooksIgnore(listOf(
                book(1, "Sin año", "A"),
                book(2, "Quijote", "Cervantes").copy(originalPublicationYear = 1605),
                book(3, "Rayuela", "Cortázar").copy(publicationYear = 1963),
                book(4, "Segundo", "Autora").copy(publicationYear = 2001, series = "Saga Lunar", seriesIndex = 2.0),
                book(5, "Primero", "Autora").copy(publicationYear = 1999, series = "Saga Lunar", seriesIndex = 1.0)))
            fun order(sort: String, q: String = "") = LibraryIndex.window(db,
                LibraryIndex.Request(q, "ALL", false, "", LibrarySearch.Filters(sort = sort)), 0, 1000).map { it.book.id }
            assertEquals(listOf("b2", "b3", "b5", "b4", "b1"), order("year_asc"))
            assertEquals(listOf("b4", "b5", "b3", "b2", "b1"), order("year_desc"))
            assertEquals(listOf("b5", "b4"), order("series").take(2))
            assertEquals(listOf("b5", "b4"), order("series", "saga lunar"))
            assertEquals(listOf("b5", "b4"), order("year_asc", "lunar"))
            assertEquals(setOf("b3"), ids(db, "", LibrarySearch.Filters(decade = "1960-1969")))
            assertEquals(setOf("b2"), ids(db, "", LibrarySearch.Filters(decade = "0-1799")))
            assertEquals(listOf(1605, 1963, 1999, 2001), LibraryIndex.years(db))
            // Triggers keep the sort keys current when the year or series is filled in later.
            db.bookDao().update(requireNotNull(db.bookDao().findByHash(hash(1))).copy(publicationYear = 1500, series = "Aaa"))
            assertEquals("b1", order("year_asc").first())
            assertEquals("b1", order("series").first())
        } finally { db.close() }
    }

    @Test fun upgradeFromV1KeepsTheTextIndexAndAddsYearAndSeries() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            db.backupDao().insertBooksIgnore(listOf(book(1, "Uno", "A").copy(publicationYear = 1990),
                book(2, "Dos", "B").copy(publicationYear = 1950, series = "Saga Lunar", seriesIndex = 1.0),
                book(3, "Tres", "C")))
            LibraryIndex.ensure(db)
            // Index as left by the previous version: v1 sort table and triggers, no series index.
            val sql = db.openHelper.writableDatabase
            listOf("library_rank_v1_bi2", "library_rank_v1_bu2", "library_series_v1_bi", "library_series_v1_bu",
                "library_search_v1_bd2").forEach { sql.execSQL("DROP TRIGGER $it") }
            sql.execSQL("DROP TABLE library_rank_v1"); sql.execSQL("DROP TABLE library_series_v1")
            sql.execSQL("CREATE TABLE library_rank_v1(r INTEGER PRIMARY KEY, nul INTEGER NOT NULL, opened INTEGER NOT NULL, " +
                "added INTEGER NOT NULL, id TEXT NOT NULL, title TEXT NOT NULL, author TEXT NOT NULL)")
            sql.execSQL("INSERT INTO library_rank_v1 SELECT rowid, lastOpenedAt IS NULL, coalesce(lastOpenedAt,0), addedAt, id, title, coalesce(authors,'') FROM books")
            val rankRow = "SELECT rowid, lastOpenedAt IS NULL, coalesce(lastOpenedAt,0), addedAt, id, title, coalesce(authors,'') FROM books"
            sql.execSQL("CREATE TRIGGER library_rank_v1_bi AFTER INSERT ON books BEGIN DELETE FROM library_rank_v1 WHERE r=new.rowid; INSERT INTO library_rank_v1 $rankRow WHERE rowid=new.rowid; END")
            sql.execSQL("CREATE TRIGGER library_rank_v1_bu AFTER UPDATE OF lastOpenedAt, addedAt, title, authors ON books BEGIN DELETE FROM library_rank_v1 WHERE r=new.rowid; INSERT INTO library_rank_v1 $rankRow WHERE rowid=new.rowid; END")
            sql.execSQL("CREATE TRIGGER library_search_v1_bd AFTER DELETE ON books BEGIN DELETE FROM library_search_v1 WHERE docid=old.rowid; DELETE FROM library_rank_v1 WHERE r=old.rowid; END")
            // Marker: survives only if the (slow) text index is not rebuilt.
            sql.execSQL("UPDATE library_search_v1 SET title='centinela' WHERE id='b2'")
            LibraryIndex.forget(db)
            assertEquals(setOf("b2"), ids(db, "centinela"))
            val asc = LibraryIndex.window(db, LibraryIndex.Request("", "ALL", false, "", LibrarySearch.Filters(sort = "year_asc")), 0)
            assertEquals(listOf("b2", "b1", "b3"), asc.map { it.book.id })
            assertEquals(setOf("b2"), ids(db, "lunar"))
            db.openHelper.writableDatabase.execSQL("DELETE FROM books WHERE id='b3'")
            assertEquals(setOf("b1", "b2"), ids(db, ""))
            // New books and later edits keep the upgraded keys current.
            db.backupDao().insertBooksIgnore(listOf(book(4, "Cuatro", "D").copy(publicationYear = 1900)))
            db.bookDao().update(requireNotNull(db.bookDao().findByHash(hash(1))).copy(publicationYear = 1800))
            val again = LibraryIndex.window(db, LibraryIndex.Request("", "ALL", false, "", LibrarySearch.Filters(sort = "year_asc")), 0)
            assertEquals(listOf("b1", "b4", "b2"), again.map { it.book.id })
        } finally { db.close() }
    }

    @Test fun accentCasePrefixFiltersTriggersWindowsAndRebuild() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            LibraryIndex.ensure(db)
            val dao = db.backupDao()
            dao.insertCategoriesIgnore(listOf(CategoryEntity("c1", "Novela histórica")))
            dao.insertTagsIgnore(listOf(TagEntity("t1", "Clásicos")))
            dao.insertCollectionsIgnore(listOf(CollectionEntity("k1", "Pendientes", 1)))
            dao.insertBooksIgnore(listOf(
                book(1, "Cien años de soledad", "Gabriel García Márquez", ReadingStatus.READING, favorite = true),
                book(2, "El otoño del patriarca", "Gabriel García Márquez", local = "/data/x.epub"),
                book(3, "Rayuela", "Julio Cortázar", format = BookFormat.MOBI),
                book(4, "Ficciones", "Jorge Luis Borges")))
            dao.insertBookCategoriesIgnore(listOf(BookCategoryCrossRef("b3", "c1")))
            dao.insertBookTagsIgnore(listOf(BookTagCrossRef("b4", "t1")))
            dao.insertCollectionBooksIgnore(listOf(CollectionBookCrossRef("k1", "b2")))
            db.synopsisDao().insertIgnore(listOf(BookSynopsisEntity("b4", "Laberintos y espejos", "calibre", 1, false)))
            // Accent/case-insensitive, word prefixes, all fields.
            assertEquals(setOf("b1", "b2"), ids(db, "GARCIA marquez"))
            assertEquals(setOf("b1", "b2"), ids(db, "garc"))
            assertEquals(setOf("b3"), ids(db, "cortazar"))
            assertEquals(setOf("b3"), ids(db, "historica"))
            assertEquals(setOf("b4"), ids(db, "clasicos"))
            assertEquals(setOf("b4"), ids(db, "laberinto"))
            assertEquals(setOf("b2"), ids(db, "pendientes"))
            assertEquals(setOf("b1"), ids(db, "anos soledad"))
            assertTrue(ids(db, "inexistente").isEmpty())
            // Filters identical to LibrarySearch semantics.
            assertEquals(setOf("b1"), ids(db, "", status = "READING"))
            assertEquals(setOf("b1"), ids(db, "", favorite = true))
            assertEquals(setOf("b2"), ids(db, "", collection = "k1"))
            assertEquals(setOf("b3"), ids(db, "", LibrarySearch.Filters(category = "Novela histórica")))
            assertEquals(setOf("b4"), ids(db, "", LibrarySearch.Filters(tag = "Clásicos")))
            assertEquals(setOf("b2"), ids(db, "", LibrarySearch.Filters(collection = "Pendientes")))
            // The same books in every order, when searching too, and in the count.
            for (sort in LibrarySearch.SORT_LABELS.keys) for ((filters, expected) in listOf(
                LibrarySearch.Filters(category = "Novela histórica", sort = sort) to "b3",
                LibrarySearch.Filters(tag = "Clásicos", sort = sort) to "b4",
                LibrarySearch.Filters(collection = "Pendientes", sort = sort) to "b2")) {
                assertEquals(setOf(expected), ids(db, "", filters))
                assertEquals(1, LibraryIndex.count(db, LibraryIndex.Request("", "ALL", false, "", filters)))
            }
            assertEquals(setOf("b2"), ids(db, "garcia", LibrarySearch.Filters(collection = "Pendientes")))
            assertTrue(ids(db, "", LibrarySearch.Filters(tag = "Clásicos", category = "Novela histórica")).isEmpty())
            assertEquals(LibraryIndex.Names(listOf("Novela histórica"), listOf("Clásicos"), listOf("Pendientes")),
                LibraryIndex.names(db))
            assertEquals(setOf("b3"), ids(db, "", LibrarySearch.Filters(format = "MOBI")))
            assertEquals(setOf("b2"), ids(db, "", LibrarySearch.Filters(availability = "local")))
            assertEquals(setOf("b1", "b3", "b4"), ids(db, "", LibrarySearch.Filters(availability = "remote")))
            assertEquals(2, LibraryIndex.count(db, LibraryIndex.Request("garcia", "ALL", false, "", LibrarySearch.Filters())))
            // Relevance: title hit before author/synopsis hits.
            dao.insertBooksIgnore(listOf(book(5, "Borges y yo", "Otro autor")))
            val ranked = LibraryIndex.window(db, LibraryIndex.Request("borges", "ALL", false, "", LibrarySearch.Filters()), 0)
            assertEquals("b5", ranked.first().book.id)
            // Triggers keep the index current.
            db.bookDao().update(db.bookDao().findById("b3")!!.copy(title = "Los premios"))
            assertTrue(ids(db, "rayuela").isEmpty())
            assertEquals(setOf("b3"), ids(db, "premios"))
            dao.insertBookTagsIgnore(listOf(BookTagCrossRef("b3", "t1")))
            assertEquals(setOf("b3", "b4"), ids(db, "clasicos"))
            db.openHelper.writableDatabase.execSQL("UPDATE tags SET name='Esenciales' WHERE id='t1'")
            assertEquals(setOf("b3", "b4"), ids(db, "esenciales"))
            assertTrue(ids(db, "clasicos").isEmpty())
            db.openHelper.writableDatabase.execSQL("DELETE FROM books WHERE id='b4'")
            assertTrue(ids(db, "ficciones").isEmpty())
            // Windows concatenate to the full ordered result without duplicates.
            dao.insertBooksIgnore((10 until 700).map { book(it, "Serie $it", "Autor común") })
            val request = LibraryIndex.Request("autor comun", "ALL", false, "", LibrarySearch.Filters(sort = "title"))
            val all = (0 until 3).flatMap { LibraryIndex.window(db, request, it * 300).map { d -> d.book.id } }
            assertEquals(690, all.size)
            assertEquals(690, all.toSet().size)
            assertEquals(690, LibraryIndex.count(db, request))
            // A damaged index is detected and rebuilt.
            db.openHelper.writableDatabase.execSQL("DELETE FROM library_search_v1 WHERE id='b1'")
            assertFalse("a small library has no index to compare", LibraryIndex.verify(db))
            dao.insertBooksIgnore((1000..LibraryIndex.LARGE_LIBRARY + 1000).map { book(it, "Relleno $it", "Otra") })
            LibraryIndex.forget(db)
            // Opening the list trusts the triggers; the comparison runs later and repairs it.
            assertTrue(ids(db, "soledad").isEmpty())
            assertTrue(LibraryIndex.verify(db))
            assertEquals(setOf("b1"), ids(db, "soledad"))
            assertFalse(LibraryIndex.verify(db))
        } finally { db.close() }
    }

    /** Device view and «Continuar leyendo»: found without scanning 152.604 rows, and always current. */
    @Test fun shelfFollowsDownloadsOpeningsRemovalsAndReplacements() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        fun local() = LibraryIndex.localDocuments(db).map { it.book.id }.toSet()
        fun opened() = LibraryIndex.recentlyOpened(db, 10).map { it.id }
        try {
            val dao = db.backupDao()
            // Books that were there before the shelf existed.
            dao.insertBooksIgnore(listOf(book(1, "Uno", "A", local = "/x/1"), book(2, "Dos", "B"),
                book(3, "Tres", "C").copy(lastOpenedAt = 30)))
            assertEquals(setOf("b1"), local())
            assertEquals(listOf("b3"), opened())
            // Later changes, through Room and plain SQL.
            dao.insertBooksIgnore(listOf(book(4, "Cuatro", "D", local = "/x/4").copy(lastOpenedAt = 40)))
            db.bookDao().update(requireNotNull(db.bookDao().findById("b2")).copy(localPath = "/x/2", lastOpenedAt = 50))
            assertEquals(setOf("b1", "b2", "b4"), local())
            assertEquals(listOf("b2", "b4", "b3"), opened())
            val sql = db.openHelper.writableDatabase
            sql.execSQL("UPDATE books SET localPath='' WHERE id='b1'")
            sql.execSQL("DELETE FROM books WHERE id='b4'")
            sql.execSQL("INSERT OR REPLACE INTO books SELECT * FROM books WHERE id='b2'")
            assertEquals(setOf("b2"), local())
            assertEquals(listOf("b2", "b3"), opened())
            // The lookup goes through the shelf, never over every book.
            val plan = sql.query("EXPLAIN QUERY PLAN SELECT b.* FROM books b WHERE b.id IN (SELECT id FROM library_shelf_v1) AND b.localPath != ''")
                .use { c -> buildList { while (c.moveToNext()) add(c.getString(3)) } }
            assertTrue(plan.toString(), plan.any { it.contains("USING INDEX sqlite_autoindex_books_1") })
            // A damaged shelf is found and repaired by the background check.
            dao.insertBooksIgnore((1000..LibraryIndex.LARGE_LIBRARY + 1000).map { book(it, "Relleno $it", "Otra") })
            sql.execSQL("DELETE FROM library_shelf_v1")
            assertTrue(local().isEmpty())
            assertTrue(LibraryIndex.verify(db))
            assertEquals(setOf("b2"), local())
        } finally { db.close() }
    }

    /** Missing originals: off the main thread, hash set read lazily, same result as CentralCatalogue.missing. */
    @Test fun missingOriginalsRunOffTheMainThread() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val file = java.io.File(context.cacheDir, "missing-local.epub").apply { writeText("x") }
            db.backupDao().insertBooksIgnore((1..3000).map { book(it, "Libro $it", "A") } +
                book(3001, "Local", "B", local = file.path) + book(3002, "Faltante", "C"))
            val verified = (1..3001).map { hash(it) }.toSet()
            var thread: Thread? = null
            val missing = LibraryIndex.missing(db, { thread = Thread.currentThread(); verified })
            assertEquals(listOf("b3002"), missing.map { it.id })
            assertNotEquals(android.os.Looper.getMainLooper().thread, thread)
            assertEquals(listOf("b1"), LibraryIndex.missing(db, { emptySet() }, limit = 1).map { it.id })
            assertTrue(LibraryIndex.missing(db, { verified + hash(3002) }, limit = 1).isEmpty())
            file.delete()
        } finally { db.close() }
    }
}
