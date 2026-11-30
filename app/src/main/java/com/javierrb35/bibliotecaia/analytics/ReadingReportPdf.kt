package com.javierrb35.bibliotecaia.analytics

import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import java.io.OutputStream

/** Native PDF export only; no reader, OCR or external dependency. */
internal object ReadingReportPdf {
    fun write(report: ReadingReport.Document, output: OutputStream) {
        val pdf = PdfDocument()
        try {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 11f; typeface = Typeface.DEFAULT }
            var pageNumber = 0
            var page: PdfDocument.Page? = null
            var y = 0f
            fun finish() {
                val current = page ?: return
                paint.textSize = 9f
                current.canvas.drawText("Biblioteca IA · página $pageNumber", 40f, 810f, paint)
                pdf.finishPage(current)
                page = null
            }
            fun start() {
                finish()
                pageNumber++
                page = pdf.startPage(PdfDocument.PageInfo.Builder(595, 842, pageNumber).create())
                paint.textSize = 16f
                paint.typeface = Typeface.DEFAULT_BOLD
                requireNotNull(page).canvas.drawText(report.title, 40f, 44f, paint)
                paint.typeface = Typeface.DEFAULT
                paint.textSize = 11f
                y = 72f
            }
            fun line(raw: String) {
                for (paragraph in raw.replace("\r", "").split('\n')) {
                    if (paragraph.isEmpty()) { y += 15f; continue }
                    var offset = 0
                    while (offset < paragraph.length) {
                        if (page == null || y > 780f) start()
                        var count = paint.breakText(paragraph, offset, paragraph.length, true, 515f, null).coerceAtLeast(1)
                        val end = offset + count
                        if (end < paragraph.length && Character.isHighSurrogate(paragraph[end - 1]) &&
                            Character.isLowSurrogate(paragraph[end])) count = if (count > 1) count - 1 else 2
                        if (offset + count < paragraph.length) {
                            val space = paragraph.lastIndexOf(' ', offset + count - 1)
                            if (space > offset) count = space - offset + 1
                        }
                        requireNotNull(page).canvas.drawText(paragraph.substring(offset, offset + count).trimEnd(), 40f, y, paint)
                        y += 15f
                        offset += count
                    }
                }
            }
            start()
            var section: String? = null
            for (row in report.rows) {
                if (row.section != section) {
                    section = row.section
                    y += 8f
                    if (y > 760f) start()
                    paint.typeface = Typeface.DEFAULT_BOLD
                    line(row.section)
                    paint.typeface = Typeface.DEFAULT
                }
                val value = row.value?.let { "$it ${row.unit}" }.orEmpty()
                line(listOf(row.label, value, row.note).filter { it.isNotBlank() }.joinToString(" · "))
            }
            finish()
            pdf.writeTo(output)
        } finally { pdf.close() }
    }
}
