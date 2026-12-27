@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)

package com.javierrb35.bibliotecaia.reader

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.Epub2RegressionFixture
import com.javierrb35.bibliotecaia.R
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.BookEntity
import com.javierrb35.bibliotecaia.data.BookFormat
import com.javierrb35.bibliotecaia.reader.annotations.SavedMarkScrollView
import com.javierrb35.bibliotecaia.reader.epub.EpubReaderActivity
import com.javierrb35.bibliotecaia.reader.epub.ReadiumFlow
import com.javierrb35.bibliotecaia.reader.mobi.MobiReaderActivity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.shared.publication.Locator
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * Lectura continua (petición del propietario, 27/12/2026): con gestos reales, el final de un
 * capítulo corre hacia el siguiente con su título en medio, y deslizar de lado cambia de capítulo.
 */
@RunWith(AndroidJUnit4::class)
class ContinuousChaptersDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val database get() = AppDatabase.get(context)
    private val id = UUID.randomUUID().toString()
    private val prefs get() = context.getSharedPreferences("epub_reader", Context.MODE_PRIVATE)
    private var previous: Map<String, Boolean?> = emptyMap()
    private var file: File? = null
    private var activity: Activity? = null

    @After fun clean() {
        instrumentation.runOnMainSync { activity?.finish() }
        instrumentation.waitForIdleSync()
        prefs.edit().apply {
            previous.forEach { (key, value) -> if (value == null) remove(key) else putBoolean(key, value) }
        }.commit()
        runBlocking {
            database.backupDao().apply {
                deleteBookAnnotationVersions(id); deleteBookAnnotations(id); deleteBookPosition(id); deleteBookRow(id)
            }
        }
        file?.delete()
    }

    private fun insert(format: BookFormat, book: File) {
        file = book
        runBlocking {
            database.bookDao().insert(BookEntity(id = id, title = "Lectura continua", authors = null, format = format,
                fileName = book.name, localPath = book.absolutePath, contentHash = id.replace("-", ""),
                sizeBytes = book.length(), addedAt = System.currentTimeMillis()))
        }
    }

    private fun <T : Activity> open(type: Class<T>): T {
        val opened = instrumentation.startActivitySync(Intent(context, type).putExtra("book_id", id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        activity = opened
        @Suppress("UNCHECKED_CAST")
        return opened as T
    }

    private fun openEpub(adaptable: Boolean): EpubReaderActivity {
        previous = listOf("native_selection", "scroll").associateWith { prefs.all[it] as? Boolean }
        prefs.edit().putBoolean("native_selection", adaptable).putBoolean("scroll", true).commit()
        val book = File.createTempFile("continuo-", ".epub", context.filesDir)
        Epub2RegressionFixture.write(book, count = 5) { 45 }
        insert(BookFormat.EPUB, book)
        return open(EpubReaderActivity::class.java)
    }

    private fun <R> onMain(block: () -> R): R {
        var result: Result<R>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun waitUntil(message: () -> String, check: () -> Boolean) {
        repeat(150) {
            if (onMain(check)) return
            Thread.sleep(100)
        }
        fail(onMain(message))
    }

    private inline fun <reified T> field(owner: Any, name: String): T =
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner) as T

    /** A finger that goes from one point to another, in fractions of the screen, and stops before lifting. */
    private fun swipe(fromX: Float, fromY: Float, toX: Float, toY: Float) {
        val screen = Rect()
        onMain { requireNotNull(activity).window.decorView.getGlobalVisibleRect(screen) }
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, part: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                screen.left + screen.width() * (fromX + (toX - fromX) * part),
                screen.top + screen.height() * (fromY + (toY - fromY) * part), 0)
            try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, 0f)
        for (step in 1..12) { SystemClock.sleep(12); send(MotionEvent.ACTION_MOVE, step / 12f) }
        SystemClock.sleep(150)
        send(MotionEvent.ACTION_MOVE, 1f)
        send(MotionEvent.ACTION_UP, 1f)
    }

    private fun readOn() { swipe(.5f, .75f, .5f, .45f); SystemClock.sleep(80) }
    private fun readBack() { swipe(.5f, .45f, .5f, .75f); SystemClock.sleep(80) }
    private fun nextChapter() = swipe(.85f, .5f, .15f, .5f)
    private fun previousChapter() = swipe(.15f, .5f, .85f, .5f)

    private fun repeatUntil(message: () -> String, gesture: () -> Unit, check: () -> Boolean) {
        repeat(60) {
            if (onMain(check)) return
            gesture()
        }
        fail(onMain(message))
    }

    /** Part of the pixels of that area that are not background: something is really drawn there. */
    private fun ink(area: Rect): Float {
        val shot = instrumentation.uiAutomation.takeScreenshot()
        val background = shot.getPixel(area.left + 2, area.top + area.height() / 2)
        var drawn = 0
        var seen = 0
        for (y in area.top until area.bottom step 3) for (x in area.left until area.right step 3) {
            val pixel = shot.getPixel(x.coerceIn(0, shot.width - 1), y.coerceIn(0, shot.height - 1))
            val difference = intArrayOf(16, 8, 0).sumOf {
                kotlin.math.abs((pixel shr it and 255) - (background shr it and 255))
            }
            if (difference > 90) drawn++
            seen++
        }
        return drawn / seen.coerceAtLeast(1).toFloat()
    }

    @Test fun adaptableEpubRunsFromOneChapterIntoTheNext() {
        val reader = openEpub(adaptable = true)
        fun index() = field<Int>(reader, "nativeIndex")
        fun text() = reader.findViewById<TextView>(R.id.epub_native_text)
        fun announced() = ColumnViews.announced(reader.window.decorView)
        waitUntil({ "The book never opened" }) {
            reader.hasWindowFocus() && text().isShown && text().text.contains("Capítulo 1") && text().layout != null
        }
        repeatUntil({ "The next chapter never appeared under the text; at ${index()}" }, ::readOn) {
            "Sección 2" in announced()
        }
        assertEquals("The chapter being read is still the one on top", 0, onMain { index() })
        repeatUntil({ "Reading on never reached the second chapter" }, ::readOn) { index() == 1 }
        assertTrue(onMain { text().text.contains("Capítulo 2") })
        repeatUntil({ "Reading back never returned to the first chapter" }, ::readBack) { index() == 0 }
        assertTrue("Back at the end of the chapter, not at its start",
            onMain { ColumnViews.scrolledInto(text()) > ColumnViews.scrollOf(text()).height })

        nextChapter()
        waitUntil({ "A sideways swipe must open the next chapter; at ${index()}" }) {
            index() == 1 && text().isShown && text().layout != null &&
                ColumnViews.scrolledInto(text()) == text().totalPaddingTop
        }
        nextChapter()
        waitUntil({ "And the one after it; at ${index()}" }) { index() == 2 && text().isShown }
        previousChapter()
        waitUntil({ "Swiping the other way must go back; at ${index()}" }) { index() == 1 && text().isShown }
        Thread.sleep(1300) // longer than the save debounce
        val saved = runBlocking { database.readingDao().position(id)?.locator.orEmpty() }
        assertTrue("The saved position must follow the visible chapter: $saved", "Section0002" in saved)
    }

    @Test fun originalLayoutRunsFromOneChapterIntoTheNext() {
        val reader = openEpub(adaptable = false)
        val flow = onMain { field<ReadiumFlow>(reader, "readiumFlow") }
        fun href() = field<Locator?>(reader, "latest")?.href?.toString().orEmpty()
        fun area(view: WebView?): Rect = Rect().also { if (view == null || !view.getGlobalVisibleRect(it)) it.setEmpty() }
        fun state() = "top ${flow.top}, aligned ${flow.aligned}, scroll ${flow.webView(flow.top)?.scrollY} of " +
            "${flow.webView(flow.top)?.contentHeight}, below ${area(flow.webView(flow.top + 1))}, " +
            "announced ${ColumnViews.announced(reader.window.decorView)}, at ${href()}"
        waitUntil({ "The original layout never opened: ${state()}" }) {
            reader.hasWindowFocus() && flow.usable() && "Section0001" in href() && flow.webView(1) != null &&
                field<View>(reader, "loading").visibility == View.GONE
        }
        repeatUntil({ "The next chapter never appeared under the text: ${state()}" }, ::readOn) {
            flow.top == 0 && area(flow.webView(1)).height() > reader.window.decorView.height / 6
        }
        assertTrue(onMain(::state), onMain { "Sección 2" in ColumnViews.announced(reader.window.decorView) })
        val (above, below) = onMain { area(flow.webView(0)) to area(flow.webView(1)) }
        println("ContinuousChapters original: ${onMain(::state)}")
        SystemClock.sleep(400)
        assertTrue("The end of the first chapter must be drawn ($above)", above.height() > 0 && ink(above) > .01f)
        assertTrue("The start of the second chapter must be drawn ($below)", ink(below) > .01f)
        assertTrue("One above the other, on the same column", above.bottom <= below.top && above.left == below.left)

        repeatUntil({ "Reading on never reached the second chapter: ${state()}" }, ::readOn) { flow.top == 1 }
        waitUntil({ "The position must follow the visible chapter: ${state()}" }) { "Section0002" in href() }
        repeatUntil({ "Reading back never returned to the first chapter: ${state()}" }, ::readBack) { flow.top == 0 && flow.aligned }
        waitUntil({ "The position must go back with it: ${state()}" }) { "Section0001" in href() }
        assertTrue("Back at the end of the chapter, not at its start: ${onMain(::state)}",
            onMain { flow.webView(0)!!.scrollY > flow.webView(0)!!.height })

        nextChapter()
        waitUntil({ "A sideways swipe must open the next chapter: ${state()}" }) {
            "Section0002" in href() && flow.top == 1 && flow.aligned && flow.webView(1)?.scrollY == 0
        }
        SystemClock.sleep(300)
        val whole = onMain { area(flow.webView(1)) }
        assertTrue("It must fill the screen ($whole)", onMain { whole.height() >= reader.window.decorView.height * 3 / 4 })
        assertTrue("And be drawn", ink(whole) > .01f)
        previousChapter()
        waitUntil({ "Swiping the other way must go back: ${state()}" }) { "Section0001" in href() && flow.top == 0 }
        Thread.sleep(1500) // longer than the save debounce
        val saved = runBlocking { database.readingDao().position(id)?.locator.orEmpty() }
        assertTrue("The saved position must follow the visible chapter: $saved", "Section0001" in saved)
    }

    @Test fun mobiRunsFromOneChapterIntoTheNext() {
        fun chapter(name: String) = "<h2>$name</h2>" + "<p>Texto de prueba original del lector MOBI.</p>".repeat(60)
        insert(BookFormat.MOBI, mobi("<html><body>" +
            listOf("Capítulo uno", "Capítulo dos", "Capítulo tres").joinToString("<mbp:pagebreak/>", transform = ::chapter) +
            "</body></html>"))
        val reader = open(MobiReaderActivity::class.java)
        fun find(view: View): SavedMarkScrollView? {
            if (view is SavedMarkScrollView) return view
            if (view is android.view.ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
            return null
        }
        fun scroll() = requireNotNull(find(reader.window.decorView))
        /** The text at the top of the screen. */
        fun reading() = ColumnViews.texts(scroll()).firstOrNull {
            ColumnViews.top(it) + it.height - it.totalPaddingBottom > scroll().scrollY }?.text?.toString().orEmpty()
        fun announced() = ColumnViews.announced(reader.window.decorView)
        waitUntil({ "The book never opened" }) { reader.hasWindowFocus() && scroll().isShown && "Capítulo uno" in reading() }
        repeatUntil({ "The next chapter never appeared under the text" }, ::readOn) { "Capítulo dos" in announced() }
        repeatUntil({ "Reading on never reached the second chapter" }, ::readOn) { "Capítulo dos" in reading() }
        nextChapter()
        waitUntil({ "A sideways swipe must open the next chapter; at ${reading().take(30)}" }) { "Capítulo tres" in reading() }
        previousChapter()
        waitUntil({ "Swiping the other way must go back; at ${reading().take(30)}" }) { "Capítulo dos" in reading() }
    }

    /** The smallest uncompressed MOBI: a header record and one text record. */
    private fun mobi(html: String): File {
        val bytes = html.toByteArray(Charsets.UTF_8)
        val first = 96
        val headerSize = 244
        val data = ByteBuffer.allocate(first + headerSize + bytes.size).order(ByteOrder.BIG_ENDIAN).apply {
            position(60); put("BOOKMOBI".toByteArray(Charsets.US_ASCII))
            putShort(76, 2); putInt(78, first); putInt(86, first + headerSize)
            putShort(first, 1); putInt(first + 4, bytes.size)
            putShort(first + 8, 1); putShort(first + 10, bytes.size.toShort())
            position(first + 16); put("MOBI".toByteArray(Charsets.US_ASCII))
            putInt(first + 20, headerSize - 16)
            putInt(first + 28, 65001); putInt(first + 36, 6)
            position(first + headerSize); put(bytes)
        }.array()
        return File.createTempFile("continuo-", ".mobi", context.filesDir).apply { writeBytes(data) }
    }
}
