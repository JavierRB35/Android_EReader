package com.javierrb35.bibliotecaia.analytics

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class ReadingTimeAnalyticsTest {
    @Test fun heartbeatCapsInactivityAndDoesNotBackfillAfterInteraction() {
        val c = ReadingActivityClock(inactivityMs = 25, heartbeatLimitMs = 20)
        c.start(0, 1000)
        assertEquals(1000L to 1010L, c.sample(10, 1010))
        assertEquals(1010L to 1025L, c.sample(30, 1030))
        assertNull(c.sample(40, 1040, interaction = true))
        assertEquals(1040L to 1050L, c.sample(50, 1050))
        assertEquals(1050L to 1060L, c.stop(60, 1060))
        assertNull(c.sample(70, 1070))
    }

    @Test fun toleratedClockSkewCannotCreditPastNextWallBoundary() {
        val c = ReadingActivityClock()
        c.start(0, 1000)
        assertEquals(1000L to 1009L, c.sample(10, 1009))
        assertEquals(1009L to 1019L, c.sample(20, 1019))
        assertNull(c.sample(21, 1019))
        assertEquals(1019L to 1020L, c.stop(22, 1020))
    }

    @Test fun suspendAndClockJumpAreNotCredited() {
        val c = ReadingActivityClock(inactivityMs = 100_000, heartbeatLimitMs = 1000)
        c.start(0, 10_000)
        assertNull(c.sample(3000, 13_000))
        assertNull(c.sample(3500, 1000, interaction = true))
        assertEquals(1000L to 1500L, c.sample(4000, 1500))
        assertNull(c.sample(4500, 100_000))
    }

    @Test fun duplicatesAndOverlappingDevicesAreCountedOnlyOnceAndClipped() {
        val a = ReadingInterval("a", "book", "phone", 100, 300)
        val b = ReadingInterval("b", "book2", "tablet", 200, 400)
        val c = ReadingInterval("c", "book", "phone", 500, 600)
        assertEquals(250L, ReadingTimeAnalytics.totalMs(listOf(a,b,a,c), 150, 450))
        assertEquals(350L, ReadingTimeAnalytics.totalMs(listOf(a,b,a,c), 150, 600))
        assertEquals(0L, ReadingTimeAnalytics.totalMs(emptyList(), 150, 600))
    }

    @Test(expected = IllegalArgumentException::class)
    fun conflictingEventIdsAreRejected() {
        val a = ReadingInterval("a", "book", "phone", 100, 200)
        ReadingTimeAnalytics.totalMs(listOf(a, a.copy(endMs = 300)), 0, 500)
    }

    @Test fun dayBucketsRespectMidnightAndDaylightSaving() {
        val zone = ZoneId.of("Europe/Madrid")
        val d = LocalDate.of(2026, 3, 29)
        val start = d.minusDays(1).atTime(23, 30).atZone(zone).toInstant().toEpochMilli()
        val end = d.plusDays(1).atTime(0, 30).atZone(zone).toInstant().toEpochMilli()
        val a = ReadingInterval("a", "book", "phone", start, end)
        val result = ReadingTimeAnalytics.byDay(listOf(a), start, end, zone)
        assertEquals(1_800_000L, result[d.minusDays(1)])
        assertEquals(23 * 3_600_000L, result[d])
        assertEquals(1_800_000L, result[d.plusDays(1)])
        assertEquals(end-start, result.values.sum())
    }
}
