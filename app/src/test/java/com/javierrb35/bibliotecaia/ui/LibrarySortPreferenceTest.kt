package com.javierrb35.bibliotecaia.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LibrarySortPreferenceTest {
    @Test fun keepsEveryKnownOrder() {
        for (key in LibrarySearch.SORT_LABELS.keys) assertEquals(key, LibrarySortPreference.valid(key))
    }

    @Test fun incorporationOrderIsOffered() {
        assertEquals("Incorporación", LibrarySearch.SORT_LABELS["added"])
    }

    @Test fun unknownOrMissingFallsBackToRelevance() {
        assertEquals("relevance", LibrarySortPreference.valid(null))
        assertEquals("relevance", LibrarySortPreference.valid(""))
        assertEquals("relevance", LibrarySortPreference.valid("orden-antiguo"))
    }

    @Test fun orderAloneDoesNotHideBooks() {
        assertEquals(false, LibrarySearch.Filters(sort = "added").narrows)
        assertEquals(true, LibrarySearch.Filters(sort = "added", format = "EPUB").narrows)
        assertEquals(1, LibrarySearch.Filters(sort = "added").count)
    }
}
