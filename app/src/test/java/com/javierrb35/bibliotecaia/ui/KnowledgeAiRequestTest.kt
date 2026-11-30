package com.javierrb35.bibliotecaia.ui

import com.javierrb35.bibliotecaia.data.AnnotationEntity
import org.junit.Assert.*
import org.junit.Test

class KnowledgeAiRequestTest {
    private fun note(id: String, body: String = "Mi reflexión") =
        AnnotationEntity(id, "book", null, "Cita original", body, "NOTE", 0, 1, 1)

    @Test fun includesOnlyExplicitSelectionAndSeparatesEvidence() {
        val selected = note("chosen")
        val request = KnowledgeAiRequest.build(listOf(selected), mapOf("book" to "Obra", "other" to "Privado"),
            mapOf("book" to "Autor"), KnowledgeAiRequest.Action.EXPLAIN)
        assertEquals(1, request.fragments.size)
        assertTrue(request.fragments.single().contains("Texto original: Cita original"))
        assertTrue(request.fragments.single().contains("Reflexión personal: Mi reflexión"))
        assertFalse(request.fragments.single().contains("Privado"))
        assertFalse(request.fragments.single().contains("chosen"))
    }

    @Test fun rejectsDeletedDuplicateOversizedAndUnselectedRelationRequests() {
        fun rejected(notes: List<AnnotationEntity>, action: KnowledgeAiRequest.Action = KnowledgeAiRequest.Action.EXPLAIN) {
            try {
                KnowledgeAiRequest.build(notes, emptyMap(), emptyMap(), action)
                fail("Expected request to be rejected")
            } catch (_: IllegalArgumentException) {}
        }
        rejected(emptyList())
        rejected(listOf(note("a").copy(deletedAt = 2)))
        rejected(listOf(note("a"), note("a")))
        rejected(listOf(note("a", "x".repeat(24001))))
        rejected((1..13).map { note(it.toString()) })
        rejected(listOf(note("a")), KnowledgeAiRequest.Action.RELATIONS)
        assertEquals(2, KnowledgeAiRequest.build(listOf(note("a"), note("b")), emptyMap(),
            emptyMap(), KnowledgeAiRequest.Action.RELATIONS).fragments.size)
    }
}
