package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.ReadingActivityEntity
import java.util.UUID

/** Main-thread state machine; time is injected so the capture contract is testable. */
internal class ReadingCaptureSession(
    private val bookHash: String,
    private val deviceKey: String,
    private val emit: (ReadingActivityEntity) -> Unit,
    private val id: () -> String = { UUID.randomUUID().toString() }
) {
    private var sessionId = id()
    private var eventSequence = 0L
    private var clock: ReadingActivityClock? = null
    private var modality: String? = null
    private var zone = ""

    /**
     * Explicit lifecycle / content callbacks delimit known boundaries. On a
     * heartbeat that discovers an unknown transition, discard the last gap:
     * do not assume the reader was visible until the heartbeat.
     */
    fun update(mode: String?, elapsed: Long, wall: Long, zoneId: String,
               interaction: Boolean = false, boundaryKnown: Boolean = true) {
        if (mode != modality || (mode != null && zoneId != zone)) {
            if (boundaryKnown) clock?.stop(elapsed, wall)?.let(::record)
            clock = null
            modality = mode
            zone = zoneId
            if (mode != null) {
                clock = ReadingActivityClock(
                    inactivityMs = if (mode == "LISTENING") Long.MAX_VALUE else 180_000L)
                clock?.start(elapsed, wall)
            }
        } else {
            clock?.sample(elapsed, wall, interaction)?.let(::record)
        }
    }

    fun end(elapsed: Long, wall: Long, zoneId: String) {
        update(null, elapsed, wall, zoneId)
        sessionId = id()
        eventSequence = 0L
    }

    private fun record(interval: Pair<Long, Long>) {
        // Stable per-session sequence compresses well and remains unique across devices.
        emit(ReadingActivityEntity(sessionId + ":" + (++eventSequence), sessionId, bookHash, deviceKey, interval.first,
            interval.second, zone, checkNotNull(modality)))
    }
}
