package com.javierrb35.bibliotecaia.analytics

import org.junit.Assert.assertEquals
import org.junit.Test

class ReadingCatalogueTest {
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private val c = "c".repeat(64)

    @Test fun findsEveryBookNamedByAReadingRecordThatIsNotAlreadyLoaded() {
        val payloads = listOf(
            """{"id":"historical:1","bookHash":"$a","finished":"2020-01-01"}""",
            """{"left":"$b","right":"$c","label":"Contexto"}""",
            """{"note":"sin libro"}""")
        assertEquals(setOf(a, c), ReadingCatalogue.referenced(payloads, setOf(b)))
    }

    @Test fun ignoresTextThatIsNotASha256() {
        val payloads = listOf("""{"bookHash":"${"a".repeat(63)}","other":"${"G".repeat(64)}"}""")
        assertEquals(emptySet<String>(), ReadingCatalogue.referenced(payloads, emptySet()))
    }
}
