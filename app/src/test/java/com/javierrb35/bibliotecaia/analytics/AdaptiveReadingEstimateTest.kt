package com.javierrb35.bibliotecaia.analytics

import org.junit.Assert.*
import org.junit.Test

class AdaptiveReadingEstimateTest {
    private fun view(start: Int = 0, units: Int = 120, section: String = "chapter") =
        ReadingViewport(section, start, start + 600, units)

    @Test fun visibleAmountChangesBudgetWithinHardLimitsAndUnknownStaysExplicit() {
        val estimate = AdaptiveReadingEstimate()
        assertEquals(180_000L, estimate.budget(null, false))
        assertEquals(30_000L, estimate.budget(view(units = 1), false))
        val normal = estimate.budget(view(), false)
        assertTrue(normal in 30_001L..299_999L)
        assertEquals(300_000L, estimate.budget(view(units = 20_000), false))
        assertEquals(180_000L, estimate.budget(null, false))
    }

    @Test fun forwardCreditedReadingAdaptsButJumpsBacktrackingAndInterruptionsDoNot() {
        val fast = AdaptiveReadingEstimate()
        val baseline = fast.budget(view(), false)
        fast.credit(30_000)
        assertTrue(fast.budget(view(600), true) < baseline)
        val slow = AdaptiveReadingEstimate()
        slow.budget(view(), false)
        slow.credit(60_000)
        assertTrue(slow.budget(view(600), true) > baseline)
        for (next in listOf(view(30_000), view(section = "other"), view().copy(start = 0, end = 1200))) {
            val rejected = AdaptiveReadingEstimate()
            rejected.budget(view(600), false)
            rejected.credit(30_000)
            assertEquals(baseline, rejected.budget(next, true))
        }
        val interrupted = AdaptiveReadingEstimate()
        interrupted.budget(view(), false)
        interrupted.credit(30_000)
        interrupted.interrupt()
        assertEquals(baseline, interrupted.budget(view(600), true))
    }

    @Test fun idleAutomaticMovementAndImplausibleFlicksNeverTrainPace() {
        for ((duration, deliberate) in listOf(1000L to true, 30_000L to false, 300_000L to true)) {
            val estimate = AdaptiveReadingEstimate()
            val baseline = estimate.budget(view(), false)
            estimate.credit(duration)
            assertEquals(baseline, estimate.budget(view(600), deliberate))
        }
    }

    @Test fun unitsCountOnlyVisibleRangeIncludingIdeographsWithoutCopyingTheChapter() {
        val text = "oculto Hola mundo 中文 123 fin oculto"
        val start = text.indexOf("Hola")
        val end = text.indexOf(" fin")
        assertEquals(5, AdaptiveReadingEstimate.units(text, start, end))
        assertEquals(0, AdaptiveReadingEstimate.units("   … ", 0, 5))
        assertEquals(1, AdaptiveReadingEstimate.units("café", 0, 4))
    }
}
