package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.*
import org.junit.Assert.*
import org.junit.Test

class ReadingDimensionsTest {
    private fun doc(id: String, category: String, tag: String, favorite: Boolean) = CatalogSearchDocument(
        BookEntity(id, "Libro " + id, "Autor", BookFormat.EPUB, "book.epub", "", id.repeat(64), 1, 1, favorite = favorite),
        category, tag, "Colección", "id", null)
    @Test fun dimensionsIntersectAndNoMatchIsNotAll() {
        val docs = listOf(doc("a","Historia","Tema",true),doc("b","Historia","Otro",true),doc("c","Arte","Tema",false))
        val filter = ReadingDimensions(author="Autor", category="Historia",tag="Tema",collection="Colección",
            status="PENDING",format="EPUB",favorite=true)
        assertEquals(setOf("a".repeat(64)), filter.hashes(docs,null))
        assertEquals(emptySet<String>(),filter.hashes(docs,"b".repeat(64)))
        assertNull(ReadingDimensions().hashes(docs,null))
        assertEquals(filter, ReadingDimensions.decode(filter.encode()))
        assertEquals(ReadingDimensions(), ReadingDimensions.decode(""))
    }
}
