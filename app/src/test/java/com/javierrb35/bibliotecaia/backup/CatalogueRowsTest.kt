package com.javierrb35.bibliotecaia.backup

import com.javierrb35.bibliotecaia.backup.CataloguePages.Section
import com.javierrb35.bibliotecaia.data.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CatalogueRowsTest {
    @Test fun existingBookCodecRetainsAllSharedFieldsAndOmitsPrivatePath() {
        val book = BookEntity("id", "Título", "Autora", BookFormat.PDF, "histórico.pdf", "/private/book.pdf",
            "a".repeat(64), 100, 1, 2, ReadingStatus.ABANDONED, true, 0.75f, 3, 1900, 2020, true)
        val row = CatalogueRows.row(Section.BOOKS, BackupCodec.bookJson(book))
        val decoded = CatalogueRows.decode(Section.BOOKS, listOf(row)).books.single()
        assertEquals(book.copy(localPath = ""), decoded)
        assertFalse(row.value.has("localPath"))
        assertFalse(row.value.has("local_path"))
    }

    @Test fun unicodeAndPrefixTuplesKeepSqliteBinaryOrderWithoutCollisions() {
        val keys = listOf(listOf("", ""), listOf("a", ""), listOf("a", "b"),
            listOf("a", "bc"), listOf("aa", ""), listOf("ab", "c"), listOf("\uE000", ""), listOf("📚", ""))
        val encoded = keys.map(CatalogueRows::key)
        assertEquals(encoded, encoded.sorted())
        assertEquals(keys.size, encoded.toSet().size)
        assertTrue(encoded.all { it.isNotEmpty() })
    }

    @Test fun pageKeyCannotDisagreeWithItsEntityIdentity() {
        val row = CatalogueRows.row(Section.TAGS, BackupCodec.tagJson(TagEntity("tag-id", "Etiqueta")))
        assertThrows(IllegalArgumentException::class.java) {
            CatalogueRows.decode(Section.TAGS, listOf(row.copy(key = CatalogueRows.key(listOf("other-id")))))
        }
        assertEquals("tag-id", CatalogueRows.decode(Section.TAGS, listOf(row)).tags.single().id)
        val historical = CatalogueRows.row(Section.CATEGORIES, BackupCodec.categoryJson(CategoryEntity("", "Vacía histórica")))
        assertEquals("", CatalogueRows.decode(Section.CATEGORIES, listOf(historical)).categories.single().id)
    }

    @Test fun deletedNotesVersionsAndBookTombstonesAreTransportedIntact() {
        val note = AnnotationEntity("note", null, null, "Cita", "Nota íntegra 📚", "NOTE", 7, 8, 9, 10)
        val version = AnnotationVersionEntity("version", "note", "Anterior", 11, 12)
        val deletion = DeletedBookEntity("d".repeat(64), 13)
        assertEquals(note, CatalogueRows.decode(Section.ANNOTATIONS,
            listOf(CatalogueRows.row(Section.ANNOTATIONS, BackupCodec.annotationJson(note)))).annotations.single())
        assertEquals(version, CatalogueRows.decode(Section.VERSIONS,
            listOf(CatalogueRows.row(Section.VERSIONS, BackupCodec.versionJson(version)))).versions.single())
        assertEquals(deletion, CatalogueRows.decode(Section.DELETED_BOOKS,
            listOf(CatalogueRows.row(Section.DELETED_BOOKS, BackupCodec.deletedBookJson(deletion)))).deletedBooks.single())
    }

    @Test fun receiptCannotMasqueradeAsEntityMetadata() {
        assertThrows(IllegalArgumentException::class.java) {
            CatalogueRows.row(Section.ORIGINALS, JSONObject().put("hash", "a".repeat(64)))
        }
    }
}
