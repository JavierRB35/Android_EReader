package com.javierrb35.bibliotecaia.analytics

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Half-open, estimated activity interval. Times are UTC epoch milliseconds, not page counts. */
data class ReadingInterval(val id: String, val bookKey: String, val deviceKey: String,
    val startMs: Long, val endMs: Long) {
    init {
        require(id.isNotBlank() && bookKey.isNotBlank() && deviceKey.isNotBlank())
        require(startMs >= 0 && endMs > startMs)
    }
}

/** Pure capture primitive; callers supply elapsedRealtime and wall clock from Android.
 * A sample gap beyond the heartbeat limit is not treated as reading.
 * Inactivity is capped even when the reader remains visible.
 * The caller persists returned intervals using their stable ID before synchronization.
 */
class ReadingActivityClock(
    private var inactivityMs: Long = 180_000L,
    private val heartbeatLimitMs: Long = 30_000L
) {
    init { require(inactivityMs > 0 && heartbeatLimitMs > 0) }
    private var lastElapsed: Long? = null
    private var lastWall: Long = 0
    private var lastInteraction: Long = 0

    /** Applies to future samples only; the caller first samples with the old limit. */
    fun setInactivityLimit(limitMs: Long) {
        require(limitMs > 0)
        inactivityMs = limitMs
    }

    fun start(elapsedMs: Long, wallMs: Long) {
        require(elapsedMs >= 0 && wallMs >= 0)
        lastElapsed = elapsedMs
        lastWall = wallMs
        lastInteraction = elapsedMs
    }

    /** Interaction is recorded after sampling the previous interval, never retroactively. */
    fun sample(elapsedMs: Long, wallMs: Long, interaction: Boolean = false): Pair<Long, Long>? {
        require(elapsedMs >= 0 && wallMs >= 0)
        val previous = lastElapsed ?: return null
        val start = lastWall
        val gap = elapsedMs - previous
        val remaining = (inactivityMs - (previous - lastInteraction)).coerceAtLeast(0)
        // A tolerated sub-second difference between the monotonic and wall
        // clocks must never extend an event past the next UTC boundary.
        // Credit at most the elapsed, inactivity and observed wall duration.
        val wallGap = wallMs - start
        val credited = if (gap in 1..heartbeatLimitMs && wallGap > 0)
            minOf(gap, remaining, wallGap) else 0L
        val clockConsistent = wallGap >= 0 && kotlin.math.abs(wallGap - gap) <= 2_000L
        lastElapsed = elapsedMs
        lastWall = wallMs
        if (interaction || gap < 0) lastInteraction = elapsedMs
        return if (credited > 0 && clockConsistent && start <= Long.MAX_VALUE - credited)
            start to (start + credited) else null
    }

    fun stop(elapsedMs: Long, wallMs: Long): Pair<Long, Long>? {
        val result = sample(elapsedMs, wallMs)
        lastElapsed = null
        return result
    }
}

object ReadingTimeAnalytics {
    /** Union rather than sum: simultaneous devices cannot inflate elapsed reading time.
     * Identical retransmissions collapse; conflicting IDs are rejected, not silently chosen.
     */
    fun merged(intervals: Iterable<ReadingInterval>, fromMs: Long, untilMs: Long): List<Pair<Long, Long>> {
        require(fromMs >= 0 && untilMs >= fromMs)
        val unique = linkedMapOf<String, ReadingInterval>()
        for (interval in intervals) {
            val old = unique.putIfAbsent(interval.id, interval)
            require(old == null || old == interval) { "Conflicting activity ID: ${interval.id}" }
        }
        val sorted = unique.values.mapNotNull {
            val start = maxOf(it.startMs, fromMs)
            val end = minOf(it.endMs, untilMs)
            if (start < end) start to end else null
        }.sortedBy { it.first }
        val result = mutableListOf<Pair<Long, Long>>()
        for ((start, end) in sorted) {
            val previous = result.lastOrNull()
            if (previous != null && start <= previous.second) {
                result[result.lastIndex] = previous.first to maxOf(previous.second, end)
            } else result.add(start to end)
        }
        return result
    }

    fun totalMs(intervals: Iterable<ReadingInterval>, fromMs: Long, untilMs: Long): Long =
        merged(intervals, fromMs, untilMs).sumOf { it.second - it.first }

    /** Split by actual local midnight, not a fixed 24h duration (DST-safe). */
    fun byDay(intervals: Iterable<ReadingInterval>, fromMs: Long, untilMs: Long,
        zone: ZoneId): Map<LocalDate, Long> {
        val totals = sortedMapOf<LocalDate, Long>()
        for ((start, end) in merged(intervals, fromMs, untilMs)) {
            var cursor = start
            while (cursor < end) {
                val day = Instant.ofEpochMilli(cursor).atZone(zone).toLocalDate()
                val boundary = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                val next = minOf(end, boundary)
                totals[day] = (totals[day] ?: 0L) + next - cursor
                cursor = next
            }
        }
        return totals
    }
}
