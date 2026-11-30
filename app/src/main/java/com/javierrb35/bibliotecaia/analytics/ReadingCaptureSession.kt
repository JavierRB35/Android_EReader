package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.ReadingActivityEntity
import java.util.UUID

/** Main-thread state machine; time and visible content are injected for deterministic tests. */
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
    private val estimate = AdaptiveReadingEstimate()
    private var visible: ReadingViewport? = null
    private var previousElapsed: Long? = null
    private var previousWall: Long? = null

    /**
     * Explicit lifecycle boundaries can close the preceding interval. Unknown
     * transitions discard it. New budgets apply after sampling, never retroactively.
     */
    fun update(mode: String?, elapsed: Long, wall: Long, zoneId: String,
               interaction: Boolean = false, boundaryKnown: Boolean = true,
               viewport: ReadingViewport? = null, recentInteraction: Boolean = false) {
        val visual = mode == "VISUAL_ESTIMATED"
        val view = if (visual) viewport else null
        val deliberateMove = visual && view != visible && view != null && recentInteraction
        if (mode != modality || (mode != null && zoneId != zone)) {
            if (boundaryKnown) clock?.stop(elapsed, wall)?.let(::record)
            clock = null
            modality = mode
            zone = zoneId
            estimate.interrupt()
            if (mode != null) {
                clock = ReadingActivityClock(
                    inactivityMs = if (mode == "LISTENING") Long.MAX_VALUE else estimate.budget(view, false))
                clock?.start(elapsed, wall)
            }
        } else {
            val previous = previousElapsed
            val oldWall = previousWall
            val gap = previous?.let { elapsed - it }
            if (gap != null && (gap !in 0L..30_000L || oldWall == null ||
                wall < oldWall || kotlin.math.abs((wall - oldWall) - gap) > 2_000L)) {
                estimate.interrupt()
            }
            val interval = clock?.sample(elapsed, wall, interaction || deliberateMove)
            if (visual && interval != null) estimate.credit(interval.second - interval.first)
            interval?.let(::record)
            if (visual) {
                val limit = estimate.budget(view, deliberateMove)
                // A changed layout alone cannot wake an inactive reader.
                if (interaction || deliberateMove) clock?.setInactivityLimit(limit)
            }
        }
        visible = view
        previousElapsed = elapsed
        previousWall = wall
    }

    fun end(elapsed: Long, wall: Long, zoneId: String) {
        update(null, elapsed, wall, zoneId)
        sessionId = id()
        eventSequence = 0L
    }

    private fun record(interval: Pair<Long, Long>) {
        emit(ReadingActivityEntity(sessionId + ":" + (++eventSequence), sessionId, bookHash, deviceKey, interval.first,
            interval.second, zone, checkNotNull(modality)))
    }
}
