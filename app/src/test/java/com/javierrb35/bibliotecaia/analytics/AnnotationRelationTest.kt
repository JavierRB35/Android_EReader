package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.*
import org.junit.Assert.*
import org.junit.Test

class AnnotationRelationTest {
    @Test fun canonicalIdentityAndVisibilityAreIndependentOfTrash() {
        val r=AnnotationRelation.between("id-b","id-a","Tema")
        assertEquals(r,AnnotationRelation.between("id-a","id-b","Tema"))
        assertEquals(r,AnnotationRelation.decode(r.encode()))
        assertTrue(r.visible(setOf("id-a","id-b")))
        assertFalse(r.visible(setOf("id-a")))
        assertTrue(r.visible(setOf("id-a","id-b")))
        val old=ReadingAnalyticsEdit(r.id,"ANNOTATION_RELATION",r.encode(),1,"a")
        val deleted=old.copy(payload=r.copy(deleted=true).encode(),revision=2)
        assertEquals(deleted,ReadingAnalyticsEdit.newest(old,deleted))
        assertFalse(AnnotationRelation.decode(deleted.payload).visible(setOf("id-a","id-b")))
        assertThrows(IllegalArgumentException::class.java){AnnotationRelation.between("x","x","Tema")}
    }
}
