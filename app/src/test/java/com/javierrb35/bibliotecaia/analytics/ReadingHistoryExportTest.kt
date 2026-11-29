package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.ReadingActivityEntity
import java.io.StringWriter
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReadingHistoryExportTest {
    private val row = ReadingActivityEntity("=1+1", "session", "a".repeat(64),
        "device", 1000, 2000, "Europe/Madrid", "VISUAL_ESTIMATED")

    @Test fun csvProtectsFormulaAndDeduplicates() {
        val out = StringWriter()
        ReadingHistoryExport.csv(listOf(row, row), out)
        assertTrue(out.toString().contains("\"'=1+1\""))
        assertEquals(2, out.toString().trimEnd().lines().size)
    }

    @Test fun jsonPreservesIdentityAndNumericTimes() {
        val out = StringWriter()
        ReadingHistoryExport.json(listOf(row), out)
        val root = JSONObject(out.toString())
        assertEquals("observed_events_only", root.getString("coverage"))
        val event = root.getJSONArray("events").getJSONObject(0)
        assertEquals(row.id, event.getString("id"))
        assertEquals(1000L, event.getLong("start_utc_ms"))
    }

    @Test fun conflictFailsBeforeWriting() {
        val out = StringWriter()
        assertThrows(IllegalArgumentException::class.java) {
            ReadingHistoryExport.csv(listOf(row, row.copy(endMs = 3000)), out)
        }
        assertEquals("", out.toString())
    }
}
