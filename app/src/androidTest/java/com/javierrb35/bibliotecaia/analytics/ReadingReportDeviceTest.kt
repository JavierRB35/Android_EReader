package com.javierrb35.bibliotecaia.analytics

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ReadingReportDeviceTest {
    @Test fun nativePdfProducesMultipleReadablePages() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("reading-report-", ".pdf", context.cacheDir)
        try {
            val document = ReadingReport.Document("Informe de lectura — Biblioteca IA",
                (1..160).map { ReadingReport.Row("Por libro", "Obra $it con un título suficientemente largo para comprobar la paginación", it.toLong(), "ms") })
            file.outputStream().use { ReadingReportPdf.write(document, it) }
            assertTrue(file.length() > 100)
            assertEquals("%PDF", file.inputStream().use { String(ByteArray(4).also { bytes -> java.io.DataInputStream(it).readFully(bytes) }, Charsets.US_ASCII) })
            val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            PdfRenderer(descriptor).use { renderer ->
                assertTrue(renderer.pageCount > 1)
            }
        } finally { file.delete() }
    }

    @Test fun periodicWorkerPathProducesRealClosedPeriodReportsAndRejectsStalePublication() = kotlinx.coroutines.runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = app.getSharedPreferences("reading_periodic_report", android.content.Context.MODE_PRIVATE)
        val before = prefs.all.toMap()
        // QA app only: preserve any prior report files, and use an isolated Room database.
        val existing = app.filesDir.listFiles().orEmpty().filter { it.name.startsWith("reading-periodic-latest-") }
        val backup = File(app.cacheDir, "periodic-fixture-" + java.util.UUID.randomUUID()).apply { mkdirs() }
        val db = androidx.room.Room.inMemoryDatabaseBuilder(app,
            com.javierrb35.bibliotecaia.data.AppDatabase::class.java).build()
        val zone = java.time.ZoneId.of("UTC")
        val today = java.time.LocalDate.of(2026, 12, 3)
        val from = java.time.LocalDate.of(2026, 11, 23)
        val until = from.plusDays(7)
        val hash = "a".repeat(64)
        val otherHash = "b".repeat(64)
        val author = "Autor de prueba C11"
        fun stamp(day: java.time.LocalDate) = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val fixture = com.javierrb35.bibliotecaia.data.BookEntity("periodic-fixture", "Título de prueba C11", author,
            com.javierrb35.bibliotecaia.data.BookFormat.EPUB, "fixture.epub", "", hash, 1, stamp(from))
        fun row(id: String, book: String, day: java.time.LocalDate, minutes: Long) =
            com.javierrb35.bibliotecaia.data.ReadingActivityEntity(id, id, book, "synthetic-device",
                stamp(day), stamp(day) + minutes * 60_000L, zone.id, "MANUAL")
        val rows = listOf(row("included", hash, from, 17), row("current-week", hash, until, 90),
            row("outside-catalogue", otherHash, from, 80))
        fun setFormat(format: ReadingPeriodicReports.Format): ReadingPeriodicReports.Settings {
            val token = java.util.UUID.randomUUID().toString()
            assertTrue(prefs.edit().clear().putBoolean("enabled", true).putString("cadence", "WEEKLY")
                .putString("format", format.name).putString("mode", "MANUAL").putString("zone", zone.id)
                .putString("token", token).putString("dimensions", ReadingDimensions(author = author).encode()).commit())
            return requireNotNull(ReadingPeriodicReports.settings(app))
        }
        fun copy(settings: ReadingPeriodicReports.Settings): ByteArray = java.io.ByteArrayOutputStream().use {
            ReadingPeriodicReports.copyLatest(app, settings.token, until.toString(), settings.format, it)
            it.toByteArray()
        }
        try {
            existing.forEach { it.copyTo(File(backup, it.name), overwrite = true) }
            prefs.edit().clear().commit()
            assertEquals(androidx.work.ListenableWorker.Result.success(), ReadingPeriodicReports.runReport(app,
                database = { error("Disabled report must not open Room") }, today = { today }))
            assertNull(ReadingPeriodicReports.latest(app))
            db.bookDao().insert(fixture)
            db.readingActivityDao().record(rows)
            val note = com.javierrb35.bibliotecaia.data.AnnotationEntity("private-note", fixture.id,
                null, "", "PRIVATE_NOTE_SENTINEL", "NOTE", 0, stamp(from), stamp(from))
            db.readingDao().insertAnnotation(note)
            var previous: ReadingPeriodicReports.Settings? = null
            for (format in ReadingPeriodicReports.Format.entries) {
                val settings = setFormat(format)
                assertNull(ReadingPeriodicReports.latest(app))
                assertEquals(androidx.work.ListenableWorker.Result.success(),
                    ReadingPeriodicReports.runReport(app, { db }, { today }))
                val latest = requireNotNull(ReadingPeriodicReports.latest(app))
                assertEquals(until, latest.until)
                assertEquals(settings.token, latest.token)
                assertEquals(format, latest.format)
                val bytes = copy(settings)
                assertTrue(bytes.size > 100)
                when (format) {
                    ReadingPeriodicReports.Format.MARKDOWN -> {
                        val md = bytes.toString(Charsets.UTF_8)
                        assertTrue(md.contains("| Indicadores | Tiempo registrado | 1020000 | ms |"))
                        assertTrue(md.contains("Título de prueba C11"))
                        assertFalse(md.contains("PRIVATE_NOTE_SENTINEL"))
                        assertFalse(md.contains("synthetic-device"))
                        assertFalse(md.contains(hash))
                    }
                    ReadingPeriodicReports.Format.EXCEL -> {
                        val zip = java.util.zip.ZipInputStream(bytes.inputStream())
                        zip.use {
                            var sheet: String? = null
                            while (true) {
                                val entry = it.nextEntry ?: break
                                if (entry.name == "xl/worksheets/sheet1.xml") sheet = it.readBytes().toString(Charsets.UTF_8)
                                it.closeEntry()
                            }
                            val xml = requireNotNull(sheet)
                            assertTrue(xml.contains("<v>1020000</v>"))
                            assertTrue(xml.contains("Título de prueba C11"))
                            assertFalse(xml.contains("PRIVATE_NOTE_SENTINEL"))
                        }
                    }
                    ReadingPeriodicReports.Format.PDF -> {
                        val pdf = File.createTempFile("worker-report-", ".pdf", app.cacheDir)
                        try {
                            pdf.writeBytes(bytes)
                            PdfRenderer(ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY)).use {
                                assertTrue(it.pageCount >= 1)
                                it.openPage(0).use { page ->
                                    val bitmap = android.graphics.Bitmap.createBitmap(page.width, page.height,
                                        android.graphics.Bitmap.Config.ARGB_8888)
                                    try { page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
                                    finally { bitmap.recycle() }
                                }
                            }
                        } finally { pdf.delete() }
                    }
                }
                // A repeated invocation for the same closed period is idempotent.
                assertEquals(androidx.work.ListenableWorker.Result.success(), ReadingPeriodicReports.runReport(app,
                    { error("Already generated must not reopen Room") }, { today }))
                assertArrayEquals(bytes, copy(settings))
                previous?.let { stale ->
                    val temp = File.createTempFile("stale-report-", ".tmp", app.cacheDir)
                    try {
                        temp.writeText("STALE_REPORT")
                        ReadingPeriodicReports.publish(app, stale, until, temp)
                        assertArrayEquals(bytes, copy(settings))
                    } finally { temp.delete() }
                    assertTrue(runCatching { copy(stale) }.isFailure)
                }
                previous = settings
            }
            assertEquals(rows.toSet(), db.readingActivityDao().all().toSet())
            prefs.edit().clear().commit()
            assertNull(ReadingPeriodicReports.latest(app))
        } finally {
            db.close()
            app.filesDir.listFiles().orEmpty().filter { it.name.startsWith("reading-periodic-latest-") }.forEach { it.delete() }
            backup.listFiles().orEmpty().forEach { it.copyTo(File(app.filesDir, it.name), overwrite = true) }
            backup.deleteRecursively()
            val editor = prefs.edit().clear()
            before.forEach { (key, value) ->
                when (value) {
                    is String -> editor.putString(key, value)
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Float -> editor.putFloat(key, value)
                    is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
                }
            }
            editor.commit()
        }
    }

    @Test fun configuredPeriodicWorkActuallyGeneratesAndDisablesLocalReport() = kotlinx.coroutines.runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        // This is a real scheduled job against the QA application's own DB.
        // Never replace a user's existing schedule in an installed production app.
        assertTrue("Real scheduling test requires isolated QA package", app.packageName.endsWith(".qa"))
        assertNull("QA periodic schedule must start disabled", ReadingPeriodicReports.settings(app))
        val wm = androidx.work.WorkManager.getInstance(app)
        val workName = "reading-periodic-report"
        fun work() = wm.getWorkInfosForUniqueWork(workName).get(10, java.util.concurrent.TimeUnit.SECONDS)
        assertTrue(work().all { it.state.isFinished })
        val prefs = app.getSharedPreferences("reading_periodic_report", android.content.Context.MODE_PRIVATE)
        val before = prefs.all.toMap()
        val previousFiles = app.filesDir.listFiles().orEmpty().filter { it.name.startsWith("reading-periodic-latest-") }
        val backup = File(app.cacheDir, "periodic-work-fixture-" + java.util.UUID.randomUUID()).apply { mkdirs() }
        val db = com.javierrb35.bibliotecaia.data.AppDatabase.get(app)
        val zone = java.time.ZoneId.of("UTC")
        val today = java.time.LocalDate.now(zone)
        val window = ReadingPeriodicReports.completedWindow(ReadingPeriodicReports.Cadence.WEEKLY, today)
        val token = java.util.UUID.randomUUID().toString()
        val hash = token.replace("-", "") + java.util.UUID.randomUUID().toString().replace("-", "")
        val title = "C11 real worker $token"
        val start = window.from.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val book = com.javierrb35.bibliotecaia.data.BookEntity(token, title, "QA worker",
            com.javierrb35.bibliotecaia.data.BookFormat.EPUB, "fixture.epub", "", hash, 1, start)
        val event = com.javierrb35.bibliotecaia.data.ReadingActivityEntity("$token-event", "$token-session", hash,
            "qa-worker", start, start + 11 * 60_000L, zone.id, "MANUAL")
        val exported = File.createTempFile("c11-export-", ".md", app.cacheDir)
        try {
            previousFiles.forEach { it.copyTo(File(backup, it.name), overwrite = true) }
            db.bookDao().insert(book)
            db.readingActivityDao().record(listOf(event))
            val scope = ReadingDashboardView.Scope(window, hash, ReadingDashboardView.Mode.MANUAL)
            ReadingPeriodicReports.configure(app, ReadingPeriodicReports.Cadence.WEEKLY,
                ReadingPeriodicReports.Format.MARKDOWN, scope, zone)
            val configured = requireNotNull(ReadingPeriodicReports.settings(app))
            // Do not call runReport directly: require the actual configured
            // WorkManager job to produce its local output.
            val latest = kotlinx.coroutines.withTimeout(45_000L) {
                while (true) {
                    val current = ReadingPeriodicReports.latest(app)
                    if (current != null) return@withTimeout current
                    kotlinx.coroutines.delay(200)
                }
                @Suppress("UNREACHABLE_CODE")
                error("unreachable")
            }
            assertEquals(window.until, latest.until)
            assertEquals(configured.token, latest.token)
            val active = work().filterNot { it.state.isFinished }
            assertEquals(1, active.size)
            assertTrue(active.single().tags.contains(ReadingPeriodicReportWorker::class.java.name))
            exported.outputStream().use {
                ReadingPeriodicReports.copyLatest(app, latest.token, latest.until.toString(), latest.format, it)
            }
            val content = exported.readText()
            assertTrue(content.contains("| Indicadores | Tiempo registrado | 660000 | ms |"))
            assertTrue(content.contains(title))
            assertFalse(content.contains(hash))
            assertFalse(content.contains("qa-worker"))
            ReadingPeriodicReports.disable(app)
            wm.cancelUniqueWork(workName).result.get(10, java.util.concurrent.TimeUnit.SECONDS)
            assertNull(ReadingPeriodicReports.settings(app))
            assertNull(ReadingPeriodicReports.latest(app))
            assertTrue(work().all { it.state.isFinished })
            assertTrue(app.filesDir.listFiles().orEmpty().none { it.name.startsWith("reading-periodic-latest-") })
            assertEquals(content, exported.readText())
            assertEquals(event, db.readingActivityDao().find(event.id))
        } finally {
            ReadingPeriodicReports.disable(app)
            wm.cancelUniqueWork(workName).result.get(10, java.util.concurrent.TimeUnit.SECONDS)
            val sql = db.openHelper.writableDatabase
            sql.execSQL("DELETE FROM reading_activity WHERE id = ?", arrayOf<Any>(event.id))
            sql.execSQL("DELETE FROM books WHERE id = ?", arrayOf<Any>(book.id))
            backup.listFiles().orEmpty().forEach { it.copyTo(File(app.filesDir, it.name), overwrite = true) }
            backup.deleteRecursively()
            exported.delete()
            val editor = prefs.edit().clear()
            before.forEach { (key, value) ->
                when (value) {
                    is String -> editor.putString(key, value)
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Float -> editor.putFloat(key, value)
                    is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
                }
            }
            editor.commit()
        }
    }
}
