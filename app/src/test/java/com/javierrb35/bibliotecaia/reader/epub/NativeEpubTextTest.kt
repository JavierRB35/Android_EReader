package com.javierrb35.bibliotecaia.reader.epub

import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class NativeEpubTextTest {
    @Test fun preservesParagraphBoundariesAndExactSelectionWords() {
        val html = """
          <html><body><h1>Capítulo I</h1>
          <p>En un lugar de la Mancha</p>
          <p>de cuyo nombre no quiero acordarme.</p>
          <p>Otra frase <b>con varias palabras</b> y acentos: áéíóú.</p>
          </body></html>
        """.trimIndent()
        val text = NativeEpubText.readableText(Jsoup.parse(html).body())
        assertTrue(text.contains("En un lugar de la Mancha"))
        assertTrue(text.contains("de cuyo nombre no quiero acordarme."))
        assertTrue(text.contains("Otra frase con varias palabras y acentos: áéíóú."))
        assertTrue(text.contains("\n\n"))
    }

    @Test fun htmlMarkupNeverBecomesVisibleSelectionContent() {
        val text = NativeEpubText.readableText(Jsoup.parse(
            "<html><body><p>Texto principal.</p><script>alert(1)</script><p>Fin.</p></body></html>"
        ).also { it.select("script").remove() }.body())
        assertFalse(text.contains("alert"))
        assertTrue(text.contains("Texto principal."))
    }

    @Test fun repeatedQuoteOffsetsAreStableInNativeRendering() {
        val body = Jsoup.parse("<body><p>Una palabra</p><p>Una palabra</p></body>").body()
        val text = NativeEpubText.readableText(body)
        val quote = "Una palabra"
        assertTrue(text.lastIndexOf(quote) > text.indexOf(quote))
        assertEquals(2, Regex(Regex.escape(quote)).findAll(text).count())
    }

    /** Revisión UX 1.0, tanda 5: titles are styled, and not one character of the text moves. */
    @Test fun headingsAreLocatedWithoutChangingTheTextOrItsOffsets() {
        val body = Jsoup.parse("<body>\n  <h1>Capítulo I</h1>\n  <p>Capítulo I</p>\n" +
            "  <h2>La <i>niebla</i></h2>\n  <p>Texto   con\nespacios.</p></body>").body()
        val (text, headings) = NativeEpubText.readable(body)
        assertEquals("Capítulo I\n\nCapítulo I\n\nLa niebla\n\nTexto con espacios.", text)
        assertEquals(text, NativeEpubText.readableText(body))
        assertEquals(listOf(NativeEpubText.Heading(0, 10, 1), NativeEpubText.Heading(24, 33, 2)), headings)
        assertEquals("La niebla", text.substring(headings[1].start, headings[1].end))
    }

    @Test fun aParagraphEqualToTheTitleBeforeItIsNotTakenForTheTitle() {
        val body = Jsoup.parse("<body><p>Fin</p><h3>Fin</h3><p>Fin</p></body>").body()
        val (text, headings) = NativeEpubText.readable(body)
        assertEquals("Fin\n\nFin\n\nFin", text)
        assertEquals(listOf(NativeEpubText.Heading(5, 8, 3)), headings)
    }

    @Test fun textWithoutHeadingsHasNoneAndEmptyHeadingsAreIgnored() {
        val (text, headings) = NativeEpubText.readable(
            Jsoup.parse("<body><h2> </h2><p>Solo un párrafo.</p></body>").body())
        assertEquals("Solo un párrafo.", text)
        assertTrue(headings.isEmpty())
    }
}
