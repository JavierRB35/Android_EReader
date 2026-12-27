package com.javierrb35.bibliotecaia.reader.mobi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Los capítulos de un MOBI, uno tras otro, sin perder ni una letra. */
class MobiBlocksTest {
    private val body = "Una frase cualquiera del libro.\n".repeat(200)
    private val text = "Portada\n\nCapítulo 1\n$body\n\nCapítulo 2\n$body"
    private val breaks = listOf(text.indexOf("\nCapítulo 1"), text.indexOf("\nCapítulo 2"))
    private val chapters = MobiBlocks.chapters(text, breaks)

    @Test fun aBreakFollowedByATitleOpensAChapter() {
        assertEquals(listOf("Capítulo 1", "Capítulo 2"), chapters.map { it.title })
        assertEquals(text.indexOf("Capítulo 2"), chapters[1].start)
    }

    @Test fun aBreakBeforeRunningTextIsNotAChapter() {
        val long = "Primera línea\n" + "palabra ".repeat(40) + "\nfin"
        assertTrue(MobiBlocks.chapters(long, listOf(long.indexOf("palabra"))).isEmpty())
    }

    @Test fun onlyBlankSpaceIsLeftOutOfTheBlocks() {
        val blocks = MobiBlocks.split(text, chapters, 1000)
        var at = 0
        for (block in blocks) {
            assertTrue("Hidden text", text.substring(at, block.start).isBlank())
            assertTrue(block.end > block.start && block.end - block.start <= 1500)
            at = block.end
        }
        assertEquals(text.length, at)
        assertEquals(listOf("Capítulo 1", "Capítulo 2"), blocks.mapNotNull { it.title })
    }

    @Test fun everyPositionBelongsToABlock() {
        val blocks = MobiBlocks.split(text, chapters, 1000)
        for (offset in text.indices) {
            val block = blocks[MobiBlocks.indexOf(blocks, offset)]
            assertTrue(offset >= block.start && (offset < block.end || text[offset].isWhitespace()))
        }
    }

    @Test fun aBookWithoutBreaksIsStillCutAtLineEnds() {
        val blocks = MobiBlocks.split(body, emptyList(), 1000)
        assertTrue(blocks.size > 3)
        assertTrue(blocks.all { it.title == null && body.substring(it.start, it.end).endsWith("libro.") || it === blocks.last() })
    }

    @Test fun aPairOfUtf16UnitsIsNeverSplit() {
        val emoji = "😀".repeat(3000)
        assertTrue(MobiBlocks.split(emoji, emptyList(), 1001).none { emoji[it.start].isLowSurrogate() })
    }
}
