package com.javierrb35.bibliotecaia.ui

import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.R
import com.javierrb35.bibliotecaia.data.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Startup of the device view with a large catalogue (152.604 books in the owner's
 * library): it must not read every catalogue hash on the main thread, nor load
 * every book to find «Retomar lectura».
 */
@RunWith(AndroidJUnit4::class)
class LargeLibraryStartupDeviceTest {
    private fun <T> field(activity: MainActivity, name: String): T =
        MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity) as T

    private fun waitFor(scenario: ActivityScenario<MainActivity>, what: String, condition: (MainActivity) -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 20_000
        while (SystemClock.elapsedRealtime() < end) {
            var ok = false
            scenario.onActivity { ok = condition(it) }
            if (ok) return
            SystemClock.sleep(100)
        }
        fail("Timeout: $what")
    }

    private companion object { const val FUTURE = 9_000_000_000_000L }

    private fun book(i: Int, path: String = "", opened: Long? = null) =
        BookEntity("startup-$i", "Arranque $i", "Autora", BookFormat.EPUB, "Arranque $i.epub", path,
            "%064x".format(0x9100000 + i), 10L, i.toLong(), lastOpenedAt = opened)

    @Test fun recentlyOpenedLocalIsNewestFirstBoundedAndSkipsRemoteOrUnopened() {
        val db = AppDatabase.get(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            runBlocking {
                db.backupDao().insertBooksIgnore(listOf(
                    // Far-future stamps: other tests' books in the shared database must not outrank these.
                    book(1, "/x/1.epub", FUTURE + 1_000), book(2, "/x/2.epub", FUTURE + 3_000), book(3, "/x/3.epub", FUTURE + 2_000),
                    book(4, "", FUTURE + 9_000), // remote: opened but no local copy
                    book(5, "/x/5.epub", null))) // local but never opened
                val ids = db.backupDao().recentlyOpenedLocal(10).map { it.id }.filter { it.startsWith("startup-") }
                assertEquals(listOf("startup-2", "startup-3", "startup-1"), ids)
                assertEquals(listOf("startup-2", "startup-3"), db.backupDao().recentlyOpenedLocal(2).map { it.id })
                // «Continuar leyendo» (UX mejora 1): a book read without downloading it counts too.
                assertEquals(listOf("startup-4", "startup-2", "startup-3", "startup-1"),
                    db.backupDao().recentlyOpened(10).map { it.id }.filter { it.startsWith("startup-") })
            }
        } finally {
            db.openHelper.writableDatabase.execSQL("DELETE FROM books WHERE id LIKE 'startup-%'")
        }
    }

    @Test fun deviceViewOfLargeLibraryShowsLocalBooksAndResumeCardWithoutCatalogueHashes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = AppDatabase.get(context)
        val dir = File(context.filesDir, "startup-test").apply { mkdirs() }
        val existing = File(dir, "a.epub").apply { writeText("x") }
        val older = File(dir, "b.epub").apply { writeText("x") }
        val count = LibraryIndex.LARGE_LIBRARY + 500
        try {
            runBlocking {
                for (start in 0 until count step 500) db.backupDao().insertBooksIgnore(
                    (start until minOf(start + 500, count)).map { book(1000 + it) })
                db.backupDao().insertBooksIgnore(listOf(
                    book(1, existing.path, 5_000_000_000_000),
                    book(2, older.path, 4_000_000_000_000),
                    // Newest, but its file is gone: «Retomar lectura» skips it.
                    book(3, File(dir, "gone.epub").path, 6_000_000_000_000)))
            }
            val scenario = ActivityScenario.launch(MainActivity::class.java)
            try {
                waitFor(scenario, "local books in the device view") { activity ->
                    val shown = field<List<BookEntity>>(activity, "visibleBooks").map { it.id }
                    shown.containsAll(listOf("startup-1", "startup-2")) &&
                        shown.none { it.removePrefix("startup-").toIntOrNull()?.let { n -> n >= 1000 } == true }
                }
                waitFor(scenario, "resume card") {
                    it.findViewById<View>(R.id.recentBookCard).visibility == View.VISIBLE &&
                        it.findViewById<TextView>(R.id.txtRecentBook).text.toString() == "Arranque 1"
                }
                scenario.onActivity {
                    val central = field<MutableStateFlow<Pair<Boolean, Set<String>?>>>(it, "centralFlow").value
                    assertFalse(central.first)
                    assertNull("the device view must not load catalogue hashes", central.second)
                }
            } finally { scenario.close() }
        } finally {
            db.openHelper.writableDatabase.execSQL("DELETE FROM books WHERE id LIKE 'startup-%'")
            dir.deleteRecursively()
        }
    }

    /** Tab A9+ (14/12/2026): «Filtros» in the complete view of a large library closed the app. */
    @Test fun filtersOfLargeCompleteViewOpenWithoutReadingTheDatabaseOnTheMainThread() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = AppDatabase.get(context)
        val count = LibraryIndex.LARGE_LIBRARY + 500
        try {
            runBlocking {
                for (start in 0 until count step 500) db.backupDao().insertBooksIgnore(
                    (start until minOf(start + 500, count)).map { book(1000 + it) })
            }
            val scenario = ActivityScenario.launch(MainActivity::class.java)
            try {
                scenario.onActivity {
                    MainActivity::class.java.getDeclaredMethod("setCentralMode", Boolean::class.javaPrimitiveType)
                        .apply { isAccessible = true }.invoke(it, true)
                }
                waitFor(scenario, "large complete view") { field<Boolean>(it, "largeMode") &&
                    field<MutableStateFlow<Pair<Boolean, Set<String>?>>>(it, "centralFlow").value.first }
                // Room throws IllegalStateException if this reads the database on the main thread.
                scenario.onActivity { it.findViewById<View>(R.id.btnSearchFilters).performClick() }
                waitFor(scenario, "filter options read off the main thread") {
                    field<LibraryIndex.Names?>(it, "largeNames") != null }
                androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.withText("Género o categoría"))
                    .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                    .check(androidx.test.espresso.assertion.ViewAssertions.matches(
                        androidx.test.espresso.matcher.ViewMatchers.isDisplayed()))
            } finally { scenario.close() }
        } finally {
            db.openHelper.writableDatabase.execSQL("DELETE FROM books WHERE id LIKE 'startup-%'")
        }
    }
}
