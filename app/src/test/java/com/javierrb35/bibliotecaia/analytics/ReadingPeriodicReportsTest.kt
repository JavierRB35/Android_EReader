package com.javierrb35.bibliotecaia.analytics

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class ReadingPeriodicReportsTest {
    @Test fun weeklyUsesOnlyLastClosedMondayToMonday() {
        val monday = LocalDate.of(2026,11,30)
        val expected = ReadingDashboardFacts.Window(monday.minusWeeks(1), monday)
        assertEquals(expected, ReadingPeriodicReports.completedWindow(ReadingPeriodicReports.Cadence.WEEKLY, monday))
        assertEquals(expected, ReadingPeriodicReports.completedWindow(ReadingPeriodicReports.Cadence.WEEKLY, monday.plusDays(6)))
    }
    @Test fun monthlyRespectsLeapMonthAndYearBoundary() {
        val march = LocalDate.of(2024,3,1)
        assertEquals(ReadingDashboardFacts.Window(LocalDate.of(2024,2,1),march),
            ReadingPeriodicReports.completedWindow(ReadingPeriodicReports.Cadence.MONTHLY,march.plusDays(15)))
        assertEquals(ReadingDashboardFacts.Window(LocalDate.of(2025,12,1), LocalDate.of(2026,1,1)),
            ReadingPeriodicReports.completedWindow(ReadingPeriodicReports.Cadence.MONTHLY,LocalDate.of(2026,1,4)))
    }
}
