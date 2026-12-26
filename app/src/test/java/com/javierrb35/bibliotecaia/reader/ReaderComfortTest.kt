package com.javierrb35.bibliotecaia.reader

import org.junit.Assert.*
import org.junit.Test

class ReaderComfortTest {
    @Test fun severalJumpsKeepTheReadingPoint() {
        val point = ReturnPoint<Int>()
        assertFalse(point.pending)
        point.jumped(120)
        point.jumped(900)
        assertEquals(120, point.take())
        assertFalse(point.pending)
        assertNull(point.take())
    }

    @Test fun readingOnFromTheNewPlaceForgetsTheOldOne() {
        val point = ReturnPoint<Int>()
        point.jumped(120)
        repeat(5) { assertFalse(point.turned()) }
        assertTrue(point.turned())
        assertFalse(point.pending)
        point.jumped(300)
        assertEquals(300, point.take())
    }

    @Test fun aJumpWithNowhereToReturnOffersNothing() {
        val point = ReturnPoint<Int>()
        point.jumped(null)
        assertFalse(point.pending)
    }

    @Test fun timeLeftIsRoundedAndNeverNegative() {
        assertEquals("menos de 1 min", ReadingTimeLeft.label(-5))
        assertEquals("menos de 1 min", ReadingTimeLeft.label(300))
        assertEquals("aprox. 1 min", ReadingTimeLeft.label(1_380))
        assertEquals("aprox. 10 min", ReadingTimeLeft.label(13_800))
        assertEquals("aprox. 1 h", ReadingTimeLeft.label(60 * 1_380))
        assertEquals("aprox. 1 h 5 min", ReadingTimeLeft.label(65 * 1_380))
    }

    @Test fun linesStopGrowingOnWideScreens() {
        assertEquals(14, ReaderLook.sideMargin(0, 360))
        assertEquals(24, ReaderLook.sideMargin(1, 411))
        assertEquals(80, ReaderLook.sideMargin(1, 800))
        assertEquals(320, ReaderLook.sideMargin(2, 1280))
    }
}
