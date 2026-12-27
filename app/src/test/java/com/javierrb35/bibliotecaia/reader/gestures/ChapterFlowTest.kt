package com.javierrb35.bibliotecaia.reader.gestures

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** «Diseño original» de corrido: las páginas de los capítulos se recorren como una sola. */
class ChapterFlowTest {
    private class Book(private val lengths: List<Int>, private val gaps: List<Int>) : ChapterFlow.Pages {
        override val height = 1000
        var loaded = lengths.indices
        val at = IntArray(lengths.size)
        override fun ready(index: Int) = index in loaded
        override fun offset(index: Int) = at[index]
        override fun end(index: Int) = (lengths[index] - height).coerceAtLeast(0)
        override fun scroll(index: Int, to: Int) { at[index] = to }
        override fun gap(index: Int) = gaps[index]
        val flow = ChapterFlow(this)
        /** Where the top of the screen is, measured from the beginning of the book. */
        fun position() = (0 until flow.top).sumOf { end(it) + height + gaps[it] } + at[flow.top] + flow.shift
        val length = lengths.indices.sumOf { end(it) + height + gaps[it] }
    }

    private fun book() = Book(listOf(3000, 1000, 5000, 1200), listOf(150, 0, 90, 0))

    @Test fun movesInsideAChapterWithoutTouchingTheNext() {
        val book = book()
        assertEquals(700, book.flow.scrollBy(700))
        assertEquals(700, book.at[0])
        assertEquals(0, book.flow.shift)
    }

    @Test fun theNextChapterEntersFromBelowWhenTheTextEnds() {
        val book = book()
        book.at[1] = 40
        book.flow.scrollBy(2300)
        assertEquals(0, book.flow.top)
        assertEquals(2000, book.at[0])
        assertEquals(300, book.flow.shift)
        assertEquals("Enters by its beginning", 0, book.at[1])
    }

    @Test fun everyPixelIsShownOnceInBothDirections() {
        val book = book()
        var expected = 0
        while (true) {
            val done = book.flow.scrollBy(37)
            expected += done
            assertEquals(expected, book.position())
            if (done < 37) break
        }
        assertEquals(book.length - book.height, expected)
        while (true) {
            val done = book.flow.scrollBy(-53)
            expected += done
            assertEquals(expected, book.position())
            if (done > -53) break
        }
        assertEquals(0, expected)
        assertEquals(0, book.flow.top)
    }

    @Test fun oneLongMovementCrossesSeveralChapters() {
        val book = book()
        assertEquals(8000, book.flow.scrollBy(8000))
        assertEquals(8000, book.position())
        assertEquals(-8000, book.flow.scrollBy(-8000))
        assertEquals(0, book.position())
    }

    @Test fun goingBackEntersTheChapterByItsEnd() {
        val book = book()
        book.flow.reset(2)
        assertEquals(-10, book.flow.scrollBy(-10))
        assertEquals(1, book.flow.top)
        assertEquals("Its last lines are about to come in", 990, book.flow.shift)
        book.flow.reset(1)
        book.flow.scrollBy(-10)
        assertEquals(0, book.flow.top)
        assertEquals(2000, book.at[0])
    }

    @Test fun waitsForAChapterThatIsNotLoaded() {
        val book = book()
        book.loaded = 0..0
        assertEquals(2000, book.flow.scrollBy(2500))
        assertEquals(0, book.flow.shift)
        book.loaded = 0..1
        assertEquals(500, book.flow.scrollBy(500))
        assertEquals(500, book.flow.shift)
    }

    @Test fun thePageBelowReturnsToItsBeginningBeforeLeaving() {
        val book = book()
        book.flow.scrollBy(2300)
        // A selection has moved the page below on its own.
        book.at[1] = 20
        book.flow.scrollBy(-50)
        assertEquals(0, book.at[1])
        assertEquals(270, book.flow.shift)
    }

    @Test fun stopsAtBothEndsOfTheBook() {
        val book = book()
        assertEquals(0, book.flow.scrollBy(-10))
        book.flow.scrollBy(1_000_000)
        assertTrue(book.flow.top == 3 && book.flow.shift == 0)
        assertEquals(0, book.flow.scrollBy(10))
    }
}
