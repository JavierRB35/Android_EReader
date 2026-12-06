package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.*
import org.junit.Assert.*
import org.junit.Test

class ReadingBookRelationTest {
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    @Test fun stableIdentityAndDeleteConvergeWithoutDeletingWorks() {
        val relation = ReadingBookRelation.between(b, a, "Tema común")
        assertEquals(relation, ReadingBookRelation.between(a, b, "Tema común"))
        assertEquals(relation, ReadingBookRelation.decode(relation.encode()))
        val old = ReadingAnalyticsEdit(relation.id, "BOOK_RELATION", relation.encode(), 1, "a")
        val deleted = old.copy(payload = relation.copy(deleted = true).encode(), revision = 2)
        assertEquals(deleted, ReadingAnalyticsEdit.newest(old, deleted))
        assertTrue(ReadingBookRelation.decode(deleted.payload).deleted)
        assertThrows(IllegalArgumentException::class.java) { ReadingBookRelation.between(a,a,"x") }
        assertThrows(IllegalArgumentException::class.java) { ReadingBookRelation.between(a,b," ") }
    }
}
