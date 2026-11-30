package com.javierrb35.bibliotecaia.analytics

import androidx.room.withTransaction
import kotlinx.coroutines.ensureActive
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

    /** Bounded source pages, including corrections moved into the requested interval.
     * The consumer must not assume order: replacements can change timestamps.
     * A transaction fixes originals and revisions for the complete traversal.
     */
    suspend fun visit(db: AppDatabase, from: Long, until: Long,
                      consume: (List<ReadingActivityEntity>) -> Unit) = db.withTransaction {
        require(from >= 0 && until >= from)
        val dao = db.readingActivityDao()
        val edits = db.readingAnalyticsEditDao()
        var afterStart = -1L
        var afterId = ""
        while (true) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val page = dao.rangePage(from, until, afterStart, afterId, 256)
            if (page.isEmpty()) break
            val corrections = edits.findMany(page.map { "event:" + it.id }).associateBy { it.id }
            consume(page.mapNotNull { original ->
                val edit = corrections["event:" + original.id]
                val effective = if (edit == null) original else ReadingActivityCorrection.decode(edit.payload).apply(original)
                effective?.takeIf { it.startMs < until && it.endMs > from }
            })
            afterStart = page.last().startMs
            afterId = page.last().id
        }
        var afterEdit = ""
        while (true) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val page = edits.correctionPage(afterEdit, 256)
            if (page.isEmpty()) break
            val moved = ArrayList<ReadingActivityEntity>()
            for (edit in page) {
                val correction = ReadingActivityCorrection.decode(edit.payload)
                if (correction.action != ReadingActivityCorrection.Action.REPLACE ||
                    requireNotNull(correction.startMs) >= until || requireNotNull(correction.endMs) <= from) continue
                val original = dao.find(edit.id.removePrefix("event:")) ?: continue
                // Originals in range have already been emitted (or excluded) above.
                if (original.startMs < until && original.endMs > from) continue
                correction.apply(original)?.let(moved::add)
            }
            consume(moved)
            afterEdit = page.last().id
        }
    }

    /** Retain only the most recent visible correction candidates, including moved originals. */
    suspend fun correctionCandidates(db: AppDatabase, from: Long, until: Long,
        selected: (ReadingActivityEntity) -> Boolean, limit: Int = 250):
        List<Pair<ReadingActivityEntity, ReadingAnalyticsEdit?>> = db.withTransaction {
        require(limit in 1..250)
        val order = compareBy<Pair<ReadingActivityEntity, ReadingAnalyticsEdit?>>({ it.first.startMs }, { it.first.id })
        val recent = java.util.PriorityQueue(order)
        fun offer(original: ReadingActivityEntity, edit: ReadingAnalyticsEdit?) {
            val matches = if (edit == null) selected(original)
                else ReadingCorrectionExport.matches(original, edit, from, until, selected)
            if (!matches) return
            recent.add(original to edit)
            if (recent.size > limit) recent.poll()
        }
        var afterStart = -1L
        var afterId = ""
        while (true) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val page = db.readingActivityDao().rangePage(from, until, afterStart, afterId, 256)
            if (page.isEmpty()) break
            val edits = db.readingAnalyticsEditDao().findMany(page.map { "event:" + it.id }).associateBy { it.id }
            page.forEach { offer(it, edits["event:" + it.id]) }
            afterStart = page.last().startMs; afterId = page.last().id
        }
        var afterEdit = ""
        while (true) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val page = db.readingAnalyticsEditDao().correctionPage(afterEdit, 256)
            if (page.isEmpty()) break
            for (edit in page) {
                val correction = ReadingActivityCorrection.decode(edit.payload)
                if (correction.action != ReadingActivityCorrection.Action.REPLACE ||
                    requireNotNull(correction.startMs) >= until || requireNotNull(correction.endMs) <= from) continue
                val original = db.readingActivityDao().find(edit.id.removePrefix("event:")) ?: continue
                if (original.startMs < until && original.endMs > from) continue
                offer(original, edit)
            }
            afterEdit = page.last().id
        }
        recent.toList().sortedWith(order.reversed())
    }

    /** Compatibility for small/detail consumers. Large summaries use visit and a disk-backed sort. */
    suspend fun between(db: AppDatabase, from: Long, until: Long): List<ReadingActivityEntity> {
        val result = ArrayList<ReadingActivityEntity>()
        visit(db, from, until) { result.addAll(it) }
        return result.sortedWith(compareBy({ it.startMs }, { it.id }))
    }

    suspend fun earliestStart(db: AppDatabase): Long? = db.withTransaction {
        var earliest = db.readingActivityDao().earliestStart()
        var after = ""
        while (true) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val page = db.readingAnalyticsEditDao().correctionPage(after, 256)
            if (page.isEmpty()) break
            for (edit in page) {
                val correction = ReadingActivityCorrection.decode(edit.payload)
                if (correction.action == ReadingActivityCorrection.Action.REPLACE) {
                    val start = requireNotNull(correction.startMs)
                    earliest = earliest?.let { minOf(it, start) } ?: start
                }
            }
            after = page.last().id
        }
        earliest
    }
}
