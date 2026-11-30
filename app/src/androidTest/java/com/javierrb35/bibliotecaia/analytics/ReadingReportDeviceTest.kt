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
}
