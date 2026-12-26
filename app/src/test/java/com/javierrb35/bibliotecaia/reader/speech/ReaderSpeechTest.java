package com.javierrb35.bibliotecaia.reader.speech;

import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

public class ReaderSpeechTest {
    private static String joined(String text, List<int[]> parts) {
        StringBuilder out = new StringBuilder();
        for (int[] part : parts) out.append(text, part[0], part[1]).append('|');
        return out.toString();
    }

    @Test public void splitsLongParagraphsWithoutLosingWords() {
        String text = "Lectura ".repeat(600);
        List<int[]> parts = ReaderSpeech.segments(text, 500);
        assertTrue(parts.size() > 2);
        assertEquals(text.replace(" ", ""), joined(text, parts).replace("|", "").replace(" ", ""));
        for (int[] part : parts) assertTrue(part[1] - part[0] <= 500);
    }
    @Test public void breaksAtParagraphsAndSentencesKeepingOffsets() {
        String text = "Uno.\n\n* * *\n\n  Dos.";
        assertEquals("Uno.|Dos.|", joined(text, ReaderSpeech.segments(text, 600)));
        String sentences = "Primera frase bastante larga. Segunda frase bastante larga. Tercera.";
        assertEquals("Primera frase bastante larga.|Segunda frase bastante larga. Tercera.|",
            joined(sentences, ReaderSpeech.segments(sentences, 40)));
    }
    @Test public void startsWhereTheReaderIsAndSkipsByParagraph() {
        List<int[]> parts = List.of(new int[]{0, 100}, new int[]{102, 300}, new int[]{302, 400});
        assertEquals(0, ReaderSpeech.segmentAt(parts, 50));
        assertEquals(1, ReaderSpeech.segmentAt(parts, 100));
        assertEquals(-1, ReaderSpeech.segmentAt(parts, 400));
        assertEquals(302, ReaderSpeech.skipTarget(parts, 150, 1));
        assertEquals(-1, ReaderSpeech.skipTarget(parts, 350, 1));
        assertEquals("Just begun: the previous one", 0, ReaderSpeech.skipTarget(parts, 110, -1));
        assertEquals("Well into it: from its start", 102, ReaderSpeech.skipTarget(parts, 250, -1));
        assertEquals(0, ReaderSpeech.skipTarget(parts, 10, -1));
    }
    @Test public void noTextDoesNotQueueUtterances() {
        assertTrue(ReaderSpeech.segments("", 500).isEmpty());
        assertTrue(ReaderSpeech.segments(" \n—\n", 500).isEmpty());
    }
}
