package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.ReadingActivityEntity
import java.time.LocalDateTime
import java.time.ZoneId

/** Historical activity is voluntary and never interpolated. Ambiguous DST times require
 * a different unambiguous local time rather than silently choosing one offset. */
internal object ManualReading {
    fun event(id: String, bookHash: String, device: String, start: LocalDateTime,
              minutes: Long, zone: ZoneId, nowMs: Long): ReadingActivityEntity {
        require(minutes in 1..1440)
        val offset = zone.rules.getValidOffsets(start).singleOrNull()
            ?: throw IllegalArgumentException("Hora local inexistente o ambigua.")
        val from = start.toInstant(offset).toEpochMilli()
        val end = Math.addExact(from, minutes * 60_000L)
        require(from >= 0 && end <= nowMs) { "La sesión debe haber terminado." }
        return ReadingActivityEntity(id, id, bookHash, device, from, end, zone.id, "MANUAL").also { it.validate() }
    }
    fun isDuplicate(candidate: ReadingActivityEntity, existing: List<ReadingActivityEntity>) =
        existing.any { it.modality == "MANUAL" && it.bookHash == candidate.bookHash &&
            it.startMs == candidate.startMs && it.endMs == candidate.endMs }
}
