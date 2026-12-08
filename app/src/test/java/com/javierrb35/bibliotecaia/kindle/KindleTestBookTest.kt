package com.javierrb35.bibliotecaia.kindle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

class KindleTestBookTest {
    @Test
    fun testBookIsAMinimalValidEpub() {
        val bytes = ByteArrayOutputStream().also { KindleTestBook.write(it) }.toByteArray()
        // OCF: «mimetype» va primero, sin comprimir, en el desplazamiento 38.
        assertEquals("mimetypeapplication/epub+zip", String(bytes, 30, 28, Charsets.US_ASCII))
        val entries = mutableMapOf<String, String>()
        var first: ZipEntry? = null
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (first == null) first = entry
                entries[entry.name] = zip.readBytes().toString(Charsets.UTF_8)
            }
        }
        assertEquals("mimetype", first!!.name)
        assertEquals(ZipEntry.STORED, first!!.method)
        assertEquals(setOf("mimetype", "META-INF/container.xml", "OEBPS/content.opf",
            "OEBPS/nav.xhtml", "OEBPS/prueba.xhtml"), entries.keys)
        assertTrue(entries.getValue("META-INF/container.xml").contains("OEBPS/content.opf"))
        val opf = entries.getValue("OEBPS/content.opf")
        assertTrue(opf.contains("<dc:title>Prueba de Biblioteca IA"))
        assertTrue(opf.contains("dcterms:modified"))
        assertTrue(opf.contains("properties=\"nav\""))
        assertTrue(bytes.size < 8 * 1024)
    }
}
