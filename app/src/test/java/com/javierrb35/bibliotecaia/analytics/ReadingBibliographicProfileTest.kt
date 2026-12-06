package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.*
import org.junit.Assert.*
import org.junit.Test

class ReadingBibliographicProfileTest {
    private val profile = ReadingBibliographicProfile("a".repeat(64), "Español", "Siglo XIX")
    @Test fun revisionAndTombstoneKeepContentIdentityAcrossPeers() {
        assertEquals(profile, ReadingBibliographicProfile.decode(profile.encode()))
        val old = ReadingAnalyticsEdit(profile.id, "BOOK_PROFILE", profile.encode(), 1, "A")
        val deleted = old.copy(payload = profile.copy(deleted = true).encode(), revision = 2, writer = "B")
        old.validate(); deleted.validate()
        assertEquals(deleted, ReadingAnalyticsEdit.newest(old, deleted))
        assertEquals(deleted, ReadingAnalyticsEdit.newest(deleted, old))
        assertEquals(profile.id, ReadingBibliographicProfile.decode(deleted.payload).id)
    }

    @Test fun unknownMetadataIsNotInferredAndFiltersRoundTripWithLegacySettings() {
        val book = BookEntity("a", "Una obra francesa", "Autor", BookFormat.EPUB, "x.epub", "",
            profile.bookHash, 1, 1)
        val unknown = CatalogSearchDocument(book, null, null, null, null, null)
        assertNull(ReadingBibliographicProfile.from(unknown))
        val named = unknown.copy(readingProfile = profile.encode())
        val filter = ReadingDimensions(language = "Español", era = "Siglo XIX")
        assertFalse(filter.matches(unknown))
        assertTrue(filter.matches(named))
        assertFalse(filter.matches(named.copy(readingProfile = profile.copy(deleted = true).encode())))
        assertEquals(filter, ReadingDimensions.decode(filter.encode()))
        assertEquals(ReadingDimensions(), ReadingDimensions.decode("{}"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun mismatchedSharedIdentityIsRejected() {
        ReadingAnalyticsEdit("book-profile:" + "b".repeat(64), "BOOK_PROFILE", profile.encode(), 1, "A").validate()
    }

    @Test(expected = IllegalArgumentException::class)
    fun controlCharactersCannotCreateFalseDimensions() {
        profile.copy(language = "Español\nInglés")
    }
}
