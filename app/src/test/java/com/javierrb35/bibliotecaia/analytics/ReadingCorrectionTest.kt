package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.*
import org.junit.Assert.*
import org.junit.Test

class ReadingCorrectionTest {
    private val event = ReadingActivityEntity("a", "s", "a".repeat(64), "d", 1000, 2000, "UTC", "VISUAL_ESTIMATED")
    private fun edit(c: ReadingActivityCorrection, rev: Long = 1) =
        ReadingAnalyticsEdit("event:a", "CORRECTION", c.encode(), rev, "device")
    @Test fun excludeAndRestorePreserveOriginalEvidence() {
        val excluded = edit(ReadingActivityCorrection(ReadingActivityCorrection.Action.EXCLUDE))
        val restored = edit(ReadingActivityCorrection(ReadingActivityCorrection.Action.RESTORE), 2)
        assertTrue(EffectiveReadingHistory.overlay(listOf(event), listOf(excluded), 0, 3000).isEmpty())
        assertEquals(listOf(event), EffectiveReadingHistory.overlay(listOf(event),
            listOf(ReadingAnalyticsEdit.newest(excluded, restored)), 0, 3000))
    }
    @Test fun movedEventIsOnlyInEffectiveNewRange() {
        val moved = edit(ReadingActivityCorrection(ReadingActivityCorrection.Action.REPLACE, 5000, 7000, "UTC"))
        assertTrue(EffectiveReadingHistory.overlay(listOf(event), listOf(moved), 0, 3000).isEmpty())
        val row = EffectiveReadingHistory.overlay(listOf(event), listOf(moved), 5000, 7000).single()
        assertEquals(event.id, row.id)
        assertEquals(5000L, row.startMs)
        assertEquals("MANUAL", row.modality)
        assertEquals(1000L, event.startMs)
    }
}
