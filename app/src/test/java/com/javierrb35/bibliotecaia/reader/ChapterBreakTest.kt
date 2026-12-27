package com.javierrb35.bibliotecaia.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** El separador anuncia capítulos, no los archivos en que esté partido el libro. */
class ChapterBreakTest {
    @Test fun theContentsNameTheChapter() =
        assertEquals("II. El regreso", ChapterBreak.title(listOf(0 to " II.  El\nregreso "), true, 0 to "2", 5))

    @Test fun aHeadingNamesItWhenTheContentsDoNot() =
        assertEquals("Epílogo", ChapterBreak.title(emptyList(), true, 3 to "Epílogo", 5))

    @Test fun aFileThatGoesOnWithTheChapterIsNotAnnounced() {
        assertNull(ChapterBreak.title(emptyList(), true, null, 5))
        assertNull("A title in the middle of the file", ChapterBreak.title(listOf(9_000 to "III"), true, 9_000 to "III", 5))
    }

    @Test fun aBookWithoutContentsCountsItsParts() =
        assertEquals("Parte 6", ChapterBreak.title(emptyList(), false, null, 5))
}
