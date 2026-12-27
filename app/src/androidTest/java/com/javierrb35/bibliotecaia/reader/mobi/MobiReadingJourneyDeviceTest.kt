package com.javierrb35.bibliotecaia.reader.mobi

import com.javierrb35.bibliotecaia.R
import com.javierrb35.bibliotecaia.reader.ColumnViews
import android.content.Intent
import android.os.SystemClock
import android.view.MotionEvent
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import android.text.Spanned
import android.text.Spannable
import com.javierrb35.bibliotecaia.reader.annotations.AnnotationHitSpan
import com.javierrb35.bibliotecaia.reader.annotations.MarkedTextTap
import com.javierrb35.bibliotecaia.reader.annotations.PlatformNoteTap
import android.text.style.BackgroundColorSpan
import android.text.style.UnderlineSpan
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.matcher.ViewMatchers.withHint
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.BookEntity
import com.javierrb35.bibliotecaia.data.BookFormat
import com.javierrb35.bibliotecaia.data.ReadingRepository
import com.javierrb35.bibliotecaia.ui.AnnotationEditor
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * Genuine reader view + native UI editor + PDF-independent MOBI text spans,
 * then close/reopen two independent books through the actual Activities.
 * This complements PR #18 (editor/Knowledge only) without duplicating it.
 */
