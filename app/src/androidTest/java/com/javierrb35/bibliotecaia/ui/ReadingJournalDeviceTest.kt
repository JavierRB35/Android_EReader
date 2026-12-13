package com.javierrb35.bibliotecaia.ui

import android.content.Intent
import android.widget.EditText
import android.widget.RatingBar
import android.widget.TextView
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.R
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.BookEntity
import com.javierrb35.bibliotecaia.data.BookFormat
import com.javierrb35.bibliotecaia.data.ReadingJournal
import com.javierrb35.bibliotecaia.data.ReadingStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.util.UUID

/** «Mi lectura»: la valoración y una lectura se guardan en Room y se resumen en la ficha. */
@RunWith(AndroidJUnit4::class)
class ReadingJournalDeviceTest {
    private fun <T> await(what: String, probe: () -> T?): T {
        val until = android.os.SystemClock.uptimeMillis() + 10_000
        while (android.os.SystemClock.uptimeMillis() < until) {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            probe()?.let { return it }
            Thread.sleep(50)
        }
        throw AssertionError(what)
    }

    @Test fun ratingCommentAndReadingAreSavedAndSummarisedOnTheBookScreen() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val db = AppDatabase.get(context)
        val bookId = UUID.randomUUID().toString()
        val hash = (bookId + bookId).replace("-", "")
        runBlocking {
            db.bookDao().insert(BookEntity(id = bookId, title = "Libro valorado", authors = null,
                format = BookFormat.EPUB, fileName = "valorado.epub", localPath = "",
                contentHash = hash, sizeBytes = 0L, addedAt = 1L))
        }
        val journal = instrumentation.startActivitySync(
            Intent(context, ReadingJournalActivity::class.java)
                .putExtra(ReadingJournalActivity.EXTRA_BOOK_ID, bookId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        ) as ReadingJournalActivity
        var detail: BookDetailActivity? = null
        try {
            await("La pantalla no cargó el libro") {
                var ready = false
                instrumentation.runOnMainSync {
                    ready = journal.findViewById<TextView>(R.id.readingJournalReviewDate).text
                        .toString() == "Aún no has valorado este libro."
                }
                if (ready) true else null
            }
            instrumentation.runOnMainSync {
                journal.findViewById<RatingBar>(R.id.readingJournalRating).rating = 4.5f
                journal.findViewById<EditText>(R.id.readingJournalComment).setText("Muy recomendable")
                journal.findViewById<android.view.View>(R.id.readingJournalSaveReview).performClick()
            }
            val review = await("No se guardó la valoración") {
                runBlocking { ReadingJournal(db, "t").load(hash).review }
            }
            assertEquals(9, review.halfStars)
            assertEquals("Muy recomendable", review.comment)

            instrumentation.runOnMainSync {
                journal.findViewById<android.view.View>(R.id.readingJournalAddReading).performClick()
            }
            onView(withText("Guardar")).inRoot(isDialog()).perform(click())
            val reading = await("No se guardó la lectura") {
                runBlocking { ReadingJournal(db, "t").load(hash).readings.firstOrNull() }
            }
            assertEquals(LocalDate.now(), reading.record.date)
            await("El libro no quedó como Leído") {
                runBlocking { db.bookDao().findById(bookId) }?.takeIf { it.readingStatus == ReadingStatus.FINISHED }
            }

            instrumentation.runOnMainSync { journal.finish() }
            detail = instrumentation.startActivitySync(
                Intent(context, BookDetailActivity::class.java).putExtra("book_id", bookId)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ) as BookDetailActivity
            val shown = detail!!
            await("La ficha no muestra el resumen de Mi lectura") {
                var text = ""
                instrumentation.runOnMainSync {
                    text = shown.findViewById<TextView>(R.id.txtReadingJournal).text.toString()
                }
                text.takeIf { it == "4,5/5 · 1 lectura" }
            }
            assertTrue(shown.findViewById<android.view.View>(R.id.btnReadingJournal).isShown)
        } finally {
            instrumentation.runOnMainSync {
                journal.finish()
                detail?.finish()
            }
            runBlocking { db.backupDao().deleteBookRow(bookId) }
        }
    }
}
