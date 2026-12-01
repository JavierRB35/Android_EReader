package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.ReadingActivityEntity
import org.junit.Assert.*
import org.junit.Test

class ReadingCaptureSessionTest {
    private val events = mutableListOf<ReadingActivityEntity>()
    private var seq = 0
    private val session = ReadingCaptureSession("a".repeat(64), "device",
        { events.add(it) }, { "id-${++seq}" })
    private fun update(mode: String?, t: Long, known: Boolean = true, touch: Boolean = false) =
        session.update(mode, t, 1_000_000L + t, "Europe/Madrid", touch, known)

    @Test fun loadingPauseAndUnknownVisibilityAreNotCredited() {
        update(null, 0)
        update("VISUAL_ESTIMATED", 5_000)
        update("VISUAL_ESTIMATED", 15_000)
        update(null, 20_000)
        update(null, 100_000)
        update("VISUAL_ESTIMATED", 110_000)
        update(null, 120_000, known = false)
        assertEquals(15_000L, events.sumOf { it.endMs - it.startMs })
        assertEquals(2, events.map { it.id }.distinct().size)
    }

    @Test fun listeningUsesAudioActivityRatherThanTouchAndNeverOverlapsVisual() {
        update("VISUAL_ESTIMATED", 0)
        update(null, 5_000) // TTS requested but not yet audible
        update("LISTENING", 10_000)
        for (i in 1..20) update("LISTENING", 10_000L + i * 10_000)
        update(null, 215_000) // inter-chapter gap
        update("VISUAL_ESTIMATED", 220_000)
        session.end(225_000, 1_225_000, "Europe/Madrid")
        assertEquals(205_000L, events.filter { it.modality == "LISTENING" }.sumOf { it.endMs - it.startMs })
        assertEquals(10_000L, events.filter { it.modality == "VISUAL_ESTIMATED" }.sumOf { it.endMs - it.startMs })
        assertEquals(1, events.map { it.sessionId }.distinct().size)
        update("VISUAL_ESTIMATED", 230_000)
        update(null, 235_000)
        assertEquals(2, events.map { it.sessionId }.distinct().size)
    }

    @Test fun inactivityIsBoundedAndInteractionDoesNotBackfill() {
        update("VISUAL_ESTIMATED", 0)
        for (i in 1..21) update("VISUAL_ESTIMATED", i * 10_000L)
        update("VISUAL_ESTIMATED", 215_000, touch = true)
        update(null, 220_000)
        assertEquals(185_000L, events.sumOf { it.endMs - it.startMs })
    }

    @Test fun shortVisibleContentStopsAtAdaptiveLimitAndTouchNeverBackfills() {
        val view = ReadingViewport("chapter", 0, 100, 10)
        fun step(t: Long, touch: Boolean = false) = session.update(
            "VISUAL_ESTIMATED", t, 1_000_000L + t, "Europe/Madrid", touch,
            viewport = view, recentInteraction = touch)
        step(0)
        for (i in 1..6) step(i * 10_000L)
        assertEquals(30_000L, events.sumOf { it.endMs - it.startMs })
        step(65_000, true)
        step(70_000)
        assertEquals(35_000L, events.sumOf { it.endMs - it.startMs })
    }

    @Test fun changedLayoutWithoutInteractionCannotResumeAnInactiveReader() {
        val small = ReadingViewport("chapter", 0, 100, 10)
        session.update("VISUAL_ESTIMATED", 0, 1_000_000, "UTC", viewport = small)
        for (i in 1..4) session.update("VISUAL_ESTIMATED", i * 10_000L,
            1_000_000L + i * 10_000, "UTC", viewport = small)
        val large = ReadingViewport("chapter", 0, 1000, 300)
        session.update("VISUAL_ESTIMATED", 50_000, 1_050_000, "UTC", viewport = large)
        session.update("VISUAL_ESTIMATED", 60_000, 1_060_000, "UTC", viewport = large)
        assertEquals(30_000L, events.sumOf { it.endMs - it.startMs })
    }

