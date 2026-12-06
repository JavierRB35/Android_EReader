package com.javierrb35.bibliotecaia.analytics

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class ReadingForecastTest {
    private fun weeks(vararg minutes: Long) = minutes.mapIndexed { i, m ->
        ReadingForecast.Week(LocalDate.of(2026, 1, 5).plusWeeks(i.toLong()), m, true)
    }
    @Test fun insufficientCoverageAndZeroPaceAreExplicit() {
        assertNull(ReadingForecast.estimate(weeks(10,20,30), 100))
        assertNull(ReadingForecast.estimate(weeks(10,20,30,40).map { it.copy(coverageConfirmed = false) }, 100))
        val zero = requireNotNull(ReadingForecast.estimate(weeks(0,0,0,0), 100))
        assertNull(zero.central.weeksToGoal)
        assertEquals(0L, ReadingForecast.estimate(weeks(0,0,0,0), 0)?.central?.weeksToGoal)
    }
    @Test fun scenariosAndRollingOrigin() {
        val rows = weeks(60,60,60,60,120)
        val estimate = requireNotNull(ReadingForecast.estimate(rows, 121))
        assertEquals(60L, estimate.central.weeklyMinutes)
        assertEquals(3L, estimate.central.weeksToGoal)
        val validation = requireNotNull(ReadingForecast.backtest(rows))
        assertEquals(1, validation.predictions)
        assertEquals(60.0, validation.meanAbsoluteErrorMinutes, 0.0)
    }
    @Test fun overlappingWeeksRejected() {
        val row = weeks(60).single()
        assertThrows(IllegalArgumentException::class.java) {
            ReadingForecast.estimate(listOf(row,row), 100)
        }
    }
}
