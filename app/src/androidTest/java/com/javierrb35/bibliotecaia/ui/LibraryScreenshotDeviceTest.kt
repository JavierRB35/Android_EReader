package com.javierrb35.bibliotecaia.ui

import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.data.*
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in visual evidence (-e libraryScreenshot true): PNGs in files/screens. */
@RunWith(AndroidJUnit4::class)
class LibraryScreenshotDeviceTest {
    @Test fun captureLibraryHome() {
        if (InstrumentationRegistry.getArguments().getString("libraryScreenshot") != "true") return
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val db = AppDatabase.get(context)
        val titles = listOf("Cien años de soledad" to "Gabriel García Márquez", "Rayuela" to "Julio Cortázar",
            "Ficciones" to "Jorge Luis Borges", "La ciudad y los perros" to "Mario Vargas Llosa",
            "Pedro Páramo" to "Juan Rulfo", "Nada" to "Carmen Laforet", "Niebla" to "Miguel de Unamuno",
            "La Regenta" to "Leopoldo Alas «Clarín»")
        val copies = File(context.filesDir, "shot-books").apply { mkdirs() }
        runBlocking {
            db.backupDao().insertBooksIgnore(titles.mapIndexed { i, (t, a) ->
                BookEntity("shot-$i", t, a, BookFormat.EPUB, "$t.epub",
                    File(copies, "$i.epub").apply { writeText("x") }.absolutePath, "%064x".format(0x5000 + i),
                    500_000L + i, i.toLong(), progress = if (i % 3 == 0) 0.4f else 0f,
                    readingStatus = if (i % 3 == 0) ReadingStatus.READING else ReadingStatus.PENDING)
            })
        }
        val out = File(context.filesDir, "screens").apply { mkdirs() }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            SystemClock.sleep(2500)
            instrumentation.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText("Más tarde")
                ?.firstOrNull()?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
            SystemClock.sleep(1500)
            File(out, "home.png").outputStream().use {
                instrumentation.uiAutomation.takeScreenshot().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        } finally {
            scenario.close()
            db.openHelper.writableDatabase.execSQL("DELETE FROM books WHERE id LIKE 'shot-%'")
            copies.deleteRecursively()
        }
    }
}
