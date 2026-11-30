package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.ReadingAdvanceEvidence
import java.security.MessageDigest

/** Only a nearby forward traversal after continuous credited visual time can
 * produce evidence. Layout, unknown visibility, jumps and backtracks rebase.
 * A movement is not retroactively attached to an already persisted event. */
internal class ReadingAdvanceTracker {
    private var baseline: ReadingViewport? = null
    private var credited = 0L

    fun reset(view: ReadingViewport? = null) {
        baseline = view
        credited = 0L
    }

    fun observe(view: ReadingViewport?, gapMs: Long, creditedMs: Long,
                deliberateMovement: Boolean): ReadingAdvanceEvidence? {
        require(creditedMs >= 0)
        val old = baseline
        if (view == null || old == null || gapMs !in 0L..30_000L ||
            creditedMs != gapMs) {
            reset(view)
            return null
        }
        credited = (credited + creditedMs).coerceAtMost(240_001L)
        if (view == old) return null
        val time = credited
        reset(view)
        if (!deliberateMovement || creditedMs == 0L || time !in 5_000L..240_000L ||
            old.section != view.section) return null
        val width = old.end.toLong() - old.start
        val nextWidth = view.end.toLong() - view.start
        val distance = view.start.toLong() - old.start
        // Discard small flicks, overshoots, backwards navigation and reflow.
        if (distance * 2 < width || distance * 2 > width * 3 ||
            nextWidth * 2 < width || nextWidth > width * 2) return null
        // A visible gap must not be interpreted as traversed text.
        val until = minOf(view.start, old.end)
        if (until <= old.start) return null
        val key = MessageDigest.getInstance("SHA-256")
            .digest(old.section.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return ReadingAdvanceEvidence(key, old.start, until)
    }
}