    @Test fun movementEvidenceRequiresActualGestureAndNeverSurvivesNavigationBoundary() {
        val a = ReadingViewport("chapter", 0, 100, 40)
        val b = ReadingViewport("chapter", 80, 180, 40)
        val c = ReadingViewport("chapter", 160, 260, 40)
        val d = ReadingViewport("chapter", 240, 340, 40)
        fun step(t: Long, view: ReadingViewport, moved: Boolean = false) =
            session.update("VISUAL_ESTIMATED", t, 1_000_000L + t, "UTC",
                viewport = view, recentInteraction = true, recentMovement = moved)
        step(0, a)
        step(10_000, b) // generic interaction is insufficient
        assertTrue(events.all { it.advance == null })
        step(20_000, c, true)
        val observed = requireNotNull(events.last().advance)
        assertEquals(80, com.javierrb35.bibliotecaia.data.ReadingAdvanceEvidence.decode(observed).from)
        session.navigationBoundary()
        step(30_000, d, true)
        assertNull(events.last().advance)
    }

    @Test fun navigationAndAnnotationHaveIndependentBoundedBudgetsAndNeverAdvanceText() {
        update("VISUAL_ESTIMATED", 0)
        update("NAVIGATION", 1_000)
        update("NAVIGATION", 11_000)
        update(null, 12_000)
        update("ANNOTATION", 20_000)
        update("ANNOTATION", 30_000)
        update("ANNOTATION", 40_000)
        update("ANNOTATION", 45_000, touch = true)
        update(null, 50_000)
        assertEquals(1_000L, events.filter { it.modality == "VISUAL_ESTIMATED" }.sumOf { it.endMs - it.startMs })
        assertEquals(5_000L, events.filter { it.modality == "NAVIGATION" }.sumOf { it.endMs - it.startMs })
        assertEquals(15_000L, events.filter { it.modality == "ANNOTATION" }.sumOf { it.endMs - it.startMs })
        assertTrue(events.all { it.advance == null })
        assertTrue(events.zipWithNext().all { (a,b) -> a.endMs <= b.startMs })
    }

    @Test fun toleratedClockSkewDoesNotOverlapAcrossModalities() {
        session.update("VISUAL_ESTIMATED", 0, 1000, "UTC")
        session.update("NAVIGATION", 100, 1099, "UTC")
        session.update("ANNOTATION", 200, 1198, "UTC")
        session.update(null, 300, 1297, "UTC")
        assertEquals(listOf("VISUAL_ESTIMATED", "NAVIGATION", "ANNOTATION"),
            events.map { it.modality })
        assertEquals(listOf(1000L to 1099L, 1099L to 1198L, 1198L to 1297L),
            events.map { it.startMs to it.endMs })
        assertTrue(events.zipWithNext().all { (a,b) -> a.endMs <= b.startMs })
    }

    @Test fun backwardClockCorrectionNeverRecreditsAlreadyRecordedUtcTime() {
        session.update("VISUAL_ESTIMATED", 0, 1_000_000, "UTC")
        session.update("VISUAL_ESTIMATED", 1000, 1_001_000, "UTC")
        session.update("NAVIGATION", 2000, 999_000, "UTC")
        session.update("NAVIGATION", 3000, 1_000_000, "UTC")
        session.update("NAVIGATION", 4000, 1_001_000, "UTC")
        session.update("ANNOTATION", 5000, 1_002_000, "UTC")
        session.end(6000, 1_003_000, "UTC")
        assertEquals(listOf(1_000_000L to 1_001_000L, 1_001_000L to 1_002_000L,
            1_002_000L to 1_003_000L), events.map { it.startMs to it.endMs })
        assertTrue(events.zipWithNext().all { (a,b) -> a.endMs <= b.startMs })
    }

    @Test fun listeningIgnoresVisibleTextBudgetAndUnknownGapsAreStillExcluded() {
        val view = ReadingViewport("chapter", 0, 100, 1)
        session.update("LISTENING", 0, 1_000_000, "UTC", viewport = view)
        for (i in 1..6) session.update("LISTENING", i * 10_000L,
            1_000_000L + i * 10_000, "UTC", viewport = view)
        session.update(null, 100_000, 1_100_000, "UTC", boundaryKnown = false)
        assertEquals(60_000L, events.sumOf { it.endMs - it.startMs })
    }

}
