package com.javierrb35.bibliotecaia.importer

import org.junit.Assert.*
import org.junit.Test
import javax.xml.parsers.DocumentBuilderFactory

class EpubPublicationYearsTest {
    private fun read(metadata: String) = EpubPublicationYears.read(
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse("""
                <package xmlns="http://www.idpf.org/2007/opf" xmlns:opf="http://www.idpf.org/2007/opf"
                    xmlns:dc="http://purl.org/dc/elements/1.1/">
                  <metadata>$metadata</metadata>
                </package>
            """.trimIndent().byteInputStream()))
    @Test fun originalAndEditionStayDistinct() {
        val years = read("""<dc:date>2024-01-03</dc:date><dc:date opf:event="original-publication">1605</dc:date>""")
        assertEquals(1605, years.original)
        assertEquals(2024, years.edition)
    }
    @Test fun editionDateIsFallbackAndModificationIsNotPublication() {
        assertEquals(1984, read("""<dc:date opf:event="publication">1984-05</dc:date>""").edition)
        val unknown = read("""<dc:date opf:event="creation">2019</dc:date><meta property="dcterms:modified">2026-02-01</meta><dc:date>0000</dc:date>""")
        assertNull(unknown.original)
        assertNull(unknown.edition)
    }
}
