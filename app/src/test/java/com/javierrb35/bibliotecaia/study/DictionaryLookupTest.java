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
    @Test public void keepsSensesWhoseNumberCarriesASubjectLabelAndDropsHomographIndexes() {
        String html="<h2 id='Español'>Español</h2><h3>Sustantivo</h3><dl><dt>1 <span>Gastronomía</span></dt>"
            +"<dd>Bebida como el vino<sub>1</sub> tinto.</dd><dt>Uso</dt><dd>Coloquial.</dd></dl>";
        assertEquals("1. Bebida como el vino tinto.",DictionaryLookup.extractSpanish(html));
    }
    @Test public void readsWordClassesListedAfterATranslationSection() {
        String html="<h2 id='Español'>Español</h2><h3>Sustantivo</h3><dl><dt>1</dt><dd>Bebida.</dd></dl>"
            +"<h3>Traducciones</h3><dl><dt>1</dt><dd>Wine</dd></dl>"
            +"<h3>Forma verbal</h3><dl><dt>1</dt><dd>Tercera persona de venir.</dd></dl>";
        assertEquals("1. Bebida.\n2. Tercera persona de venir.",DictionaryLookup.extractSpanish(html));
    }
    @Test public void noDefinitionWhenOnlyEtymologyExists() {
        assertNull(DictionaryLookup.extractSpanish("<h2 id='Español'>Español</h2><h3>Etimología</h3><p>Origen</p>"));
    }

    private static DictionaryLookup.Page page(String word,String... senses) {
        java.util.List<DictionaryLookup.Sense> list=new java.util.ArrayList<>();
        for(String sense:senses) list.add(new DictionaryLookup.Sense(sense));
        return new DictionaryLookup.Page(list,"url:"+word);
    }
    private static DictionaryLookup.Entry resolve(String word,DictionaryLookup.Page... pages) throws Exception {
        java.util.Map<String,DictionaryLookup.Page> known=new java.util.HashMap<>();
        for(DictionaryLookup.Page page:pages) known.put(page.url.substring(4),page);
        return DictionaryLookup.resolve(word,known::get);
    }
    @Test public void followsPluralAndParticipleToTheVerbMeaning() throws Exception {
        DictionaryLookup.Entry entry=resolve("arracimados",
            page("arracimados","Forma del plural de arracimado, participio de arracimar."),
            page("arracimado","Participio de arracimar."),
            page("arracimar","Unir o disponer algo en forma de racimo."));
        assertEquals("1. Unir o disponer algo en forma de racimo.",entry.definition);
        assertEquals("arracimar",entry.origin);
        assertEquals("url:arracimar",entry.url);
    }
    @Test public void pluralOfAParticipleWithItsOwnMeaningStopsThere() throws Exception {
        DictionaryLookup.Entry entry=resolve("cansados",
            page("cansados","Forma del plural de cansado, participio de cansar."),
            page("cansado","Débil físicamente.","Participio de cansar."),
            page("cansar","Causar cansancio."));
        assertEquals("1. Débil físicamente.",entry.definition);
        assertEquals("cansado",entry.origin);
    }
    @Test public void ownMeaningAndConjugatedVerbAreBothShown() throws Exception {
        DictionaryLookup.Entry entry=resolve("vino",
            page("vino","De color rojo intenso.","Bebida alcohólica.","Otra bebida.","Cuarta.",
                "Tercera persona del singular (él, ella, ello; usted, 2.ª persona) del pretérito perfecto simple de indicativo de venir."),
            page("venir","Trasladarse hacia aquí."));
        assertEquals("1. De color rojo intenso.\n2. Bebida alcohólica.\n3. Otra bebida.\n\nDe venir:\n1. Trasladarse hacia aquí.",entry.definition);
        assertNull(entry.origin);
        assertEquals("url:vino",entry.url);
    }
    @Test public void unreadableOrCircularBaseKeepsTheLiteralReference() throws Exception {
        String form="Participio de arracimar.";
        assertEquals("1. "+form,resolve("arracimado",page("arracimado",form)).definition);
        assertEquals("1. Plural de b.",resolve("a",page("a","Plural de b."),page("b","Plural de a.")).definition);
        DictionaryLookup.Entry offline=DictionaryLookup.resolve("arracimado",word->{
            if(word.equals("arracimado")) return page(word,form);
            throw new java.io.IOException("offline");
        });
        assertEquals("1. "+form,offline.definition);
    }
    @Test(expected=java.io.IOException.class) public void failureOfTheSelectedWordIsReported() throws Exception {
        DictionaryLookup.resolve("palabra",word->{ throw new java.io.IOException("offline"); });
    }
    @Test public void onlyGrammaticalReferencesHaveABase() {
        assertEquals("andar",new DictionaryLookup.Sense("Tercera persona del plural (ellos, ellas; ustedes, 2.ª persona) del pretérito perfecto simple de indicativo de andar o de andarse.").base);
        assertEquals("resquebrajado",new DictionaryLookup.Sense("Forma del femenino de resquebrajado, participio de resquebrajar.").base);
        DictionaryLookup.Sense small=new DictionaryLookup.Sense("Diminutivo de casa.");
        assertEquals("casa",small.base);
        assertFalse(small.inflection);
        for(String meaning:new String[]{"Unir o disponer algo en forma de racimo.","Forma de gobierno.",
            "Persona que participa de algo.","Variante."})
            assertNull(meaning,new DictionaryLookup.Sense(meaning).base);
    }
}
