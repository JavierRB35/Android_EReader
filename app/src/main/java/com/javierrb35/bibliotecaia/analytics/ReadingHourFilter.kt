package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.ReadingActivityEntity
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** Local clock-hour selection. Repeated hours include both offsets; skipped hours add no time. */
internal object ReadingHourFilter {
    data class Slice(val hour: Int, val start: Long, val end: Long)

    fun slices(from: Long, until: Long, zone: ZoneId): Sequence<Slice> = sequence {
        require(from >= 0 && until >= from)
        var cursor = from
        while (cursor < until) {
            val instant = Instant.ofEpochMilli(cursor)
            val local = instant.atZone(zone)
            val nextWall = local.toLocalDateTime().truncatedTo(ChronoUnit.HOURS).plusHours(1)
            val boundary = nextWall.toInstant(local.offset).toEpochMilli()
            val transition = zone.rules.nextTransition(instant)?.instant?.toEpochMilli() ?: Long.MAX_VALUE
            val end = minOf(until, boundary, transition)
            check(end > cursor)
            yield(Slice(local.hour, cursor, end))
            cursor = end
        }
    }

    fun intersects(event: ReadingActivityEntity, from: Long, until: Long, zone: ZoneId, hours: Set<Int>): Boolean {
        val start = maxOf(event.startMs, from)
        val end = minOf(event.endMs, until)
        return start < end && (hours.isEmpty() || slices(start, end, zone).any { it.hour in hours })
    }

    /** Analytical fragments only; never persisted or exported as original evidence. */
    fun clip(events: List<ReadingActivityEntity>, from: Long, until: Long,
             zone: ZoneId, hours: Set<Int>): List<ReadingActivityEntity> {
        require(hours.all { it in 0..23 })
        if (hours.isEmpty()) return events
        return events.flatMap { event ->
            val start = maxOf(event.startMs, from)
            val end = minOf(event.endMs, until)
            if (start >= end) emptyList() else slices(start, end, zone).filter { it.hour in hours }.map {
                if (it.start == event.startMs && it.end == event.endMs) event
                else event.copy(id = event.id + "@hour:" + it.start + ":" + it.end,
                    startMs = it.start, endMs = it.end,
                    advance = event.advance.takeIf { _ -> it.end == event.endMs })
            }.toList()
        }
    }
}
