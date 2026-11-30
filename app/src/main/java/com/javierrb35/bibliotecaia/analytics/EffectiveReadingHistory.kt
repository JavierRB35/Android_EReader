package com.javierrb35.bibliotecaia.analytics

import androidx.room.withTransaction
import com.javierrb35.bibliotecaia.data.*

/** Effective analytical view. Raw evidence remains untouched and exportable.
 * Corrections may move an event across a query boundary, so look up corrected
 * originals even when their original timestamp is outside the requested range. */
internal object EffectiveReadingHistory {
    fun overlay(raw: List<ReadingActivityEntity>, edits: List<ReadingAnalyticsEdit>, from: Long, until: Long): List<ReadingActivityEntity> {
        require(from >= 0 && until >= from)
        val corrections = edits.filter { it.kind == "CORRECTION" }.associate {
            it.id.removePrefix("event:") to ReadingActivityCorrection.decode(it.payload)
        }
        return raw.distinctBy { it.id }.mapNotNull { event ->
            val correction = corrections[event.id]
            if (correction == null) event else correction.apply(event)
        }.filter { it.startMs < until && it.endMs > from }.sortedWith(compareBy({ it.startMs }, { it.id }))
    }

    suspend fun between(db: AppDatabase, from: Long, until: Long): List<ReadingActivityEntity> = db.withTransaction {
        val dao = db.readingActivityDao()
        val edits = db.readingAnalyticsEditDao().all().filter { it.kind == "CORRECTION" }
        val raw = dao.between(from, until).associateBy { it.id }.toMutableMap()
        for (edit in edits) {
            val correction = ReadingActivityCorrection.decode(edit.payload)
            val id = edit.id.removePrefix("event:")
            if (correction.action == ReadingActivityCorrection.Action.REPLACE &&
                requireNotNull(correction.startMs) < until && requireNotNull(correction.endMs) > from && id !in raw) {
                dao.find(id)?.let { raw[id] = it }
            }
        }
        overlay(raw.values.toList(), edits, from, until)
    }

    suspend fun earliestStart(db: AppDatabase): Long? {
        val original = db.readingActivityDao().earliestStart()
        val corrected = db.readingAnalyticsEditDao().all().filter { it.kind == "CORRECTION" }.mapNotNull {
            ReadingActivityCorrection.decode(it.payload).startMs
        }.minOrNull()
        return listOfNotNull(original, corrected).minOrNull()
    }
}
