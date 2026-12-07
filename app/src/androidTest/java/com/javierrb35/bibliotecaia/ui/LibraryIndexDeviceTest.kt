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
            LibraryIndex.forget(db)
            assertEquals(setOf("b1"), ids(db, "soledad"))
        } finally { db.close() }
    }
}
