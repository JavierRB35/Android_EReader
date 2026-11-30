package com.javierrb35.bibliotecaia.analytics

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.StringWriter
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

class ReadingReportTest {
    private val report = ReadingReport.Document("Informe", listOf(
        ReadingReport.Row("Obras", "=HYPERLINK(1) | <autor> & texto", 1250, "ms"),
        ReadingReport.Row("Obras", "Sin datos", null, "ms", "Sin registro")))
    @Test fun markdownEscapesMetadataAndDoesNotInventUnknownValues() {
        val writer = StringWriter()
        ReadingReport.markdown(report, writer)
        assertTrue(writer.toString().contains("\\| &lt;autor&gt; &amp; texto"))
        assertTrue(writer.toString().contains("| Obras | Sin datos |  | ms | Sin registro |"))
    }
    @Test fun realXlsxPreservesNumericCellsAndNeverCreatesFormulas() {
        val bytes = ByteArrayOutputStream().apply { ReadingReport.xlsx(report, this) }.toByteArray()
        val entries = mutableMapOf<String, ByteArray>()
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries[entry.name] = zip.readBytes()
            }
        }
        assertTrue(entries.keys.containsAll(listOf("[Content_Types].xml", "_rels/.rels", "xl/workbook.xml",
            "xl/_rels/workbook.xml.rels", "xl/worksheets/sheet1.xml")))
        entries.values.forEach { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it.inputStream()) }
        val sheet = entries.getValue("xl/worksheets/sheet1.xml").toString(Charsets.UTF_8)
        assertTrue(sheet.contains("<c r=\"C2\"><v>1250</v></c>"))
        assertTrue(sheet.contains("=HYPERLINK(1) | &lt;autor&gt; &amp; texto"))
        assertFalse(sheet.contains("<f>"))
        assertFalse(sheet.contains("r=\"C3\""))
    }
}