@RunWith(AndroidJUnit4::class)
class MobiReadingJourneyDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val database get() = AppDatabase.get(context)
    private val notes get() = ReadingRepository(context)

    /** Books this run inserted: removed afterwards so the class can be repeated on one installation. */
    private val inserted = mutableListOf<String>()

    private fun forget(id: String) = runBlocking {
        database.backupDao().apply {
            deleteBookAnnotationVersions(id); deleteBookAnnotations(id); deleteBookPosition(id); deleteBookRow(id)
        }
    }

    @org.junit.After fun removeInsertedBooks() {
        inserted.forEach { runCatching { forget(it) } }
        inserted.clear()
    }

    /** A real tap on the centre brings the floating controls back without moving the text. */
    private fun showControls(activity: MobiReaderActivity) {
        fun find(view: View, label: String): View? {
            if (view is TextView && view.text.toString() == label) return view
            if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i), label)?.let { return it }
            return null
        }
        fun shown() = find(activity.window.decorView, "Aa")?.isShown == true
        if (shown()) return
        val scroll = requireNotNull(findScroll(activity))
        waitUntil("Reader must have focus before a tap") { activity.hasWindowFocus() }
        val bounds = android.graphics.Rect()
        var before = 0
        instrumentation.runOnMainSync { assertTrue(scroll.getGlobalVisibleRect(bounds)); before = scroll.scrollY }
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                bounds.exactCenterX(), bounds.exactCenterY(), 0)
            try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
        }
        waitUntil("A tap on the centre must show the reader controls") { shown() }
        assertEquals("Showing the controls must not move the reading point", before, scroll.scrollY)
        assertEquals("The text must keep the whole screen under the controls",
            (scroll.parent as View).height, scroll.height)
    }

    private fun fixture(title: String): File {
        val html = "<html><body><p>" +
            ((title + " contiene un texto de lectura y anotaciones verificables. ")
                .repeat(95)) + "</p></body></html>"
        val bytes = html.toByteArray(Charsets.UTF_8)
        val first = 96
        val headerSize = 244
        val data = ByteBuffer.allocate(first + headerSize + bytes.size)
            .order(ByteOrder.BIG_ENDIAN).apply {
                position(60); put("BOOKMOBI".toByteArray(Charsets.US_ASCII))
                putShort(76, 2); putInt(78, first); putInt(86, first + headerSize)
                putShort(first, 1); putInt(first + 4, bytes.size)
                putShort(first + 8, 1); putShort(first + 10, bytes.size.toShort())
                position(first + 16); put("MOBI".toByteArray(Charsets.US_ASCII))
                putInt(first + 20, headerSize - 16)
                putInt(first + 28, 65001); putInt(first + 36, 6)
                position(first + headerSize); put(bytes)
            }.array()
        return File.createTempFile("mobi-journey-", ".mobi", context.cacheDir).apply {
            writeBytes(data)
        }
    }

    private fun open(id: String): MobiReaderActivity {
        val activity = instrumentation.startActivitySync(
            Intent(context, MobiReaderActivity::class.java)
                .putExtra("book_id", id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        ) as MobiReaderActivity
        waitUntil("MOBI text was never rendered") {
            val s = findScroll(activity)
            s != null && ((ColumnViews.texts(s).firstOrNull()?.text?.length ?: 0) > 100)
        }
        return activity
    }

    private fun findScroll(activity: MobiReaderActivity): ScrollView? {
        fun visit(view: View): ScrollView? {
            if (view is com.javierrb35.bibliotecaia.reader.annotations.SavedMarkScrollView) return view
            if (view is ViewGroup) for (i in 0 until view.childCount) {
                visit(view.getChildAt(i))?.let { return it }
            }
            return null
        }
        return visit(activity.window.decorView)
    }

    private fun waitUntil(message: String, condition: () -> Boolean) = waitUntil({ message }, condition)

    private fun waitUntil(message: () -> String, condition: () -> Boolean) {
        repeat(90) {
            instrumentation.waitForIdleSync()
            if (condition()) return
            Thread.sleep(90)
        }
        fail(message())
    }

    private fun setup(id: String, file: File) = runBlocking {
        inserted += id
        database.bookDao().insert(BookEntity(
            id = id, title = "Libro $id", authors = null,
            format = BookFormat.MOBI, fileName = file.name,
            localPath = file.absolutePath, contentHash = id.replace("-", ""),
            sizeBytes = file.length(), addedAt = System.currentTimeMillis()
        ))
    }

    private fun finish(activity: MobiReaderActivity) {
        instrumentation.runOnMainSync { activity.finish() }
        instrumentation.waitForIdleSync()
    }

    private fun exactMark(text: CharSequence, quote: String): Boolean {
        if (text !is Spanned) return false
        val start = text.indexOf(quote)
        if (start < 0) return false
        val end = start + quote.length
        return text.getSpans(start, end, BackgroundColorSpan::class.java)
            .any { text.getSpanStart(it) <= start && text.getSpanEnd(it) >= end } &&
            text.getSpans(start, end, UnderlineSpan::class.java)
                .any { text.getSpanStart(it) <= start && text.getSpanEnd(it) >= end }
    }

    @Test fun automaticHistoryPersistsOnClosingVisibleMobi() {
        val id = UUID.randomUUID().toString()
        val hash = id.replace("-", "") + UUID.randomUUID().toString().replace("-", "")
        val file = fixture("Historial MOBI")
        inserted += id
        runBlocking {
            database.bookDao().insert(BookEntity(id = id, title = "Historial MOBI", authors = null,
                format = BookFormat.MOBI, fileName = file.name, localPath = file.absolutePath,
                contentHash = hash, sizeBytes = file.length(), addedAt = System.currentTimeMillis()))
        }
        var reader: MobiReaderActivity? = null
        try {
            val opened = open(id)
            reader = opened
            waitUntil("MOBI must be focused") { opened.hasWindowFocus() }
            instrumentation.runOnMainSync {
                val scroller = requireNotNull(findScroll(opened))
                val textView = ColumnViews.texts(scroller).first()
                val oldScroll = scroller.scrollY
                val oldStart = textView.selectionStart
                val oldEnd = textView.selectionEnd
                val window = requireNotNull(
                    com.javierrb35.bibliotecaia.analytics.VisibleReadingContent.from(textView, "mobi"))
                assertTrue(window.units > 0)
                assertTrue(window.end > window.start)
                assertTrue(window.end - window.start <= 16_384)
                assertEquals(oldScroll, scroller.scrollY)
                assertEquals(oldStart, textView.selectionStart)
                assertEquals(oldEnd, textView.selectionEnd)
                opened.onUserInteraction()
            }
            Thread.sleep(400)
            finish(opened)
            waitUntil("Visible MOBI activity must persist") {
                runBlocking { database.readingActivityDao().forBook(hash).any { it.modality == "VISUAL_ESTIMATED" } }
            }
        } finally {
            reader?.let { if (!it.isFinishing) finish(it) }
            file.delete()
        }
    }

    @Test fun realEditorAndHorizontalGesturePersistSeparateActivityWithoutPassiveDialogTime() {
        val id = UUID.randomUUID().toString()
        // Unique text, hence a unique hash: the activity rows of an earlier run (kept by hash,
        // with no delete in the DAO) must not be read as this run's.
        val file = fixture("Historial de modalidades " + id.take(8) + " " + "capítulo de lectura ".repeat(9))
        val hash = java.security.MessageDigest.getInstance("SHA-256")
            .digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        inserted += id
        runBlocking {
            // The hash is that of a fixed fixture: a copy left by an interrupted run must not block this one.
            database.bookDao().findByHash(hash)?.let { forget(it.id) }
            database.bookDao().insert(BookEntity(id = id, title = "Modalidades MOBI", authors = null,
                format = BookFormat.MOBI, fileName = file.name, localPath = file.absolutePath,
                contentHash = hash, sizeBytes = file.length(), addedAt = System.currentTimeMillis()))
        }
        var activity: MobiReaderActivity? = null
        try {
            val reader = open(id)
            activity = reader
            waitUntil("Reader must have focus before opening editor") { reader.hasWindowFocus() }
            val scroll = requireNotNull(findScroll(reader))
            val quote = "anotaciones verificables"
            val offset = ColumnViews.texts(scroll).first().text.indexOf(quote)
            assertTrue(offset >= 0)
            val locator = JSONObject().put("format", "MOBI").put("textVersion", 1)
                .put("offset", offset).toString()
            fun showEditor() {
                instrumentation.runOnMainSync {
                    AnnotationEditor.show(reader, id, locator, quote, "NOTE")
                }
                onView(withHint("Tu nota (opcional al subrayar)"))
                    .inRoot(isDialog()).check(matches(isDisplayed()))
            }
            showEditor()
            val passiveStart = System.currentTimeMillis()
            SystemClock.sleep(650)
            val passiveEnd = System.currentTimeMillis()
            onView(withText("Cancelar")).inRoot(isDialog()).perform(click())
            waitUntil("Reader must regain focus after cancelling editor") { reader.hasWindowFocus() }
            assertTrue("Untouched editor must not create annotation activity",
                runBlocking { database.readingActivityDao().forBook(hash).none { it.modality == "ANNOTATION" } })

            showEditor()
            val typingStart = System.currentTimeMillis()
            onView(withHint("Tu nota (opcional al subrayar)"))
                .inRoot(isDialog()).perform(replaceText("Reflexión de prueba de actividad"), closeSoftKeyboard())
            SystemClock.sleep(500)
            onView(withText("Guardar")).inRoot(isDialog()).perform(click())
            waitUntil("Editing a note must produce actual persisted ANNOTATION activity") {
                runBlocking { database.readingActivityDao().forBook(hash).any { it.modality == "ANNOTATION" } }
            }
            waitUntil("Reader must regain focus before horizontal navigation") { reader.hasWindowFocus() }
            val bounds = android.graphics.Rect()
            instrumentation.runOnMainSync { assertTrue(scroll.getGlobalVisibleRect(bounds)) }
            val y = bounds.exactCenterY()
            val downX = bounds.left + bounds.width() * .82f
            val moveX = bounds.left + bounds.width() * .50f
            val upX = bounds.left + bounds.width() * .18f
            val downTime = SystemClock.uptimeMillis()
            fun pointer(action: Int, x: Float) {
                val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
                try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
            }
            pointer(MotionEvent.ACTION_DOWN, downX)
            SystemClock.sleep(80)
            pointer(MotionEvent.ACTION_MOVE, moveX)
            SystemClock.sleep(350)
            pointer(MotionEvent.ACTION_UP, upX)
            waitUntil("Recognized horizontal gesture must produce actual persisted NAVIGATION activity") {
                runBlocking { database.readingActivityDao().forBook(hash).any { it.modality == "NAVIGATION" } }
            }
            finish(reader)
            activity = null
            val rows = runBlocking { database.readingActivityDao().forBook(hash) }
            val annotations = rows.filter { it.modality == "ANNOTATION" }
            val navigation = rows.filter { it.modality == "NAVIGATION" }
            assertTrue(annotations.isNotEmpty())
            assertTrue(navigation.isNotEmpty())
            assertTrue(annotations.all { it.startMs >= typingStart - 100 && it.advance == null })
            assertTrue(navigation.all { it.advance == null })
            assertTrue("No passive dialog interior may be credited as reading or annotation",
                rows.none { it.startMs < passiveEnd - 100 && it.endMs > passiveStart + 100 })
            assertTrue("Modalities must not overlap",
                rows.sortedBy { it.startMs }.zipWithNext().all { (a, b) -> a.endMs <= b.startMs })
            assertTrue("Note itself must still be stored",
                runBlocking { database.readingDao().allNotes().any {
                    it.bookId == id && it.body == "Reflexión de prueba de actividad" && it.deletedAt == null
                } })
        } finally {
            activity?.let { if (!it.isFinishing) finish(it) }
            file.delete()
        }
    }

    /** Revisión UX 1.0: the MOBI reader behaves like the EPUB one in what the reader sees first. */
    @Test fun readerChromeMatchesEpubBackArrowPercentSharedThemeAndOneTapBookmark() {
        val id = UUID.randomUUID().toString()
        val file = fixture("Lector equiparable")
        val prefs = context.getSharedPreferences("mobi_reader", android.content.Context.MODE_PRIVATE)
        val shared = context.getSharedPreferences("epub_reader", android.content.Context.MODE_PRIVATE)
        val size = prefs.all["size"] as? Float
        val ownTheme = prefs.all["theme"] as? Int
        val sharedTheme = shared.all["theme"] as? Int
        shared.edit().remove("margins").commit()
        prefs.edit().putFloat("size", 22f).putInt("theme", 0).commit()
        // The theme chosen in the EPUB reader is inherited, whatever MOBI had stored.
        shared.edit().putInt("theme", 3).commit()
        setup(id, file)
        var activity: MobiReaderActivity? = null
        try {
            val opened = open(id)
            activity = opened
            val reader = ColumnViews.texts(requireNotNull(findScroll(opened))).first()
            assertEquals(com.javierrb35.bibliotecaia.reader.ReaderPalette.LIGHT.foreground, reader.currentTextColor)
            // Full screen: once the text is on screen the controls are out of the way.
            onView(withText("Aa")).check(matches(org.hamcrest.Matchers.not(isDisplayed())))
            showControls(opened)
            onView(androidx.test.espresso.matcher.ViewMatchers.withContentDescription("Volver a la biblioteca"))
                .check(matches(isDisplayed()))
            onView(withText("Volver")).check(androidx.test.espresso.assertion.ViewAssertions.doesNotExist())
            onView(withText("Aa")).perform(click())
            // 22 sp is shown as a percentage of the default 20 sp, as in EPUB.
            onView(withText("Tu lectura · letra 110 %")).inRoot(isDialog()).check(matches(isDisplayed()))
            onView(withText("Sepia")).inRoot(isDialog()).perform(click())
            instrumentation.waitForIdleSync()
            assertEquals(2, shared.getInt("theme", -1))
            assertEquals(com.javierrb35.bibliotecaia.reader.ReaderPalette.SEPIA.foreground, reader.currentTextColor)
            // The panel stays open and takes the theme just chosen, like every reader dialog.
            onView(withText("Tu lectura · letra 110 %")).inRoot(isDialog()).check { view, _ ->
                assertEquals(com.javierrb35.bibliotecaia.reader.ReaderPalette.SEPIA.foreground,
                    (view as TextView).currentTextColor)
            }
            onView(withText("Sepia")).inRoot(isDialog()).check { view, _ ->
                assertEquals(com.javierrb35.bibliotecaia.reader.ReaderPalette.SEPIA.foreground,
                    (view as TextView).currentTextColor)
            }
            // Same page options as EPUB: one tap each, seen at once behind the panel.
            val narrow = reader.paddingLeft
            onView(withText("Anchos")).inRoot(isDialog())
                .perform(androidx.test.espresso.action.ViewActions.scrollTo(), click())
            instrumentation.waitForIdleSync()
            assertTrue("Wider margins must reach the page at once", reader.paddingLeft > narrow)
            assertEquals(2, shared.getInt("margins", -1))
            onView(withText(R.string.reader_settings_done)).inRoot(isDialog()).perform(click())
            showControls(opened)
            val tapped = SystemClock.uptimeMillis()
            onView(withText("Marcador")).perform(click())
            val took = SystemClock.uptimeMillis() - tapped
            waitUntil({ "One tap must save a bookmark without opening an editor " +
                "(click took $took ms, reader focused: ${opened.hasWindowFocus()})" }) {
                runBlocking { database.readingDao().observeAnnotations(id).first() }.any { it.kind == "BOOKMARK" }
            }
            // Tanda 5: MOBI has its own «Notas» list, as EPUB does.
            showControls(opened)
            onView(withText("Notas")).perform(click())
            onView(withText("Marcador · Punto de lectura")).inRoot(isDialog()).check(matches(isDisplayed()))
            onView(withText("Cerrar")).inRoot(isDialog()).perform(click())
        } finally {
            activity?.let { if (!it.isFinishing) finish(it) }
            prefs.edit().apply {
                if (size == null) remove("size") else putFloat("size", size)
                if (ownTheme == null) remove("theme") else putInt("theme", ownTheme)
            }.commit()
            shared.edit().remove("margins").apply { if (sharedTheme == null) remove("theme") else putInt("theme", sharedTheme) }.commit()
            file.delete()
        }
    }

    @Test fun adjustsFontRepeatedlyWithoutReopeningMenu() {
        val id = UUID.randomUUID().toString()
        val file = fixture("Tamaño de lectura")
        val prefs = context.getSharedPreferences("mobi_reader", android.content.Context.MODE_PRIVATE)
        val original = prefs.all["size"] as? Float
        prefs.edit().putFloat("size", 20f).commit()
        setup(id, file)
        var activity: MobiReaderActivity? = null
        try {
            val opened = open(id)
            activity = opened
            val reader = ColumnViews.texts(requireNotNull(findScroll(opened))).first()
            val before = reader.textSize
            val scroll = requireNotNull(findScroll(opened))
            val originalText = reader.text.toString()
            var anchor = 0
            instrumentation.runOnMainSync {
                val layout = requireNotNull(reader.layout)
                scroll.scrollTo(0, layout.getLineTop(layout.lineCount / 4) + reader.totalPaddingTop)
                val top = layout.getLineForVertical((scroll.scrollY - reader.totalPaddingTop).coerceAtLeast(0))
                anchor = layout.getLineStart(top)
            }
            showControls(opened)
            onView(withText("Aa")).perform(click())
            repeat(2) { onView(withText(R.string.reader_font_increase)).inRoot(isDialog()).perform(click()) }
            assertEquals(24f, prefs.getFloat("size", 20f), .01f)
            assertTrue(reader.textSize > before)
            onView(withText(R.string.reader_font_decrease)).inRoot(isDialog()).perform(click())
            assertEquals(22f, prefs.getFloat("size", 20f), .01f)
            onView(withText(R.string.reader_settings_done)).inRoot(isDialog()).perform(click())
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                assertEquals("Font adjustment must not replace the reading chunk", originalText, reader.text.toString())
                val layout = requireNotNull(reader.layout)
                val top = layout.getLineForVertical((scroll.scrollY - reader.totalPaddingTop).coerceAtLeast(0))
                assertTrue("Original reading anchor must remain on the first visible line",
                    anchor in layout.getLineStart(top)..layout.getLineEnd(top))
            }
        } finally {
            activity?.let(::finish)
            if (original == null) prefs.edit().remove("size").commit() else prefs.edit().putFloat("size", original).commit()
            file.delete()
        }
    }

    @Test fun annotationPaintsInBookAndSurvivesReopenWithIndependentPositions() {
        val a = UUID.randomUUID().toString()
        val b = UUID.randomUUID().toString()
        val fileA = fixture("Primer libro")
        val fileB = fixture("Segundo libro")
        setup(a, fileA); setup(b, fileB)
        var first: MobiReaderActivity? = null
        var second: MobiReaderActivity? = null
        var reopened: MobiReaderActivity? = null
        var annotationId: String? = null
        try {
            val readingA = open(a)
            first = readingA
            val scroll = requireNotNull(findScroll(readingA))
            val displayed = ColumnViews.texts(scroll).first().text.toString()
            // The exact selected range is anchored to the real rendered text.
            val quoteOffset = displayed.indexOf("anotaciones verificables")
            assertTrue(quoteOffset > 0)
            val quote = "anotaciones verificables"
            val locator = JSONObject().put("format", "MOBI")
                .put("textVersion", 1).put("offset", quoteOffset).toString()
            instrumentation.runOnMainSync {
                AnnotationEditor.show(readingA, a, locator, quote, "NOTE")
            }
            onView(withHint("Tu nota (opcional al subrayar)"))
                .inRoot(isDialog())
                .perform(replaceText("Primera reflexión"), closeSoftKeyboard())
            onView(withText("Guardar")).inRoot(isDialog()).perform(click())

            waitUntil("The MOBI NOTE was not stored or drawn on its selected words") {
                val saved = runBlocking { database.readingDao().allNotes().firstOrNull {
                    it.bookId == a && it.quote == quote && it.deletedAt == null
                } }
                annotationId = saved?.id
                saved != null && exactMark(ColumnViews.texts(scroll).first().text, quote)
            }

            // Recreate v0.1.40 regression: after a TextView transformation,
            // painted underline/background remain while transient annotation
            // IDs can disappear. The saved absolute locator MUST still open.
            val displayedText = ColumnViews.texts(scroll).first()
            instrumentation.runOnMainSync {
                val spanned = displayedText.text as Spannable
                spanned.getSpans(0, spanned.length, AnnotationHitSpan::class.java)
                    .forEach { spanned.removeSpan(it) }
                assertTrue(exactMark(displayedText.text, quote))
                assertTrue(MarkedTextTap.idsAt(displayedText.text, quoteOffset + 2).isEmpty())
            }
            // A normal short touch on the painted note opens its modal.
            PlatformNoteTap.tapOnText(instrumentation, displayedText, quoteOffset + 2)
            onView(withText("Tu nota")).inRoot(isDialog()).check(matches(isDisplayed()))
            onView(withText("Primera reflexión")).check(matches(isDisplayed()))
            onView(withText("Cerrar")).inRoot(isDialog()).perform(click())

            instrumentation.runOnMainSync { scroll.scrollTo(0, 610) }
            waitUntil("MOBI scrolling did not move the reading viewport") { scroll.scrollY > 0 }
            finish(readingA); first = null
            val positionA = runBlocking {
                var value = notes.position(a)
                repeat(60) {
                    if ((JSONObject(value?.locator ?: "{}").optInt("offset", 0)) > 0) return@runBlocking value
                    delay(100)
                    value = notes.position(a)
                }
                value
            }
            val savedA = JSONObject(requireNotNull(positionA).locator).getInt("offset")
            assertTrue("Last visible offset must be preserved, not just the chunk start", savedA > 0)

            val readingB = open(b)
            second = readingB
            val scrollB = requireNotNull(findScroll(readingB))
            instrumentation.runOnMainSync { scrollB.scrollTo(0, 320) }
            waitUntil("Second book never scrolled") { scrollB.scrollY > 0 }
            finish(readingB); second = null
            val savedB = runBlocking {
                repeat(60) {
                    val value = notes.position(b)
                    val off = JSONObject(value?.locator ?: "{}").optInt("offset", 0)
                    if (off > 0) return@runBlocking off
                    delay(100)
                }
                0
            }
            assertTrue(savedB > 0)
            assertNotEquals("Two different books must not share the reading offset", savedA, savedB)

            val readingRestored = open(a)
            reopened = readingRestored
            val fresh = requireNotNull(findScroll(readingRestored))
            assertTrue("Reopened MOBI reader must display text", 
                ColumnViews.texts(fresh).first().text.isNotBlank())
            // Depending on which visible line was bookmarked, the annotated
            // phrase may lie above the current viewport. Jump to its exact
            // locator, just as Knowledge → Abrir origen does.
            assertEquals(savedA, JSONObject(requireNotNull(runBlocking { notes.position(a) }).locator)
                .getInt("offset"))
            finish(readingRestored); reopened = null

            // The note location is still navigable after reopening.
            val origin = instrumentation.startActivitySync(
                Intent(context, MobiReaderActivity::class.java)
                    .putExtra("book_id", a).putExtra("locator", locator)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            ) as MobiReaderActivity
            reopened = origin
            waitUntil("Opening from the saved note did not restore its highlight") {
                val sc = findScroll(origin)
                sc != null && exactMark(ColumnViews.texts(sc).first().text, quote)
            }

            // Editing preserves the anchor and saves a version; deletion
            // removes the actual painted span without reimporting the book.
            val saved = requireNotNull(runBlocking { database.readingDao().annotation(annotationId!!) })
            waitUntil("Reopened MOBI Activity never regained input focus") {
                origin.hasWindowFocus()
            }
            // Physical Android input after closing/reopening, not merely
            // dispatchTouchEvent() on a test view. Check the persisted note
            // before allowing any edit flow to mask a broken tap.
            val reopenedText = ColumnViews.texts(requireNotNull(findScroll(origin))).first()
            val visibleQuoteAt = reopenedText.text.indexOf(quote)
            assertTrue("Reopened note's quote must be visible in this chunk",
                visibleQuoteAt >= 0)
            PlatformNoteTap.tapOnText(instrumentation, reopenedText, visibleQuoteAt + 2)
            onView(withText("Tu nota")).inRoot(isDialog()).check(matches(isDisplayed()))
            onView(withText("Primera reflexión")).check(matches(isDisplayed()))
            onView(withText("Cerrar")).inRoot(isDialog()).perform(click())
            // On Android 16 the previous note modal may still own the focus
            // while the Activity window becomes visible again. Opening the
            // editor immediately can confuse Espresso's root picker even
            // though the saved-note tap itself succeeded.
            waitUntil("MOBI reader did not regain focus after closing saved note") {
                origin.hasWindowFocus()
            }

            instrumentation.runOnMainSync { AnnotationEditor.edit(origin, saved) }
            instrumentation.waitForIdleSync()
            onView(withHint("Tu nota (opcional al subrayar)"))
                .inRoot(isDialog())
                .perform(replaceText("Reflexión editada"), closeSoftKeyboard())
            onView(withText("Guardar")).inRoot(isDialog()).perform(click())
            waitUntil("Edited MOBI note not committed") {
                runBlocking { database.readingDao().annotation(annotationId!!)?.body } ==
                    "Reflexión editada"
            }
            assertEquals(1, runBlocking { database.readingDao().versions(annotationId!!).size })
            runBlocking { notes.setDeleted(annotationId!!, true) }
            waitUntil("Deleted MOBI note remains visibly painted") {
                !exactMark(ColumnViews.texts(requireNotNull(findScroll(origin))).first().text, quote)
            }
        } finally {
            first?.let(::finish); second?.let(::finish); reopened?.let(::finish)
            runBlocking {
                listOf(a, b).forEach { id ->
                    database.openHelper.writableDatabase.execSQL(
                        "DELETE FROM annotation_versions WHERE annotationId IN (SELECT id FROM annotations WHERE bookId=?)",
                        arrayOf(id))
                    database.openHelper.writableDatabase.execSQL(
                        "DELETE FROM annotations WHERE bookId=?", arrayOf(id))
                    database.openHelper.writableDatabase.execSQL(
                        "DELETE FROM reading_positions WHERE bookId=?", arrayOf(id))
                    database.openHelper.writableDatabase.execSQL(
                        "DELETE FROM books WHERE id=?", arrayOf(id))
                }
            }
            fileA.delete(); fileB.delete()
        }
    }
}
