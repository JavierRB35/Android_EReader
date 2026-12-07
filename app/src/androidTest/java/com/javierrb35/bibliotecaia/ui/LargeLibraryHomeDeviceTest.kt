package com.javierrb35.bibliotecaia.ui

import android.os.SystemClock
import android.widget.EditText
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.R
import com.javierrb35.bibliotecaia.data.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** #193: complete view above LibraryIndex.LARGE_LIBRARY uses bounded windows. */
@RunWith(AndroidJUnit4::class)
class LargeLibraryHomeDeviceTest {
    private fun <T> field(activity: MainActivity, name: String): T =
        MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity) as T

    private fun waitFor(scenario: ActivityScenario<MainActivity>, condition: (MainActivity) -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 20_000
        while (SystemClock.elapsedRealtime() < end) {
            var ok = false
            scenario.onActivity { ok = condition(it) }
            if (ok) return
            SystemClock.sleep(100)
        }
        scenario.onActivity { fail("Timeout; adapter=" + it.findViewById<RecyclerView>(R.id.recyclerBooks).adapter?.itemCount) }
    }

    @Test fun completeViewLoadsWindowsOnScrollAndSearchesWithoutMaterialisingTheLibrary() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = AppDatabase.get(context)
        val count = LibraryIndex.LARGE_LIBRARY + 1000
        runBlocking {
            for (start in 0 until count step 500) db.backupDao().insertBooksIgnore((start until minOf(start + 500, count)).map { i ->
                BookEntity("large-ui-$i", "Serie grande $i", "Autora Común", BookFormat.EPUB, "Grande $i.epub", "",
                    "%064x".format(0x7000000 + i), 10L + i, i.toLong())
            })
        }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            scenario.onActivity {
                MainActivity::class.java.getDeclaredMethod("setCentralMode", Boolean::class.java)
                    .apply { isAccessible = true }.invoke(it, true)
            }
            waitFor(scenario) { field<Boolean>(it, "largeMode") &&
                it.findViewById<android.widget.TextView>(R.id.txtBookCount).text.toString().filter(Char::isDigit) == field<Int>(it, "largeTotal").toString() }
            var total = 0
            scenario.onActivity {
                total = field(it, "largeTotal")
                assertTrue("total=$total", total >= count)
                assertEquals(LibraryIndex.WINDOW, it.findViewById<RecyclerView>(R.id.recyclerBooks).adapter!!.itemCount)
                val label = it.findViewById<android.widget.TextView>(R.id.txtBookCount).text.toString()
                assertTrue("label=$label total=$total", label.filter(Char::isDigit).toInt() >= count)
                it.findViewById<RecyclerView>(R.id.recyclerBooks).scrollToPosition(LibraryIndex.WINDOW - 10)
            }
            // Scrolling near the end appends the next bounded window.
            scenario.onActivity { it.findViewById<RecyclerView>(R.id.recyclerBooks).scrollBy(0, 200) }
            waitFor(scenario) { it.findViewById<RecyclerView>(R.id.recyclerBooks).adapter!!.itemCount == 2 * LibraryIndex.WINDOW }
            // Search goes through the index; accent-insensitive word prefix.
            scenario.onActivity { it.findViewById<EditText>(R.id.txtSearch).setText("comun grande 123") }
            waitFor(scenario) { field<Int>(it, "largeTotal") == 11 &&
                it.findViewById<RecyclerView>(R.id.recyclerBooks).adapter!!.itemCount == 11 }
        } finally {
            scenario.close()
            db.openHelper.writableDatabase.execSQL("DELETE FROM books WHERE id LIKE 'large-ui-%'")
        }
    }
}
