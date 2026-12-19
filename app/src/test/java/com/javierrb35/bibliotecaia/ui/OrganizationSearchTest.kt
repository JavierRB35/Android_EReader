package com.javierrb35.bibliotecaia.ui

import org.junit.Assert.*
import org.junit.Test

class OrganizationSearchTest {
    @Test fun spanishAlphabeticalOrderWithAccentsAndEnye() {
        val names = listOf("Zoología", "Ñandú", "narrativa", "Árbol", "aventura", "Épica", "Ocio")
        assertEquals(listOf("Árbol", "aventura", "Épica", "narrativa", "Ñandú", "Ocio", "Zoología"),
            OrganizationSearch(names) { it }.matching())
    }

    @Test fun searchIgnoresCaseAccentsAndOuterSpacesWithoutChangingNames() {
        val names = listOf("Novela histórica", "HISTÓRICA", "Ficción", "Novela negra")
        val index = OrganizationSearch(names) { it }
        assertEquals(listOf("HISTÓRICA", "Novela histórica"), index.matching("  HISTORICA "))
        assertTrue(index.matching("inexistente").isEmpty())
        assertEquals(index.matching(), index.matching("   "))
    }

    @Test fun largeListsSearchAllNamesAndRetainAlphabeticalOrder() {
        val names = (9999 downTo 0).map { "Etiqueta " + it.toString().padStart(4, '0') }
        val index = OrganizationSearch(names) { it }
        assertEquals(10000, index.matching().size)
        assertEquals(listOf("Etiqueta 9990", "Etiqueta 9991", "Etiqueta 9992", "Etiqueta 9993",
            "Etiqueta 9994", "Etiqueta 9995", "Etiqueta 9996", "Etiqueta 9997",
            "Etiqueta 9998", "Etiqueta 9999"), index.matching("Etiqueta 999"))
    }

    @Test fun hiddenSelectionsSurviveAndDuplicateNamesKeepTheirIdentities() {
        val options = listOf("one" to "Igual", "two" to "Igual", "three" to "Otro")
        val index = OrganizationSearch(options) { it.second }
        val selected = OrganizationSelection(setOf("one", "three"))
        assertEquals(listOf("one", "two"), index.matching("igual").map { it.first })
        selected.set("two", true)
        selected.set("one", false)
        assertEquals(setOf("two", "three"), selected.ids())
        assertTrue(index.matching("inexistente").isEmpty())
        assertEquals(setOf("two", "three"), selected.ids())
    }
}
