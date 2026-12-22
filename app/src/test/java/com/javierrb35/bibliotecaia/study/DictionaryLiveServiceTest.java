package com.javierrb35.bibliotecaia.study;

import org.junit.Test;
import org.junit.Assume;
import static org.junit.Assert.*;

/** Explicit online acceptance; ordinary JVM tests stay deterministic/offline. */
public class DictionaryLiveServiceTest {
    @Test public void actualMediaWikiResponseProvidesSpanishSenses() throws Exception {
        Assume.assumeTrue("Live service check is opt-in", "1".equals(System.getenv("BIBLIOTECA_LIVE_DICTIONARY")));
        for (String word : new String[]{"rijoso", "ávido", "rijosos"}) {
            DictionaryLookup.Entry entry = DictionaryLookup.lookup(word);
            assertNotNull("No Spanish definition returned for " + word, entry);
            assertFalse("Empty definition for " + word, entry.definition.trim().isEmpty());
            assertTrue("Missing revision provenance", entry.url.startsWith("https://es.wiktionary.org/"));
            System.out.println("LIVE " + word + " | " + entry.url + " | " + entry.definition.replace('\n', ' '));
            if ("rijoso".equals(word)) {
                String meaning = entry.definition.toLowerCase(java.util.Locale.ROOT);
                assertTrue("Expected first sense about conflict, not translation or etymology", meaning.contains("reñir") || meaning.contains("contienda"));
            }
        }
    }
    @Test public void inflectedFormsReachTheMeaningOfTheirBaseWord() throws Exception {
        Assume.assumeTrue("Live service check is opt-in", "1".equals(System.getenv("BIBLIOTECA_LIVE_DICTIONARY")));
        String[][] cases = {{"arracimados", "arracimar"}, {"arracimado", "arracimar"}, {"anduvieron", "andar"}};
        for (String[] item : cases) {
            DictionaryLookup.Entry entry = DictionaryLookup.lookup(item[0]);
            assertNotNull("No definition returned for " + item[0], entry);
            System.out.println("LIVE " + item[0] + " | " + entry.origin + " | " + entry.definition.replace('\n', ' '));
            assertEquals("Base word of " + item[0], item[1], entry.origin);
        }
        assertTrue(DictionaryLookup.lookup("arracimados").definition.contains("racimo"));
        DictionaryLookup.Entry both = DictionaryLookup.lookup("vino");
        System.out.println("LIVE vino | " + both.definition.replace('\n', ' '));
        assertTrue("Noun meaning missing", both.definition.contains("Bebida"));
        assertTrue("Conjugated verb missing", both.definition.contains("De venir:"));
    }
}
