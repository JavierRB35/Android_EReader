package com.javierrb35.bibliotecaia.reader.epub

import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class EpubSearchMatchTest {
    private val text = "La casa era vieja.\n\nNadie vivía en la casa azul.\n\nAl final, la casa ardió."

    @Test fun theChosenResultOpensNotTheFirstEqualWord() {
        assertEquals(text.indexOf("casa azul"),
            EpubSearchMatch.offset(text, "casa", "Nadie vivía en la ", " azul. Al final"))
        assertEquals(text.indexOf("casa ardió"),
            EpubSearchMatch.offset(text, "casa", "azul.   Al final, la ", " ardió."))
    }

    @Test fun withoutContextTheFirstMatchIsTaken() {
        assertEquals(text.indexOf("casa"), EpubSearchMatch.offset(text, "casa", null, null))
        assertEquals(text.indexOf("casa"), EpubSearchMatch.offset(text, "CASA", "", ""))
        assertNull(EpubSearchMatch.offset(text, "castillo", "la ", " azul"))
        assertNull(EpubSearchMatch.offset(text, "", "la ", " azul"))
    }

    /** Several chapters in one file: each contents entry opens at its own place. */
    @Test fun anchorsPointAtTheFirstVisibleCharacterOfTheirElement() {
        val body = Jsoup.parse("<body>\n <h1 id='uno'>Capítulo  uno</h1>\n <p>Texto\n del uno.</p>\n\n" +
            "<a name='dos'></a>\n<h1>Capítulo dos</h1><p>Texto <b id='b'>del</b> dos.</p><p id='fin'> </p></body>").body()
        val parsed = NativeEpubText.parse(body)
        assertEquals(NativeEpubText.readableText(body), parsed.text)
        assertTrue(parsed.text.substring(parsed.anchors.getValue("uno")).startsWith("Capítulo uno"))
        assertTrue(parsed.text.substring(parsed.anchors.getValue("dos")).startsWith("Capítulo dos"))
        assertTrue(parsed.text.substring(parsed.anchors.getValue("b")).startsWith("del dos."))
        assertEquals(parsed.text.length, parsed.anchors.getValue("fin"))
        val chapter = NativeEpubText.Chapter("c.xhtml", "", parsed.text, anchors = parsed.anchors)
        assertEquals(parsed.anchors["dos"], chapter.anchorOffset("c.xhtml#dos"))
        assertNull(chapter.anchorOffset("c.xhtml"))
        assertNull(chapter.anchorOffset("c.xhtml#otro"))
    }

    @Test fun theContentsMarkTheSectionBeingRead() {
        val toc = listOf("a.xhtml", "b.xhtml#uno", "b.xhtml#dos", "c.xhtml")
        val spine = listOf("a.xhtml", "b.xhtml", "c.xhtml")
        val starts = mapOf("b.xhtml#uno" to 0, "b.xhtml#dos" to 500)
        assertEquals(1, EpubChapterNavigation.currentTocIndex(toc, spine, "b.xhtml", starts::get, 499))
        assertEquals(2, EpubChapterNavigation.currentTocIndex(toc, spine, "b.xhtml", starts::get, 500))
        assertEquals(1, EpubChapterNavigation.currentTocIndex(toc, spine, "b.xhtml"))
    }
}
