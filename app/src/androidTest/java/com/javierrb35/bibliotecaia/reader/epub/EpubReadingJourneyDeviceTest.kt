@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)

package com.javierrb35.bibliotecaia.reader.epub

import android.content.Intent
import android.os.SystemClock
import android.view.MotionEvent
import android.text.Spanned
import android.text.Spannable
import com.javierrb35.bibliotecaia.reader.annotations.AnnotationHitSpan
import com.javierrb35.bibliotecaia.reader.annotations.MarkedTextTap
import com.javierrb35.bibliotecaia.reader.annotations.PlatformNoteTap
import android.text.style.BackgroundColorSpan
import android.text.style.UnderlineSpan
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.ScrollView
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.matcher.ViewMatchers.withHint
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.R
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.BookEntity
import com.javierrb35.bibliotecaia.data.BookFormat
import com.javierrb35.bibliotecaia.data.ReadingRepository
import com.javierrb35.bibliotecaia.ui.AnnotationEditor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Actual EPUB Activity + TextView annotations, reopening the stored book and
 * switching native/Readium reader surfaces without losing the native anchor.
 *
 * Readium cannot safely render all native UTF-16 offsets as DOM-CFI decorations.
 * This test does NOT claim annotation parity across the two representations.
 */
@RunWith(AndroidJUnit4::class)
class EpubReadingJourneyDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val database get() = AppDatabase.get(context)

    private fun waitUntil(message: String, check: () -> Boolean) {
        repeat(120) {
            instrumentation.waitForIdleSync()
            if (check()) return
            Thread.sleep(100)
        }
        fail(message)
    }

    private fun chapterLoader(activity: EpubReaderActivity): TextView {
        val field = EpubReaderActivity::class.java.getDeclaredField("loading")
        field.isAccessible = true
        return field.get(activity) as TextView
    }

    private fun chapter(activity: EpubReaderActivity): NativeEpubText.Chapter? {
        val field = EpubReaderActivity::class.java.getDeclaredField("nativeChapter")
        field.isAccessible = true
        return field.get(activity) as? NativeEpubText.Chapter
    }

    private fun open(id: String): EpubReaderActivity {
        val activity = instrumentation.startActivitySync(
            Intent(context, EpubReaderActivity::class.java)
                .putExtra("book_id", id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        ) as EpubReaderActivity
        waitUntil("EPUB did not show a selectable real native text chapter") {
            val view = activity.findViewById<TextView>(R.id.epub_native_text)
            view.visibility == View.VISIBLE &&
                view.isTextSelectable && view.text.isNotBlank() &&
                chapter(activity)?.text == view.text.toString()
        }
        return activity
    }

    private fun marked(text: CharSequence, quote: String): Boolean {
        if (text !is Spanned) return false
        val begin = text.indexOf(quote)
        if (begin < 0) return false
        val end = begin + quote.length
        return text.getSpans(begin, end, BackgroundColorSpan::class.java).any {
            text.getSpanStart(it) <= begin && text.getSpanEnd(it) >= end
        } && text.getSpans(begin, end, UnderlineSpan::class.java).any {
            text.getSpanStart(it) <= begin && text.getSpanEnd(it) >= end
        }
    }

    /** «Aa» offers the other layout: the one named here is the layout NOT in use. */
    private fun switchLayout(activity: EpubReaderActivity, to: String) {
        instrumentation.runOnMainSync {
            EpubReaderActivity::class.java.getDeclaredMethod("settings")
                .apply { isAccessible = true }.invoke(activity)
        }
        onView(withText(to)).inRoot(isDialog())
            .perform(androidx.test.espresso.action.ViewActions.scrollTo(), click())
    }

    private fun adaptable(activity: EpubReaderActivity): Boolean =
        EpubReaderActivity::class.java.getDeclaredField("nativeMode")
            .apply { isAccessible = true }.getBoolean(activity)

    @Test fun historyPersistsInBothEpubSurfacesAndExcludesStoppedActivity() {
        val id = UUID.randomUUID().toString()
        val epub = File.createTempFile("reader-epub-history-", ".epub", context.cacheDir)
        instrumentation.context.assets.open("reader-sample.epub").use { input ->
            epub.outputStream().use { input.copyTo(it) }
        }
        val hash = java.security.MessageDigest.getInstance("SHA-256")
            .digest(epub.readBytes()).joinToString("") { "%02x".format(it) }
        val baseline = runBlocking { database.readingActivityDao().forBook(hash).map { it.id }.toSet() }
        fun rows() = runBlocking { database.readingActivityDao().forBook(hash).filter { it.id !in baseline } }
        val prefs = context.getSharedPreferences("epub_reader", android.content.Context.MODE_PRIVATE)
        val oldMode = prefs.all["native_selection"] as? Boolean
        prefs.edit().putBoolean("native_selection", true).commit()
        // The sample has a fixed hash: what an earlier run on this installation left behind
        // (the book and its activity, which no DAO deletes) must not block or feed this one.
        database.openHelper.writableDatabase.execSQL(
            "DELETE FROM reading_activity WHERE bookHash = ?", arrayOf(hash))
        runBlocking {
            database.bookDao().findByHash(hash)?.let { database.backupDao().deleteBookRow(it.id) }
            database.bookDao().insert(BookEntity(id = id, title = "Historial EPUB", authors = null,
                format = BookFormat.EPUB, fileName = epub.name, localPath = epub.absolutePath,
                contentHash = hash, sizeBytes = epub.length(), addedAt = System.currentTimeMillis()))
        }
        try {
            val intent = Intent(context, EpubReaderActivity::class.java).putExtra("book_id", id)
            androidx.test.core.app.ActivityScenario.launch<EpubReaderActivity>(intent).use { scenario ->
                lateinit var reader: EpubReaderActivity
                scenario.onActivity { reader = it }
                waitUntil("Native EPUB must be visible and focused") {
                    reader.hasWindowFocus() &&
                        chapterLoader(reader).visibility == View.GONE &&
                        reader.findViewById<TextView>(R.id.epub_native_text).let {
                            it.isShown && it.layout != null && it.text.isNotBlank()
                        }
                }
                // Sample two explicit foreground interaction boundaries. The production
                // observer reads the actual reader, not a supplied fake viewport.
                val nativeStart = System.currentTimeMillis()
                scenario.onActivity { it.onUserInteraction() }
                SystemClock.sleep(500)
                scenario.onActivity { it.onUserInteraction() }
                waitUntil("Native EPUB must persist visual reading history") {
                    rows().any { it.modality == "VISUAL_ESTIMATED" && it.startMs >= nativeStart }
                }

                scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                val stoppedFrom = System.currentTimeMillis()
                SystemClock.sleep(800)
                val stoppedUntil = System.currentTimeMillis()
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                scenario.onActivity { reader = it }
                waitUntil("EPUB must regain foreground focus after stop") { reader.hasWindowFocus() }
                switchLayout(reader, "Diseño original")
                waitUntil("Original layout must actually be visible and focused") {
                    reader.hasWindowFocus() && chapterLoader(reader).visibility == View.GONE &&
                        reader.findViewById<View>(R.id.epub_navigator).isShown &&
                        !adaptable(reader)
                }
                val originalStart = System.currentTimeMillis()
                scenario.onActivity { it.onUserInteraction() }
                SystemClock.sleep(600)
                scenario.onActivity { it.onUserInteraction() }
                waitUntil("Original Readium layout must persist visual activity") {
                    rows().any { it.modality == "VISUAL_ESTIMATED" && it.startMs >= originalStart }
                }

                // Recreate the actual Activity to cover lifecycle restart and restored mode.
                scenario.recreate()
                scenario.onActivity { reader = it }
                waitUntil("Original layout must recover after recreation") {
                    reader.hasWindowFocus() && chapterLoader(reader).visibility == View.GONE &&
                        reader.findViewById<View>(R.id.epub_navigator).isShown &&
                        !adaptable(reader)
                }
                val recreatedStart = System.currentTimeMillis()
                scenario.onActivity { it.onUserInteraction() }
                SystemClock.sleep(500)
                scenario.onActivity { it.onUserInteraction() }
                waitUntil("Recreated reader must persist a new foreground interval") {
                    rows().any { it.modality == "VISUAL_ESTIMATED" && it.startMs >= recreatedStart }
                }
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                val events = rows().sortedBy { it.startMs }
                assertTrue("No stopped-activity interior may be credited",
                    events.none { it.startMs < stoppedUntil - 100 && it.endMs > stoppedFrom + 100 })
                assertTrue("Reader instances and modalities must not overlap",
                    events.zipWithNext().all { (a, b) -> a.endMs <= b.startMs })
                assertTrue("Mode changes and recreation must not manufacture textual advance",
                    events.all { it.advance == null })
                assertTrue("Recreation and lifecycle restart must keep distinct sessions",
                    events.map { it.sessionId }.distinct().size >= 2)
            }
        } finally {
            if (oldMode == null) prefs.edit().remove("native_selection").commit()
            else prefs.edit().putBoolean("native_selection", oldMode).commit()
            epub.delete()
        }
    }

    @Test fun noteRendersInRealEpubAndSurvivesCloseReopenModeSwitchEditAndDelete() {
        val id = UUID.randomUUID().toString()
        val epub = File.createTempFile("reader-epub-journey-", ".epub", context.cacheDir)
        instrumentation.context.assets.open("reader-sample.epub").use { input ->
            epub.outputStream().use { input.copyTo(it) }
        }
        val prefs = context.getSharedPreferences("epub_reader", android.content.Context.MODE_PRIVATE)
        val wasNative = prefs.getBoolean("native_selection", true)
        prefs.edit().putBoolean("native_selection", true).commit()
        runBlocking {
            database.bookDao().insert(BookEntity(
                id = id, title = "EPUB prueba de anotación", authors = null,
                format = BookFormat.EPUB, fileName = epub.name,
                localPath = epub.absolutePath, contentHash = id.replace("-", ""),
                sizeBytes = epub.length(), addedAt = System.currentTimeMillis()
            ))
        }
        var active: EpubReaderActivity? = null
        var noteId: String? = null
        try {
            val reading = open(id)
            active = reading
            val first = requireNotNull(chapter(reading))
            val start = first.text.indexOfFirst { it.isLetterOrDigit() }.coerceAtLeast(0)
            val quote = first.text.substring(start, (start + 24).coerceAtMost(first.text.length))
            assertTrue(quote.isNotBlank())
            val locator = NativeEpubAnchors.locator(
                first.href, first.title, start, first.text.length, 0.0, quote
            )
            instrumentation.runOnMainSync {
                AnnotationEditor.show(reading, id, locator, quote, "NOTE")
            }
            onView(withHint("Tu nota (opcional al subrayar)"))
                .inRoot(isDialog())
                .perform(replaceText("Nota EPUB real"), closeSoftKeyboard())
            onView(withText("Guardar")).inRoot(isDialog()).perform(click())

            waitUntil("Saved EPUB note was not shown over its exact TextView selection") {
                val note = runBlocking {
                    database.readingDao().allNotes().firstOrNull {
                        it.bookId == id && it.quote == quote && it.deletedAt == null
                    }
                }
                noteId = note?.id
                note != null && marked(reading.findViewById<TextView>(R.id.epub_native_text).text, quote)
            }
            // Regression introduced in 0.1.40: simulated TextView re-render
            // strips transient hit spans while the persisted locator and
            // visible underline remain intact. Scriptura always opened the
            // saved note from its verified range in this situation.
            instrumentation.runOnMainSync {
                val view = reading.findViewById<TextView>(R.id.epub_native_text)
                val text = view.text as Spannable
                text.getSpans(0, text.length, AnnotationHitSpan::class.java)
                    .forEach { text.removeSpan(it) }
                assertTrue(marked(view.text, quote))
                assertTrue(MarkedTextTap.idsAt(view.text, start + 2).isEmpty())
            }
            // A normal tap on the painted note must open the modal.
            PlatformNoteTap.tapOnText(instrumentation,
                reading.findViewById(R.id.epub_native_text), start + 2)
            onView(withText("Tu nota")).inRoot(isDialog()).check(matches(isDisplayed()))
            onView(withText("Nota EPUB real")).inRoot(isDialog()).check(matches(isDisplayed()))
            onView(withText("Cerrar")).inRoot(isDialog()).perform(click())

            instrumentation.runOnMainSync { reading.finish() }
            instrumentation.waitForIdleSync()
            active = null

            val reopened = open(id)
            active = reopened
            waitUntil("Saved NOTE is no longer highlighted after reopening EPUB") {
                marked(reopened.findViewById<TextView>(R.id.epub_native_text).text, quote)
            }
            // A second entry point is mandatory when a vendor's native
            // selection toolbar does not deliver its action. The notebook
            // must READ the note, not force users into an editor.
            instrumentation.runOnMainSync {
                EpubReaderActivity::class.java.getDeclaredMethod("showAnnotations").apply {
                    isAccessible = true
                }.invoke(reopened)
            }
            // Tanda 5: the row shows the marked passage and, under it, what the reader wrote.
            // Each step opens another dialog: without inRoot, Espresso may settle on the reader
            // underneath, which has no focus while a dialog is up, and wait for it in vain.
            onView(withText(org.hamcrest.Matchers.allOf(
                org.hamcrest.Matchers.containsString("Nota · «$quote»"),
                org.hamcrest.Matchers.containsString("Nota EPUB real"))))
                .inRoot(isDialog()).perform(click())
            onView(withText("Leer anotación")).inRoot(isDialog()).perform(click())
            onView(withText("Nota EPUB real")).inRoot(isDialog()).check(matches(isDisplayed()))
            onView(withText("Cerrar")).inRoot(isDialog()).perform(click())
            switchLayout(reopened, "Diseño original")
            waitUntil("Maquetación Readium was not shown after switching modes") {
                reopened.findViewById<View>(R.id.epub_navigator).visibility == View.VISIBLE &&
                    !adaptable(reopened)
            }
            switchLayout(reopened, "Texto adaptable")
            waitUntil("Native EPUB mode must be really visible and ready before a touch") {
                val text = reopened.findViewById<TextView>(R.id.epub_native_text)
                adaptable(reopened) && text.isShown &&
                    chapterLoader(reopened).visibility == View.GONE &&
                    reopened.hasWindowFocus() && marked(text.text, quote)
            }

            // Platform-level tap, AFTER closing/reopening the book and switching
            // rendering modes. This goes through the Activity window, not a
            // synthetic dispatchTouchEvent() on the view or its ScrollView.
            PlatformNoteTap.tapOnText(instrumentation,
                reopened.findViewById(R.id.epub_native_text), start + 2)
            onView(withText("Tu nota")).inRoot(isDialog()).check(matches(isDisplayed()))
            onView(withText("Nota EPUB real")).inRoot(isDialog()).check(matches(isDisplayed()))
            onView(withText("Cerrar")).inRoot(isDialog()).perform(click())

            val saved = requireNotNull(runBlocking { database.readingDao().annotation(noteId!!) })
            instrumentation.runOnMainSync { AnnotationEditor.edit(reopened, saved) }
            onView(withHint("Tu nota (opcional al subrayar)"))
                .inRoot(isDialog())
                .perform(replaceText("Nota EPUB corregida"), closeSoftKeyboard())
            onView(withText("Guardar")).inRoot(isDialog()).perform(click())
            waitUntil("Edited EPUB note did not persist") {
                runBlocking { database.readingDao().annotation(noteId!!)?.body } ==
                    "Nota EPUB corregida"
            }
            assertEquals(1, runBlocking { database.readingDao().versions(noteId!!).size })
            runBlocking { ReadingRepository(context).setDeleted(noteId!!, true) }
            waitUntil("Deleted EPUB NOTE still paints the text") {
                !marked(reopened.findViewById<TextView>(R.id.epub_native_text).text, quote)
            }
        } finally {
            active?.let { activity ->
                instrumentation.runOnMainSync { activity.finish() }
                instrumentation.waitForIdleSync()
            }
            prefs.edit().putBoolean("native_selection", wasNative).commit()
            runBlocking {
                database.openHelper.writableDatabase.execSQL(
                    "DELETE FROM annotation_versions WHERE annotationId IN (SELECT id FROM annotations WHERE bookId=?)", arrayOf(id))
                database.openHelper.writableDatabase.execSQL(
                    "DELETE FROM annotations WHERE bookId=?", arrayOf(id))
                database.openHelper.writableDatabase.execSQL(
                    "DELETE FROM reading_positions WHERE bookId=?", arrayOf(id))
                database.openHelper.writableDatabase.execSQL(
                    "DELETE FROM books WHERE id=?", arrayOf(id))
            }
            epub.delete()
        }
    }
}
