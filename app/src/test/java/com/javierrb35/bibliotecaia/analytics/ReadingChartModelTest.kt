package com.javierrb35.bibliotecaia.analytics

import org.junit.Assert.*
import org.junit.Test

class ReadingChartModelTest {
    @Test fun axisTopIsReadableAndNeverBelowTheData() {
        assertEquals(10_000L, ReadingChartModel.axisMax(0))
        assertEquals(60_000L, ReadingChartModel.axisMax(45_000))
        assertEquals(4 * 60_000L, ReadingChartModel.axisMax(3 * 60_000L))
        assertEquals(3_600_000L, ReadingChartModel.axisMax(31 * 60_000L))
        assertEquals(3_600_000L, ReadingChartModel.axisMax(3_600_000L))
        assertEquals(48 * 3_600_000L, ReadingChartModel.axisMax(25 * 3_600_000L))
        assertEquals(192 * 3_600_000L, ReadingChartModel.axisMax(100 * 3_600_000L))
        assertEquals("0", ReadingChartModel.axisLabel(0))
        assertEquals("30 s", ReadingChartModel.axisLabel(30_000))
        assertEquals("15 min", ReadingChartModel.axisLabel(15 * 60_000L))
        assertEquals("2 h", ReadingChartModel.axisLabel(2 * 3_600_000L))
        assertEquals("1 h 30 min", ReadingChartModel.axisLabel(90 * 60_000L))
    }

    @Test fun changeNeedsPriorEvidence() {
        assertNull(ReadingChartModel.change(500, null))
        assertNull(ReadingChartModel.change(500, 0))
        assertEquals(25, ReadingChartModel.change(500, 400))
        assertEquals(-50, ReadingChartModel.change(200, 400))
        assertEquals(0, ReadingChartModel.change(400, 400))
        assertEquals(9999, ReadingChartModel.change(Long.MAX_VALUE / 4, 1))
        assertNull(ReadingChartModel.changeLabel(null))
        assertEquals("▲ +25 %", ReadingChartModel.changeLabel(25))
        assertEquals("▼ −50 %", ReadingChartModel.changeLabel(-50))
        assertEquals("= sin cambio", ReadingChartModel.changeLabel(0))
    }

    @Test fun missingValuesAreNotZeros() {
        assertNull(ReadingChartModel.average(listOf(null, null)))
        assertEquals(200L, ReadingChartModel.average(listOf(100L, null, 300L)))
        assertEquals(-1, ReadingChartModel.peak(listOf(null, null)))
        assertEquals(2, ReadingChartModel.peak(listOf(100L, null, 300L, 300L)))
        assertEquals(0, ReadingChartModel.peak(listOf(0L, null)))
    }

    @Test fun sharesKeepEntityOrderAndSkipEmptyParts() {
        val order = listOf("VISUAL_ESTIMATED", "LISTENING", "MANUAL")
        val shares = ReadingChartModel.shares(mapOf("MANUAL" to 100L, "VISUAL_ESTIMATED" to 300L,
            "LISTENING" to 0L, "AI" to 900L), order)
        assertEquals(listOf("VISUAL_ESTIMATED", "MANUAL"), shares.map { it.key })
        assertEquals(listOf(75, 25), shares.map { it.percent })
        assertTrue(ReadingChartModel.shares(emptyMap(), order).isEmpty())
    }

    @Test fun recordedBarsStayVisible() {
        assertEquals(1000, ReadingChartModel.fraction(500, 500))
        assertEquals(500, ReadingChartModel.fraction(250, 500))
        assertEquals(10, ReadingChartModel.fraction(1, 1_000_000))
        assertEquals(0, ReadingChartModel.fraction(5, 0))
    }

    @Test fun captionsDropSecondsAndAgreeInNumber() {
        assertEquals("45 s", ReadingChartModel.brief(45_000))
        assertEquals("28 min", ReadingChartModel.brief(28 * 60_000L))
        assertEquals("28 min", ReadingChartModel.brief(28 * 60_000L + 59_000))
        assertEquals("2 h", ReadingChartModel.brief(2 * 3_600_000L + 30_000))
        assertEquals("1 h 5 min", ReadingChartModel.brief(65 * 60_000L))
        assertEquals("1 obra", ReadingChartModel.plural(1, "obra", "obras"))
        assertEquals("0 obras", ReadingChartModel.plural(0, "obra", "obras"))
    }
}
