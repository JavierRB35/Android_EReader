@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)

package com.javierrb35.bibliotecaia

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.BookEntity
import com.javierrb35.bibliotecaia.data.BookFormat
import com.javierrb35.bibliotecaia.reader.ColumnViews
import com.javierrb35.bibliotecaia.reader.epub.EpubReaderActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import java.io.File
import java.util.UUID

/**
 * Opens the *actual reader screen*, not only the publication parser.
 * Regresses launch failures that JVM tests and assembleDebugAndroidTest miss.
 */
@RunWith(AndroidJUnit4::class)
class EpubReaderLaunchTest {

    @Test fun opensKnownGoodEpubThroughReaderActivity() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val epub = File.createTempFile("book-readium-", ".epub", target.filesDir)
        instrumentation.context.assets.open("reader-sample.epub").use { input ->
            epub.outputStream().use { input.copyTo(it) }
        }
        try { assertReaderLaunches(epub) } finally { epub.delete() }
    }

    @Test fun opensSyntheticEpub2WithLegacyXhtmlAndLongNcx() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val epub = File.createTempFile("book-epub2-", ".epub", target.filesDir)
        Epub2RegressionFixture.write(epub)
        try { assertReaderLaunches(epub) } finally { epub.delete() }
    }


    @Test fun opensLocalEpubWhileRemoteRefreshIsSuspendedAndIgnoresDoubleTap() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val epub = File.createTempFile("book-offline-", ".epub", context.filesDir)
        instrumentation.context.assets.open("reader-sample.epub").use { input ->
            epub.outputStream().use { input.copyTo(it) }
        }
        val id = UUID.randomUUID().toString()
        runBlocking {
            AppDatabase.get(context).bookDao().insert(BookEntity(id = id, title = "Lectura offline",
                authors = null, format = BookFormat.EPUB, fileName = epub.name,
                localPath = epub.absolutePath, contentHash = id.replace("-", ""),
                sizeBytes = epub.length(), addedAt = System.currentTimeMillis()))
        }
        val detail = instrumentation.startActivitySync(Intent(context,
            com.javierrb35.bibliotecaia.ui.BookDetailActivity::class.java)
            .putExtra("book_id", id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            as com.javierrb35.bibliotecaia.ui.BookDetailActivity
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val entered = java.util.concurrent.CountDownLatch(1)
        val monitor = instrumentation.addMonitor(EpubReaderActivity::class.java.name, null, false)
        var reader: EpubReaderActivity? = null
        try {
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                repeat(2) {
                    com.javierrb35.bibliotecaia.ui.ReaderRouter.openLocal(detail, id) {
                        entered.countDown()
                        release.await()
                    }
                }
            }
            val opened = monitor.waitForActivityWithTimeout(5000) as? EpubReaderActivity
            assertNotNull("Local reader must open before provider responds", opened)
            val actual = requireNotNull(opened)
            reader = actual
            assertTrue("Synthetic provider must still be waiting",
                entered.await(5, java.util.concurrent.TimeUnit.SECONDS) && !release.isCompleted)
            var rendered = false
            for (step in 0 until 100) {
                instrumentation.waitForIdleSync()
                instrumentation.runOnMainSync {
                    rendered = actual.findViewById<android.widget.TextView>(R.id.epub_native_text)
                        ?.text?.isNotBlank() == true
                }
                if (rendered) break
                Thread.sleep(100)
            }
            assertTrue("Actual EPUB text must be available during remote wait", rendered)
            assertTrue("Only one reader may open for a double tap", monitor.hits == 1)
            val database = AppDatabase.get(context)
            runBlocking {
                assertTrue("An opening without movement must not manufacture a new position",
                    database.readingDao().position(id) == null)
                assertNotNull("Recency must still be tracked independently",
                    database.bookDao().findById(id)?.lastOpenedAt)
            }
        } finally {
            release.complete(Unit)
            instrumentation.removeMonitor(monitor)
            instrumentation.runOnMainSync { reader?.finish(); detail.finish() }
            instrumentation.waitForIdleSync()
            epub.delete()
        }
    }

    @Test fun firstVisibleNativeFrameIsAtSavedPositionWithoutChangingIt() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val database = AppDatabase.get(context)
        val prefs = context.getSharedPreferences("epub_reader", android.content.Context.MODE_PRIVATE)
        val previousMode = prefs.all["native_selection"] as? Boolean
        prefs.edit().putBoolean("native_selection", true).commit()
        val epub = File.createTempFile("book-resume-", ".epub", context.filesDir)
        Epub2RegressionFixture.write(epub)
        val id = UUID.randomUUID().toString()
        var activity: EpubReaderActivity? = null
        try {
            val chapter = runBlocking {
                val publication = com.javierrb35.bibliotecaia.reader.epub.EpubOpener.open(context, epub)
                try {
                    com.javierrb35.bibliotecaia.reader.epub.NativeEpubText.load(publication, publication.readingOrder[22])
                } finally { publication.close() }
            }
            // Well inside a long chapter, not at its start/end or a clamped scroll boundary.
            val offset = chapter.text.length / 3
            val locator = com.javierrb35.bibliotecaia.reader.epub.NativeEpubAnchors.locator(
                chapter.href, chapter.title, offset, chapter.text.length, .29)
            val saved = runBlocking {
                database.bookDao().insert(BookEntity(id = id, title = "Retomar lectura",
                    authors = null, format = BookFormat.EPUB, fileName = epub.name,
                    localPath = epub.absolutePath, contentHash = id.replace("-", ""),
                    sizeBytes = epub.length(), addedAt = System.currentTimeMillis()))
                com.javierrb35.bibliotecaia.data.ReadingRepository(database).savePosition(id, locator, .29f)
                requireNotNull(database.readingDao().position(id))
            }
            val intent = Intent(context, EpubReaderActivity::class.java)
                .putExtra("book_id", id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            val opened = instrumentation.startActivitySync(intent) as EpubReaderActivity
            activity = opened
            val first = java.util.concurrent.CountDownLatch(1)
            val wrongFrame = java.util.concurrent.atomic.AtomicBoolean(false)
            val frames = java.util.concurrent.atomic.AtomicInteger(0)
            instrumentation.runOnMainSync {
                val scroll = ColumnViews.scrollOf(opened.findViewById(R.id.epub_native_text))
                fun inspectFrame() {
                    val text = opened.findViewById<android.widget.TextView>(R.id.epub_native_text)
                    if (!scroll.isShown) return
                    val layout = text.layout
                    if (layout == null || text.text.length != chapter.text.length) {
                        wrongFrame.set(true)
                    } else {
                        val expected = layout.getLineTop(layout.getLineForOffset(offset)) + text.totalPaddingTop
                        if (expected <= 0 || ColumnViews.scrolledInto(text) != expected) wrongFrame.set(true)
                    }
                    frames.incrementAndGet()
                    first.countDown()
                }
                // Inspect an already-visible frame as well as the following draws.
                inspectFrame()
                scroll.viewTreeObserver.addOnDrawListener { inspectFrame() }
            }
            assertTrue("Native chapter was never revealed", first.await(30, java.util.concurrent.TimeUnit.SECONDS))
            Thread.sleep(1300) // longer than the existing 850ms save debounce
            instrumentation.waitForIdleSync()
            assertTrue("Every visible frame must start at the saved line", frames.get() > 0 && !wrongFrame.get())
            runBlocking {
                org.junit.Assert.assertEquals("Opening is not a reading movement", saved, database.readingDao().position(id))
            }
            instrumentation.runOnMainSync { opened.finish() }
            instrumentation.waitForIdleSync()
            Thread.sleep(300)
            runBlocking {
                org.junit.Assert.assertEquals("Closing without movement must preserve the exact locator and timestamp",
                    saved, database.readingDao().position(id))
            }
        } finally {
            instrumentation.runOnMainSync { activity?.finish() }
            instrumentation.waitForIdleSync()
            if (previousMode == null) prefs.edit().remove("native_selection").commit()
            else prefs.edit().putBoolean("native_selection", previousMode).commit()
            epub.delete()
        }
    }

    /**
     * Defecto de marcadores: consultar «Ir al texto» de un marcador/anotación
     * es una visita y JAMÁS debe sobrescribir la posición de lectura guardada
     * del usuario; además debe llevar exactamente al ancla nativa del
     * marcador, no a marcaciones anteriores.
     */
    @Test fun visitingBookmarkJumpsToItWithoutOverwritingTheReadingPosition() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val database = AppDatabase.get(context)
        val prefs = context.getSharedPreferences("epub_reader", android.content.Context.MODE_PRIVATE)
        val previousMode = prefs.all["native_selection"] as? Boolean
        prefs.edit().putBoolean("native_selection", true).commit()
        val epub = File.createTempFile("book-bookmark-", ".epub", context.filesDir)
        Epub2RegressionFixture.write(epub)
        val id = UUID.randomUUID().toString()
        var activity: EpubReaderActivity? = null
        try {
            // Capítulo del marcador (el largo del fixture, índice 22) y otro
            // distinto para la posición de lectura del usuario.
            val bookmarkChapterIdx = 22
            val positionChapterIdx = 10
            val (bookmarkChapter, positionChapter) = runBlocking {
                val publication = com.javierrb35.bibliotecaia.reader.epub.EpubOpener.open(context, epub)
                try {
                    Pair(
                        com.javierrb35.bibliotecaia.reader.epub.NativeEpubText.load(
                            publication, publication.readingOrder[bookmarkChapterIdx]),
                        com.javierrb35.bibliotecaia.reader.epub.NativeEpubText.load(
                            publication, publication.readingOrder[positionChapterIdx]))
                } finally { publication.close() }
            }
            val bookmarkOffset = bookmarkChapter.text.length * 2 / 3
            val positionOffset = positionChapter.text.length / 2
            val bookmarkLocator = com.javierrb35.bibliotecaia.reader.epub.NativeEpubAnchors.locator(
                bookmarkChapter.href, bookmarkChapter.title, bookmarkOffset,
                bookmarkChapter.text.length, .55)
            val positionLocator = com.javierrb35.bibliotecaia.reader.epub.NativeEpubAnchors.locator(
                positionChapter.href, positionChapter.title, positionOffset,
                positionChapter.text.length, .12)
            runBlocking {
                database.bookDao().insert(BookEntity(id = id, title = "Marcadores",
                    authors = null, format = BookFormat.EPUB, fileName = epub.name,
                    localPath = epub.absolutePath, contentHash = id.replace("-", ""),
                    sizeBytes = epub.length(), addedAt = System.currentTimeMillis()))
                // Un marcador guardado y una posición de lectura distinta y anterior.
                com.javierrb35.bibliotecaia.data.ReadingRepository(database)
                    .addAnnotation(id, bookmarkLocator, "", "", "BOOKMARK")
                com.javierrb35.bibliotecaia.data.ReadingRepository(database)
                    .savePosition(id, positionLocator, .12f)
            }
            val intent = Intent(context, EpubReaderActivity::class.java)
                .putExtra("book_id", id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            val opened = instrumentation.startActivitySync(intent) as EpubReaderActivity
            activity = opened
            // Esperar a que el capítulo de la posición esté visible.
            var ready = false
            for (step in 0 until 150) {
                instrumentation.waitForIdleSync()
                instrumentation.runOnMainSync {
                    ready = opened.findViewById<android.widget.TextView>(R.id.epub_native_text)
                        ?.text?.length == positionChapter.text.length
                }
                if (ready) break
                Thread.sleep(100)
            }
            assertTrue("El lector debe abrir en la posición guardada", ready)

            // Simular exactamente la acción «Ir al texto» del diálogo de notas
            // sobre el marcador guardado: navegación nativa sin regrabar.
            instrumentation.runOnMainSync {
                val method = EpubReaderActivity::class.java.getDeclaredMethod(
                    "showNativeChapter", Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType, org.readium.r2.shared.publication.Locator::class.java,
                    String::class.java,
                    Double::class.javaObjectType, Boolean::class.javaPrimitiveType)
                method.isAccessible = true
                method.invoke(opened, bookmarkChapterIdx, bookmarkOffset, null, null, null, false)
            }
            var visited = false
            for (step in 0 until 150) {
                instrumentation.waitForIdleSync()
                instrumentation.runOnMainSync {
                    val text = opened.findViewById<android.widget.TextView>(R.id.epub_native_text)
                    val scroll = ColumnViews.scrollOf(text)
                    visited = text.text.length == bookmarkChapter.text.length && scroll.isShown &&
                        scroll.scrollY > 0
                }
                if (visited) break
                Thread.sleep(100)
            }
            assertTrue("La visita debe mostrar el capítulo y línea del marcador", visited)
            // La línea visible debe ser la del marcador, no una marca anterior.
            instrumentation.runOnMainSync {
                val text = opened.findViewById<android.widget.TextView>(R.id.epub_native_text)
                val scroll = ColumnViews.scrollOf(text)
                val layout = text.layout
                org.junit.Assert.assertNotNull(layout)
                val expected = layout.getLineTop(layout.getLineForOffset(bookmarkOffset)) +
                    text.totalPaddingTop
                org.junit.Assert.assertEquals("La visita debe situarse en la línea exacta del marcador",
                    expected.toLong(), ColumnViews.scrolledInto(text).toLong())
            }
            // Esperar más que el debounce de guardado (850 ms): la posición del
            // usuario debe seguir intacta tras la visita.
            Thread.sleep(1600)
            instrumentation.waitForIdleSync()
            runBlocking {
                org.junit.Assert.assertEquals(
                    "Visitar un marcador no debe sobrescribir la posición de lectura",
                    positionLocator, database.readingDao().position(id)?.locator)
            }
            instrumentation.runOnMainSync { opened.finish() }
            instrumentation.waitForIdleSync()
            Thread.sleep(400)
            runBlocking {
                org.junit.Assert.assertEquals(
                    "Cerrar tras visitar un marcador tampoco debe cambiar la posición",
                    positionLocator, database.readingDao().position(id)?.locator)
            }
        } finally {
            instrumentation.runOnMainSync { activity?.finish() }
            instrumentation.waitForIdleSync()
            if (previousMode == null) prefs.edit().remove("native_selection").commit()
            else prefs.edit().putBoolean("native_selection", previousMode).commit()
            epub.delete()
        }
    }

    @Test fun automaticHistoryPersistsOnClosingVisibleEpubWithoutPositionChange() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val epub = File.createTempFile("analytics-epub-", ".epub", context.filesDir)
        instrumentation.context.assets.open("reader-sample.epub").use { input ->
            epub.outputStream().use { input.copyTo(it) }
        }
        val id = UUID.randomUUID().toString()
        val hash = id.replace("-", "") + UUID.randomUUID().toString().replace("-", "")
        val db = AppDatabase.get(context)
        runBlocking {
            db.bookDao().insert(BookEntity(id = id, title = "Historial EPUB", authors = null,
                format = BookFormat.EPUB, fileName = epub.name, localPath = epub.absolutePath,
                contentHash = hash, sizeBytes = epub.length(), addedAt = System.currentTimeMillis()))
        }
        val prefs = context.getSharedPreferences("epub_reader", android.content.Context.MODE_PRIVATE)
        val previous = prefs.getBoolean("native_selection", true)
        prefs.edit().putBoolean("native_selection", true).commit()
        var reader: EpubReaderActivity? = null
        try {
            val opened = instrumentation.startActivitySync(Intent(context, EpubReaderActivity::class.java)
                .putExtra("book_id", id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                as EpubReaderActivity
            reader = opened
            var visible = false
            for (step in 0 until 100) {
                instrumentation.waitForIdleSync()
                instrumentation.runOnMainSync {
                    val text = opened.findViewById<android.widget.TextView>(R.id.epub_native_text)
                    visible = text != null && text.isShown && text.text.isNotBlank() && opened.hasWindowFocus()
                }
                if (visible) break
                Thread.sleep(100)
            }
            assertTrue("EPUB must be visible and focused", visible)
            instrumentation.runOnMainSync { opened.onUserInteraction() }
            Thread.sleep(400)
            instrumentation.runOnMainSync { opened.finish() }
            instrumentation.waitForIdleSync()
            val events = runBlocking {
                var result = db.readingActivityDao().forBook(hash)
                repeat(50) {
                    if (result.isNotEmpty()) return@runBlocking result
                    kotlinx.coroutines.delay(100)
                    result = db.readingActivityDao().forBook(hash)
                }
                result
            }
            assertTrue("Visible EPUB activity must persist", events.any { it.modality == "VISUAL_ESTIMATED" })
            runBlocking { assertTrue("Capture must not write a position", db.readingDao().position(id) == null) }
        } finally {
            instrumentation.runOnMainSync { reader?.finish() }
            prefs.edit().putBoolean("native_selection", previous).commit()
            epub.delete()
        }
    }

    /**
     * Revisión de UX 1.0 (bloqueante A1): el lector se quedaba para siempre en
     * «Preparando el texto adaptable…». Un texto con la misma altura que el
     * anterior no pide layout, y un TextView invalidado bajo la superficie
     * oculta no puede programar un fotograma: nadie avisaba al lector.
     */
    @Test fun sameHeightChapterIsRevealedEvenWhenTheHiddenTextCannotScheduleAFrame() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefs = context.getSharedPreferences("epub_reader", android.content.Context.MODE_PRIVATE)
        val previousMode = prefs.all["native_selection"] as? Boolean
        prefs.edit().putBoolean("native_selection", true).commit()
        val epub = File.createTempFile("book-same-height-", ".epub", context.filesDir)
        Epub2RegressionFixture.write(epub)
        val id = UUID.randomUUID().toString()
        var activity: EpubReaderActivity? = null
        try {
            runBlocking {
                AppDatabase.get(context).bookDao().insert(BookEntity(id = id, title = "Misma altura",
                    authors = null, format = BookFormat.EPUB, fileName = epub.name,
                    localPath = epub.absolutePath, contentHash = id.replace("-", ""),
                    sizeBytes = epub.length(), addedAt = System.currentTimeMillis()))
            }
            val opened = instrumentation.startActivitySync(Intent(context, EpubReaderActivity::class.java)
                .putExtra("book_id", id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as EpubReaderActivity
            activity = opened
            fun awaitShown(): Boolean {
                var shown = false
                for (step in 0 until 100) {
                    instrumentation.runOnMainSync {
                        val text = opened.findViewById<android.widget.TextView>(R.id.epub_native_text)
                        shown = text != null && text.isShown && text.text.isNotBlank()
                    }
                    if (shown) return true
                    Thread.sleep(100)
                }
                return false
            }
            assertTrue("El capítulo inicial debe mostrarse", awaitShown())
            instrumentation.waitForIdleSync()
            Thread.sleep(500)
            val show = EpubReaderActivity::class.java.getDeclaredMethod(
                "showNativeChapter", Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType, org.readium.r2.shared.publication.Locator::class.java,
                String::class.java,
                Double::class.javaObjectType, Boolean::class.javaPrimitiveType)
            show.isAccessible = true
            val index = EpubReaderActivity::class.java.getDeclaredField("nativeIndex")
            index.isAccessible = true
            instrumentation.runOnMainSync {
                // Como tras un toque: el texto queda invalidado y, al ocultarse la
                // superficie en el mismo instante, ya no se vuelve a dibujar.
                opened.findViewById<android.widget.TextView>(R.id.epub_native_text).invalidate()
                // El mismo capítulo: mismo texto, misma altura, ningún layout nuevo.
                show.invoke(opened, index.getInt(opened), 0, null, null, null, false)
            }
            assertTrue("El capítulo debe volver a mostrarse sin esperar a otro gesto", awaitShown())
        } finally {
            instrumentation.runOnMainSync { activity?.finish() }
            instrumentation.waitForIdleSync()
            if (previousMode == null) prefs.edit().remove("native_selection").commit()
            else prefs.edit().putBoolean("native_selection", previousMode).commit()
            epub.delete()
        }
    }

    /**
     * Paso de página por pantallas (decisión del propietario, 22/12/2026): un gesto avanza
     * una pantalla sobre un límite de línea, sin saltarse ninguna; el capítulo adyacente
     * solo se abre al final o al principio, y el anterior por su última pantalla.
     */
    @Test fun pageTurnsMoveOneScreenOnLineBoundariesAndChangeChapterOnlyAtTheEdges() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefs = context.getSharedPreferences("epub_reader", android.content.Context.MODE_PRIVATE)
        val previousMode = prefs.all["native_selection"] as? Boolean
        prefs.edit().putBoolean("native_selection", true).commit()
        val epub = File.createTempFile("book-paging-", ".epub", context.filesDir)
        Epub2RegressionFixture.write(epub)
        val id = UUID.randomUUID().toString()
        val longChapter = 22
        var activity: EpubReaderActivity? = null
        try {
            runBlocking {
                AppDatabase.get(context).bookDao().insert(BookEntity(id = id, title = "Paso de página",
                    authors = null, format = BookFormat.EPUB, fileName = epub.name,
                    localPath = epub.absolutePath, contentHash = id.replace("-", ""),
                    sizeBytes = epub.length(), addedAt = System.currentTimeMillis()))
            }
            val opened = instrumentation.startActivitySync(Intent(context, EpubReaderActivity::class.java)
                .putExtra("book_id", id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as EpubReaderActivity
            activity = opened
            val indexField = EpubReaderActivity::class.java.getDeclaredField("nativeIndex").apply { isAccessible = true }
            val restoringField = EpubReaderActivity::class.java.getDeclaredField("nativeRestoring").apply { isAccessible = true }
            val show = EpubReaderActivity::class.java.getDeclaredMethod(
                "showNativeChapter", Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType, org.readium.r2.shared.publication.Locator::class.java,
                String::class.java,
                Double::class.javaObjectType, Boolean::class.javaPrimitiveType).apply { isAccessible = true }
            val turn = EpubReaderActivity::class.java.getDeclaredMethod(
                "turnNativePage", Int::class.javaPrimitiveType).apply { isAccessible = true }
            fun text() = opened.findViewById<android.widget.TextView>(R.id.epub_native_text)
            fun scroll() = ColumnViews.scrollOf(text())
            // The chapters above come and go: positions are measured inside the chapter being read.
            fun inside() = ColumnViews.scrolledInto(text())
            fun awaitChapter(index: Int): Boolean {
                var ready = false
                for (step in 0 until 150) {
                    instrumentation.runOnMainSync {
                        ready = indexField.getInt(opened) == index && !restoringField.getBoolean(opened) &&
                            text().isShown && text().layout != null
                    }
                    if (ready) return true
                    Thread.sleep(100)
                }
                return false
            }
            assertTrue("El lector debe abrir", awaitChapter(0))
            instrumentation.runOnMainSync { show.invoke(opened, longChapter, 0, null, null, null, false) }
            assertTrue("El capítulo largo debe mostrarse", awaitChapter(longChapter))
            instrumentation.waitForIdleSync()

            var before = 0; var viewport = 0; var lastSeen = 0
            val tapAt = IntArray(2)
            instrumentation.runOnMainSync {
                val layout = text().layout
                val pad = text().totalPaddingTop
                before = inside()
                viewport = scroll().height
                lastSeen = layout.getLineForVertical(before + viewport - pad - 1)
                scroll().getLocationOnScreen(tapAt)
                // Borde derecho, en el cuarto superior: el cursor que TextView deja en la línea
                // tocada no debe hacer retroceder la pantalla recién pasada.
                tapAt[0] += (scroll().width * .93f).toInt()
                tapAt[1] += viewport / 4
            }
            val down = android.os.SystemClock.uptimeMillis()
            for (action in intArrayOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                val event = android.view.MotionEvent.obtain(down, android.os.SystemClock.uptimeMillis(), action,
                    tapAt[0].toFloat(), tapAt[1].toFloat(), 0)
                instrumentation.sendPointerSync(event)
                event.recycle()
            }
            val held = android.os.SystemClock.uptimeMillis() - down
            instrumentation.waitForIdleSync()
            Thread.sleep(600) // los fotogramas en los que TextView recolocaría su cursor
            var after = 0
            instrumentation.runOnMainSync {
                val layout = text().layout
                val pad = text().totalPaddingTop
                after = inside()
                val firstNew = layout.getLineForVertical(after - pad)
                org.junit.Assert.assertEquals("La pantalla debe empezar en un límite de línea",
                    layout.getLineTop(firstNew) + pad, after)
                assertTrue("No se puede saltar ninguna línea ($lastSeen → $firstNew)", firstNew <= lastSeen + 1)
            }
            assertTrue("Debe avanzar casi una pantalla, no menos de media (${after - before} de $viewport; toque de $held ms)",
                after - before > viewport / 2 && after - before <= viewport)

            instrumentation.runOnMainSync { assertTrue(scroll().pageBy(-1)) }
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                val back = inside()
                assertTrue("Retroceder vuelve hacia la pantalla anterior ($back, $before, $after)",
                    back < after && back <= before && after - back <= viewport + text().totalPaddingTop)
            }

            // Guardar un subrayado repinta el capítulo: la lectura no puede volver al principio.
            val paint = EpubReaderActivity::class.java.getDeclaredMethod("paintNativeMarks")
                .apply { isAccessible = true }
            var reading = 0
            instrumentation.runOnMainSync {
                assertTrue(scroll().pageBy(1))
                reading = inside()
                paint.invoke(opened)
            }
            instrumentation.waitForIdleSync()
            Thread.sleep(600)
            instrumentation.runOnMainSync {
                org.junit.Assert.assertEquals("Repintar las marcas no debe mover la lectura",
                    reading, inside())
            }

            // El final del capítulo corre hacia el siguiente: la pantalla que sigue empieza en él.
            instrumentation.runOnMainSync {
                scroll().scrollTo(0, ColumnViews.top(text()) + text().height - scroll().height)
            }
            instrumentation.waitForIdleSync()
            Thread.sleep(1200) // the next chapter joins once the text rests
            instrumentation.runOnMainSync { turn.invoke(opened, 1) }
            assertTrue("Tras el final debe seguir el capítulo siguiente", awaitChapter(longChapter + 1))
            instrumentation.waitForIdleSync()
            Thread.sleep(600)
            instrumentation.runOnMainSync {
                assertTrue("El capítulo siguiente se lee desde su primera línea",
                    inside() <= text().totalPaddingTop)
                // Una pantalla hacia atrás desde el principio vuelve al final del capítulo anterior.
                turn.invoke(opened, -1)
            }
            assertTrue("Al principio debe volver al capítulo anterior", awaitChapter(longChapter))
            instrumentation.waitForIdleSync()
            Thread.sleep(600)
            instrumentation.runOnMainSync {
                val last = text().height - text().totalPaddingBottom
                assertTrue("El capítulo largo debe ocupar varias pantallas", last > scroll().height * 2)
                assertTrue("Retroceder muestra las últimas líneas del capítulo anterior",
                    inside() < last && inside() + scroll().height >= last)
            }
        } finally {
            instrumentation.runOnMainSync { activity?.finish() }
            instrumentation.waitForIdleSync()
            if (previousMode == null) prefs.edit().remove("native_selection").commit()
            else prefs.edit().putBoolean("native_selection", previousMode).commit()
            epub.delete()
        }
    }

    private fun assertReaderLaunches(epub: File) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val id = UUID.randomUUID().toString()
        runBlocking {
            AppDatabase.get(context).bookDao().insert(
                BookEntity(id = id, title = "Prueba de lectura",
                    authors = null, format = BookFormat.EPUB,
                    fileName = epub.name, localPath = epub.absolutePath,
                    contentHash = id.replace("-", ""), sizeBytes = epub.length(),
                    addedAt = System.currentTimeMillis())
            )
        }
        val intent = Intent(context, EpubReaderActivity::class.java).apply {
            putExtra("book_id", id)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        val activity = instrumentation.startActivitySync(intent) as EpubReaderActivity
        try {
            var ready = false
            // Readium publishes asynchronously, so a successful onCreate is not enough.
            for (step in 0 until 100) {
                instrumentation.waitForIdleSync()
                instrumentation.runOnMainSync {
                    ready = activity.supportFragmentManager
                        .findFragmentById(R.id.epub_navigator) is EpubNavigatorFragment
                }
                if (ready) break
                Thread.sleep(200)
            }
            assertTrue("EPUB reader never mounted its Readium navigator", ready)
            instrumentation.runOnMainSync {
                val nativeText = activity.findViewById<android.widget.TextView>(R.id.epub_native_text)
                assertNotNull("Scriptura native text reader must exist", nativeText)
                assertTrue("EPUB must use native TextView selection by default",
                    nativeText.isTextSelectable)
            }
            var nativeReady = false
            for (step in 0 until 100) {
                instrumentation.waitForIdleSync()
                instrumentation.runOnMainSync {
                    val selectionView = activity.findViewById<android.widget.TextView>(
                        R.id.epub_native_text)
                    nativeReady = selectionView.visibility == android.view.View.VISIBLE &&
                        selectionView.text.isNotBlank() && selectionView.isTextSelectable
                }
                if (nativeReady) break
                Thread.sleep(200)
            }
            assertTrue("EPUB should display real native selectable text, not only a hidden TextView",
                nativeReady)
            instrumentation.runOnMainSync {
                val selectionView = activity.findViewById<android.widget.TextView>(
                    R.id.epub_native_text)
                assertTrue("Default selected-text highlight must not be bright cyan",
                    selectionView.highlightColor == 0x66D4B483)
            }
            // Repeated size changes must not close the existing dialog.
            val fontPrefs = context.getSharedPreferences("epub_reader", android.content.Context.MODE_PRIVATE)
            val originalScale = fontPrefs.getFloat("font", 1.1f)
            val initialPx = activity.findViewById<android.widget.TextView>(R.id.epub_native_text).textSize
            // Full screen (revisión UX 1.0, tanda 5): the book opens with no controls over the text,
            // a tap on the centre shows them and nothing moves underneath.
            fun chrome(name: String) = EpubReaderActivity::class.java.getDeclaredField(name)
                .apply { isAccessible = true }.get(activity) as android.view.View
            val nativeText = activity.findViewById<android.widget.TextView>(R.id.epub_native_text)
            val nativeScroll = ColumnViews.scrollOf(nativeText)
            fun tapCentre() {
                val bounds = android.graphics.Rect()
                instrumentation.runOnMainSync { assertTrue(nativeScroll.getGlobalVisibleRect(bounds)) }
                val down = android.os.SystemClock.uptimeMillis()
                for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                    val event = android.view.MotionEvent.obtain(down, android.os.SystemClock.uptimeMillis(), action,
                        bounds.exactCenterX(), bounds.exactCenterY(), 0)
                    try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
                }
                instrumentation.waitForIdleSync()
            }
            for (step in 0 until 100) {
                var shown = false
                instrumentation.runOnMainSync { shown = nativeText.isShown && activity.hasWindowFocus() }
                if (shown) break
                Thread.sleep(100)
            }
            var scrollBefore = 0
            var layoutBefore: android.text.Layout? = null
            instrumentation.runOnMainSync {
                assertTrue("The book must open on the full screen, controls hidden",
                    chrome("controls").visibility != android.view.View.VISIBLE &&
                        chrome("footer").visibility != android.view.View.VISIBLE)
                assertEquals("The text must own the whole reading area",
                    (activity.findViewById<android.view.View>(android.R.id.content)).height, nativeScroll.height)
                scrollBefore = nativeScroll.scrollY
                layoutBefore = nativeText.layout
            }
            tapCentre()
            instrumentation.runOnMainSync {
                assertTrue("A tap on the centre must show header and footer",
                    chrome("controls").isShown && chrome("footer").isShown)
                assertEquals("Showing the controls must not scroll the text", scrollBefore, nativeScroll.scrollY)
                assertTrue("Showing the controls must not re-lay out the text", layoutBefore === nativeText.layout)
            }
            try {
                androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.withText(
                    activity.getString(R.string.epub_settings))).perform(androidx.test.espresso.action.ViewActions.click())
                val larger = originalScale <= 1.7f
                val action = if (larger) R.string.reader_font_increase else R.string.reader_font_decrease
                repeat(2) {
                    androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.withText(action))
                        .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                        .perform(androidx.test.espresso.action.ViewActions.click())
                }
                val actual = fontPrefs.getFloat("font", 1.1f)
                assertTrue("Two adjustments within one menu must persist", if (larger) actual > originalScale + .15f else actual < originalScale - .15f)
                val finalPx = activity.findViewById<android.widget.TextView>(R.id.epub_native_text).textSize
                assertTrue("Text must resize immediately", if (larger) finalPx > initialPx else finalPx < initialPx)
                androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.withText(R.string.reader_settings_done))
                    .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog()).perform(androidx.test.espresso.action.ViewActions.click())
            } finally {
                fontPrefs.edit().putFloat("font", originalScale).commit()
            }
            // The index says which chapter the reader is in.
            androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.withText(
                activity.getString(R.string.epub_contents))).perform(androidx.test.espresso.action.ViewActions.click())
            androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.withText(
                org.hamcrest.Matchers.containsString("estás aquí")))
                .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                .check(androidx.test.espresso.assertion.ViewAssertions.matches(
                    androidx.test.espresso.matcher.ViewMatchers.isDisplayed()))
            androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.withText("Cerrar"))
                .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                .perform(androidx.test.espresso.action.ViewActions.click())
            // A second tap hides them again; no redundant «Concentración» action remains and
            // page turns never depend on an on-screen chapter arrow.
            val scrollShown = nativeScroll.scrollY
            tapCentre()
            instrumentation.runOnMainSync {
                fun find(view: android.view.View, matches: (android.view.View) -> Boolean): android.view.View? {
                    if (matches(view)) return view
                    if (view is android.view.ViewGroup) {
                        for (i in 0 until view.childCount) {
                            find(view.getChildAt(i), matches)?.let { return it }
                        }
                    }
                    return null
                }
                val decor = activity.window.decorView
                assertTrue("The centre tap replaces the old focus-mode button", find(decor) {
                    it is android.widget.TextView && it.text.toString() == "Concentración"
                } == null)
                assertEquals("Hiding the controls must not scroll the text", scrollShown, nativeScroll.scrollY)
                val previous = find(decor) { it.contentDescription == "Capítulo anterior" }
                val next = find(decor) { it.contentDescription == "Capítulo siguiente" }
                assertTrue("Previous chapter arrow must not exist", previous == null)
                assertTrue("Next chapter arrow must not exist", next == null)
                val headerField = EpubReaderActivity::class.java.getDeclaredField("controls")
                headerField.isAccessible = true
                assertTrue("Focus mode must hide the header",
                    (headerField.get(activity) as android.view.View).visibility != android.view.View.VISIBLE)
                val footerField = EpubReaderActivity::class.java.getDeclaredField("footer")
                footerField.isAccessible = true
                assertTrue("Focus mode must hide all footer controls",
                    (footerField.get(activity) as android.view.View).visibility != android.view.View.VISIBLE)
            }
            assertTrue("EPUB reader closed during opening", !activity.isFinishing && !activity.isDestroyed)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            instrumentation.waitForIdleSync()
        }
    }
}
