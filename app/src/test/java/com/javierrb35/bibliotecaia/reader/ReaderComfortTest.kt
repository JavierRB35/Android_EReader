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

    @Test fun oledSoftensTheBookButNotItsControls() {
        assertEquals(0xffb9b1a2.toInt(), ReaderPalette.OLED.page)
        assertEquals(0xffddd4c2.toInt(), ReaderPalette.OLED.foreground)
        (ReaderPalette.values().toList() - ReaderPalette.OLED).forEach { assertEquals(it.foreground, it.page) }
    }

    @Test fun everyThemeKeepsTheBookReadable() {
        ReaderPalette.values().forEach {
            val ratio = contrast(it.background, it.page)
            assertTrue("${it.name}: $ratio", ratio >= 7.0)
        }
    }

    /** WCAG 2.2 contrast ratio. */
    private fun contrast(a: Int, b: Int): Double {
        fun luminance(color: Int): Double {
            fun channel(shift: Int): Double {
                val value = (color shr shift and 0xff) / 255.0
                return if (value <= .04045) value / 12.92 else Math.pow((value + .055) / 1.055, 2.4)
            }
            return .2126 * channel(16) + .7152 * channel(8) + .0722 * channel(0)
        }
        val (dark, light) = listOf(luminance(a), luminance(b)).sorted()
        return (light + .05) / (dark + .05)
    }
}
