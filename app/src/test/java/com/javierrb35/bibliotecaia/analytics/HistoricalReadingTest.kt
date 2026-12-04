package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.*
import org.junit.Assert.*
import org.junit.Test

class HistoricalReadingTest {
    @Test fun unknownDateRemainsUnknownAcrossRevisionAndRoundTrip() {
        val row=HistoricalReading("12345678-1234-1234-1234-123456789abc","a".repeat(64),null,"Leído hace años")
        assertEquals(row,HistoricalReading.decode(row.encode()))
        assertNull(HistoricalReading.decode(row.encode()).date)
        val old=ReadingAnalyticsEdit(row.id,"HISTORICAL",row.encode(),1,"a")
        val deleted=old.copy(revision=2,payload=row.copy(deleted=true).encode())
        assertEquals(deleted,ReadingAnalyticsEdit.newest(old,deleted))
        assertTrue(EffectiveReadingHistory.overlay(emptyList(),listOf(old),0,10000).isEmpty())
    }

    @Test fun recalledDatesOutsideMeasuredHorizonRemainAccessibleWithoutInventingTime() {
        val from = java.time.LocalDate.of(2026, 12, 1)
        val until = from.plusDays(7)
        val unknown = HistoricalReading("12345678-1234-1234-1234-123456789abc", "a".repeat(64), null, "Recuerdo")
        val past = unknown.copy(date = java.time.LocalDate.of(1965, 6, 1))
        assertTrue(unknown.visibleIn(null, from, until))
        assertFalse(past.visibleIn(null, from, until))
        assertTrue(past.visibleIn(null, from, until, allDates = true))
        assertFalse(past.visibleIn(setOf("b".repeat(64)), from, until, allDates = true))
        assertFalse(past.copy(deleted = true).visibleIn(null, from, until, allDates = true))
        assertTrue(past.copy(date = from).visibleIn(null, from, until))
        assertFalse(past.copy(date = until).visibleIn(null, from, until))
        val edit = ReadingAnalyticsEdit(past.id, "HISTORICAL", past.encode(), 1, "a")
        assertTrue(EffectiveReadingHistory.overlay(emptyList(), listOf(edit), 0, 10000).isEmpty())
    }
}
