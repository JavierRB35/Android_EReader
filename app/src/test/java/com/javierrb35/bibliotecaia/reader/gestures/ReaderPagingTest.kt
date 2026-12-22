package com.javierrb35.bibliotecaia.reader.gestures

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Paso de página por pantallas (decisión del propietario, 22/12/2026). */
class ReaderPagingTest {
    // 100 lines of 30 px under a 24 px top padding, in a 1000 px viewport.
    private val line = 30
    private val lines = 100
    private val pad = 24
    private val viewport = 1000
    private val maxScroll = pad + lines * line + 40 - viewport
    private fun top(i: Int) = i * line
    private fun bottom(i: Int) = (i + 1) * line
    private fun at(y: Int) = (y / line).coerceIn(0, lines - 1)
    private fun next(y: Int) = ReaderPaging.next(y, viewport, pad, maxScroll, lines, ::top, ::bottom, ::at)
    private fun previous(y: Int) = ReaderPaging.previous(y, viewport, pad, lines, ::top, ::at)

    @Test fun nextScreenStartsAtTheFirstLineThatWasCut() {
        // From the top, 976 px of text are visible: lines 0..31 complete, line 32 cut.
        assertEquals(top(32) + pad, next(0))
    }

    @Test fun aLineEndingExactlyAtTheBottomIsNotRepeated() {
        // Visible text ends at 44 + 1000 - 24 = 1020, exactly the bottom of line 33.
        assertEquals(top(34) + pad, next(pad + 20))
    }

    @Test fun everyLineIsShownWhenPagingForwardToTheEnd() {
        var y = 0
        var turns = 0
        while (true) {
            val target = next(y) ?: break
            val firstNew = at(target - pad)
            val lastSeen = at(y + viewport - pad - 1)
            assertTrue("Line skipped between $lastSeen and $firstNew", firstNew <= lastSeen + 1)
            assertTrue("Paging must advance", target > y)
            y = target
            turns++
            assertTrue("Paging must end", turns < 50)
        }
        assertEquals(maxScroll, y)
        assertNull(next(maxScroll))
    }

    @Test fun previousScreenEndsWhereTheCurrentOneStarts() {
        val y = top(60) + pad
        val target = previous(y)!!
        assertTrue(target < y)
        // The old first line must not be visible any more, and no line in between is skipped.
        assertTrue("Too little overlap control", target + viewport - pad <= top(60) + line)
        assertTrue("Must start on a line boundary", top(at(target - pad)) + pad == target)
    }

    @Test fun previousReachesTheStartAndThenReportsTheEdge() {
        assertEquals(0, previous(500))
        assertNull(previous(0))
    }

    @Test fun aChapterOpenedBelowItsTopPaddingIsAlreadyAtTheStart() {
        // Chapters open with the first line at the top (scroll = padding): one gesture back
        // must leave the chapter, not spend itself uncovering the empty padding.
        assertNull(previous(pad))
        assertNull(previous(pad - 1))
    }

    @Test fun theEndIsReachedOnceTheLastLineIsCompletelyVisible() {
        // The last line ends at 3000; from 2030 the text is visible down to 3006, and only
        // the bottom padding is left: nothing more to read in this chapter.
        assertTrue(2030 < maxScroll)
        assertNull(next(2030))
    }

    @Test fun nothingToTurnWithoutLayout() {
        assertNull(ReaderPaging.next(0, 0, pad, maxScroll, lines, ::top, ::bottom, ::at))
        assertNull(ReaderPaging.previous(10, viewport, pad, 0, ::top, ::at))
    }
}
