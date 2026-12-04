package com.javierrb35.bibliotecaia.analytics

import org.junit.Assert.*
import org.junit.Test

class ReadingAdvanceTrackerTest {
    private val a = ReadingViewport("chapter", 0, 100, 40)
    private val b = ReadingViewport("chapter", 80, 180, 40)
    @Test fun recordsOnlyNearbyForwardMovementWithContinuousCredit() {
        val tracker = ReadingAdvanceTracker()
        tracker.reset(a)
        assertNull(tracker.observe(a, 10_000, 10_000, false))
        val evidence = requireNotNull(tracker.observe(b, 5_000, 5_000, true))
        assertEquals(0, evidence.from)
        assertEquals(80, evidence.until)
        assertEquals(64, evidence.sectionKey.length)
        assertNull(tracker.observe(a, 10_000, 10_000, true))
        assertEquals(evidence, tracker.observe(b, 10_000, 10_000, true))
    }

    @Test fun jumpReflowPauseAndMissingContentDoNotCreateAdvance() {
        val rejected = listOf(
            ReadingViewport("different", 80, 180, 40),
            ReadingViewport("chapter", 500, 600, 40),
            ReadingViewport("chapter", 10, 110, 40),
            ReadingViewport("chapter", 80, 500, 40)
        )
        for (next in rejected) {
            val t = ReadingAdvanceTracker()
            t.reset(a)
            assertNull(t.observe(next, 10_000, 10_000, true))
        }
        val t = ReadingAdvanceTracker()
        t.reset(a)
        assertNull(t.observe(b, 10_000, 3_000, true))
        t.reset(a)
        assertNull(t.observe(b, 60_000, 0, true))
        t.reset(a)
        assertNull(t.observe(null, 10_000, 10_000, true))
        assertNull(t.observe(b, 10_000, 10_000, true))
        t.reset(a)
        assertNull(t.observe(b, 10_000, 10_000, false))
        t.reset(a)
        assertNull(t.observe(b, 1_000, 1_000, true))
    }
}
