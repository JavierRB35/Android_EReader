package com.javierrb35.bibliotecaia.analytics

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.data.AnnotationEntity
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.BookEntity
import com.javierrb35.bibliotecaia.data.BookFormat
import com.javierrb35.bibliotecaia.data.BookSynopsisEntity
import com.javierrb35.bibliotecaia.data.ReadingStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * «Mi lectura» y «Notas» no cargan el catálogo entero de la biblioteca: solo los
 * libros propios del lector y los que nombra un registro de lectura.
 */
@RunWith(AndroidJUnit4::class)
class ReadingCatalogueDeviceTest {
    private fun book(n: Int, path: String = "", status: ReadingStatus = ReadingStatus.PENDING,
                     opened: Long? = null, favorite: Boolean = false) =
        BookEntity("rc-$n", "Obra $n", "Autor $n", BookFormat.EPUB, "f$n.epub", path,
            "%064x".format(n), 1, 1, lastOpenedAt = opened, readingStatus = status, favorite = favorite)

    @Test fun onlyTheReadersOwnBooksAndThoseNamedByReadingRecordsAreLoaded() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val untouched = (1..40).map { book(it) }
            val downloaded = book(101, path = "/data/none/f101.epub")
            val opened = book(102, opened = 5)
            val finished = book(103, status = ReadingStatus.FINISHED)
            val favourite = book(104, favorite = true)
            val annotated = book(105)
            val historical = book(106)
            runBlocking {
                (untouched + downloaded + opened + finished + favourite + annotated + historical)
                    .forEach { db.bookDao().insert(it) }
                db.synopsisDao().save(BookSynopsisEntity(downloaded.id, "Argumento largo", "test", 1, false))
                db.readingDao().insertAnnotation(AnnotationEntity("rc-note", annotated.id, null, "", "Nota",
                    "NOTE", 0, 1, 1))
            }
            db.openHelper.writableDatabase.execSQL(
                "INSERT INTO reading_analytics_edits(id, kind, payload, revision, writer) VALUES (?,?,?,?,?)",
                arrayOf<Any>("historical:rc", "HISTORICAL",
                    """{"bookHash":"${historical.contentHash}"}""", 1, "test"))
            val docs = runBlocking { ReadingCatalogue.load(db) }
            assertEquals(setOf(downloaded.id, opened.id, finished.id, favourite.id, annotated.id, historical.id),
                docs.map { it.book.id }.toSet())
            // The panel never needs the synopsis; the library screen still reads it.
            assertTrue(docs.all { it.synopsis == null })
            assertEquals("Argumento largo", runBlocking { db.bookDao().searchDocuments().first() }
                .single { it.book.id == downloaded.id }.synopsis)
            // «Notas»: only books with notes are observed.
            assertEquals(listOf(annotated.id), runBlocking { db.bookDao().observeAnnotated().first() }.map { it.id })
            assertNull(docs.firstOrNull { it.book.id == untouched.first().id })
        } finally { db.close() }
    }
}
