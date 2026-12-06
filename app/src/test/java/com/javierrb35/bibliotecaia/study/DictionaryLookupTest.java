package com.javierrb35.bibliotecaia.study;

import org.junit.Test;
import static org.junit.Assert.*;

public class DictionaryLookupTest {
    @Test public void onlySingleWordIsSentAndAccentPreserved() {
        assertEquals("rijoso",DictionaryLookup.word(" Rijoso "));
        assertEquals("ávido",DictionaryLookup.word("Ávido"));
        assertNull(DictionaryLookup.word("dos palabras"));
        assertNull(DictionaryLookup.word("123"));
        assertNull(DictionaryLookup.word(null));
    }
    @Test public void extractsNumberedSpanishSensesWithoutExamplesOrOtherLanguages() {
        String html="<h2 id='Francés'>Francés</h2><dl><dt>1</dt><dd>Other</dd></dl>"
            +"<h2><span id='Español'>Español</span></h2><h3>Adjetivo</h3>"
            +"<dl><dt>1</dt><dd>Que tiende a <a>reñir</a>.<ul><li>Ejemplo</li></ul></dd>"
            +"<dt>2</dt><dd>Segunda acepción.</dd><dt>Etimología</dt><dd>Origen</dd></dl>"
            +"<h3>Traducciones</h3><dl><dt>3</dt><dd>Traducción</dd></dl>";
        assertEquals("1. Que tiende a reñir.\n2. Segunda acepción.",DictionaryLookup.extractSpanish(html));
        assertNull(DictionaryLookup.extractSpanish("<h2>Inglés</h2><dl><dt>1</dt><dd>Other</dd></dl>"));
    }
    @Test public void noDefinitionWhenOnlyEtymologyExists() {
        assertNull(DictionaryLookup.extractSpanish("<h2 id='Español'>Español</h2><h3>Etimología</h3><p>Origen</p>"));
    }
}
