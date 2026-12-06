package com.javierrb35.bibliotecaia.analytics

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class ReadingPlanningTest {
    private val day = LocalDate.of(2026, 11, 30)
    @Test fun goalAdaptsToRecordedMinutesAndRemainingDays() {
        val goal = ReadingPlanning.Goal(300, day, day.plusDays(4))
        val p = ReadingPlanning.progress(goal, 120 * 60_000L, day.plusDays(2))
        assertEquals(120L, p.recordedMinutes)
        assertEquals(180L, p.remainingMinutes)
        assertEquals(3L, p.daysRemaining)
        assertEquals(60L, p.requiredMinutesPerDay)
        assertNull(ReadingPlanning.progress(goal, 0, day.plusDays(5)).requiredMinutesPerDay)
        assertTrue(ReadingPlanning.progress(goal, 300 * 60_000L, day.plusDays(5)).achieved)
    }
    @Test fun scenarioAndCoverageDoNotInventAReadingPace() {
        assertNull(ReadingPlanning.assumedWeeks(100, 0))
        assertEquals(4L, ReadingPlanning.assumedWeeks(100, 30))
        assertEquals(0L, ReadingPlanning.assumedWeeks(0, 0))
        val prior = day.minusDays(7)
        val weeks = ReadingPlanning.confirmedWeeks(mapOf(prior to 90 * 60_000L),
            setOf(prior, day, day.minusDays(1)), day)
        assertEquals(listOf(ReadingForecast.Week(prior, 90, true)), weeks)
        assertNull(ReadingForecast.estimate(weeks, 100))
        assertTrue(ReadingPlanning.confirmedWeeks(emptyMap(), emptySet(), day).isEmpty())
    }
}
