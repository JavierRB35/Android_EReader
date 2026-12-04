package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.reader.epub.ReadiumReadingViewport
import org.junit.Assert.*
import org.junit.Test

class ReadiumReadingViewportTest {
    @Test fun acceptsOnlyBoundedNumericObservationsAndSeparatesNativeOffsets() {
        val value = ReadiumReadingViewport.decode("""{"start":10,"end":900,"units":180}""", "chapter.xhtml")
        assertEquals(ReadingViewport("readium:chapter.xhtml", 10, 900, 180), value)
        val quoted = org.json.JSONObject.quote("""{"start":10,"end":900,"units":180}""")
        assertEquals(value, ReadiumReadingViewport.decode(quoted, "chapter.xhtml"))
        for (payload in listOf("null", "{}", """{"start":-1,"end":900,"units":180}""",
            """{"start":10,"end":10,"units":180}""", """{"start":10,"end":900,"units":20000}""",
            """{"start":10,"end":4000001,"units":180}""", "x".repeat(513))) {
            assertNull(ReadiumReadingViewport.decode(payload, "chapter.xhtml"))
        }
    }
}
