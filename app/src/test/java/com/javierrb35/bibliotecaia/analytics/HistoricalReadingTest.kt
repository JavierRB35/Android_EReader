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
}
