package com.javierrb35.bibliotecaia.reader.gestures

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** El paso de pantalla corre de un capítulo al siguiente. */
class ColumnLinesTest {
    private val height = 30
    private fun text(top: Int, lines: Int) = ColumnLines.Part(top, lines, { it * height }, { (it + 1) * height },
        { (it / height).coerceIn(0, lines - 1) })
    // 40 lines, a separator 100 px high after 60 px of margin, 50 more lines after 36 px.
    private val pad = 36
    private val separatorTop = pad + 40 * height + 60
    private val secondTop = separatorTop + 100 + 36
    private val lines = ColumnLines(listOf(text(pad, 40), ColumnLines.Part.single(separatorTop, 100), text(secondTop, 50)))

    @Test fun linesAreNumberedOneAfterAnother() {
        assertEquals(91, lines.lineCount)
        assertEquals(pad, lines.origin)
        assertEquals(0, lines.lineTop(0))
        assertEquals(separatorTop - pad, lines.lineTop(40))
        assertEquals(separatorTop - pad + 100, lines.lineBottom(40))
        assertEquals(secondTop - pad, lines.lineTop(41))
        assertEquals(secondTop - pad + 50 * height, lines.lineBottom(90))
    }

    @Test fun theSpaceBetweenTextsBelongsToTheLineAbove() {
        assertEquals(39, lines.lineForVertical(40 * height + 10))
        assertEquals(40, lines.lineForVertical(separatorTop - pad + 110))
        assertEquals(41, lines.lineForVertical(secondTop - pad))
        assertEquals(90, lines.lineForVertical(1_000_000))
    }

    @Test fun pagingForwardSkipsNoLineOfEitherChapter() {
        val viewport = 700
        val max = secondTop + 50 * height + 40 - viewport
        val seen = sortedSetOf<Int>()
        var y = 0
        repeat(20) {
            for (line in 0 until lines.lineCount) {
                if (pad + lines.lineTop(line) >= y && pad + lines.lineBottom(line) <= y + viewport) seen += line
            }
            y = ReaderPaging.next(y, viewport, pad, max, lines.lineCount, lines::lineTop, lines::lineBottom,
                lines::lineForVertical) ?: return@repeat
        }
        assertEquals((0 until lines.lineCount).toList(), seen.toList())
        assertNull(ReaderPaging.next(max, viewport, pad, max, lines.lineCount, lines::lineTop, lines::lineBottom,
            lines::lineForVertical))
    }

    @Test fun pagingBackFromASecondChapterShowsTheEndOfTheFirst() {
        val target = ReaderPaging.previous(secondTop, 700, pad, lines.lineCount, lines::lineTop, lines::lineForVertical)!!
        assertTrue(target in (separatorTop - 700)..(separatorTop - 1))
    }
}
