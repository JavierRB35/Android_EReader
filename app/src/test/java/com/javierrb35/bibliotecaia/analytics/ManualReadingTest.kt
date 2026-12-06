package com.javierrb35.bibliotecaia.analytics

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.Instant

class ManualReadingTest {
    private val zone = ZoneId.of("Europe/Madrid")
    private val now = Instant.parse("2026-11-30T12:00:00Z").toEpochMilli()
    private fun event(date: String, minutes: Long = 30, id: String = "id") =
        ManualReading.event(id, "a".repeat(64), "device", LocalDateTime.parse(date), minutes, zone, now)
    @Test fun knownManualSessionPreservesTimeAndNeverAddsDuplicate() {
        val row = event("2026-11-29T12:00")
        assertEquals("MANUAL", row.modality)
        assertEquals(30 * 60_000L, row.endMs - row.startMs)
        assertTrue(ManualReading.isDuplicate(event("2026-11-29T12:00", id = "other"), listOf(row)))
        assertFalse(ManualReading.isDuplicate(event("2026-11-29T12:01"), listOf(row)))
    }
    @Test fun rejectsAmbiguousOrNonexistentLocalTimeAndFutureActivity() {
        for (date in listOf("2026-10-25T02:30", "2026-03-29T02:30", "2026-12-01T09:00")) {
            assertThrows(IllegalArgumentException::class.java) { event(date) }
        }
        assertThrows(IllegalArgumentException::class.java) { event("2026-11-29T12:00", 0) }
    }
}
