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
}
