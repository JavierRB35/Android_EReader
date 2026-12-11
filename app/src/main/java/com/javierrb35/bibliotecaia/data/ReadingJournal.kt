package com.javierrb35.bibliotecaia.data

import java.time.LocalDate
import java.util.UUID

/**
 * Registro personal de una obra: cuándo se leyó (una fila por lectura, también
 * relecturas) y la valoración con estrellas y comentario. Reutiliza las filas
 * versionadas de `reading_analytics_edits` (HISTORICAL y REVIEW), que ya forman
 * parte de la copia íntegra; las lecturas aparecen también como «Histórico no
 * medido» en el panel de lectura sin inventar minutos.
 */
class ReadingJournal(private val db: AppDatabase, private val writer: String) {

    data class Entry(val record: HistoricalReading, val edit: ReadingAnalyticsEdit)
    data class Snapshot(val readings: List<Entry>, val review: BookReview?, val reviewEdit: ReadingAnalyticsEdit?) {
        val summary get() = summarize(readings.map { it.record }, review)
    }
    data class Summary(val readings: Int, val finished: Int, val inProgress: Boolean,
                       val lastFinished: LocalDate?, val halfStars: Int)

    suspend fun load(bookHash: String): Snapshot {
        val dao = db.readingAnalyticsEditDao()
        val readings = dao.kindForBook("HISTORICAL", bookHash).mapNotNull { edit ->
            runCatching { HistoricalReading.decode(edit.payload) }.getOrNull()
                ?.takeIf { it.bookHash == bookHash && !it.deleted }?.let { Entry(it, edit) }
        }.sortedWith(ORDER)
        val reviewEdit = dao.find(BookReview.idFor(bookHash))?.takeIf { it.kind == BookReview.KIND }
        val review = reviewEdit?.let { runCatching { BookReview.decode(it.payload) }.getOrNull() }
            ?.takeIf { !it.deleted }
        return Snapshot(readings, review, reviewEdit)
    }

    suspend fun saveReading(record: HistoricalReading, expected: ReadingAnalyticsEdit?) =
        db.readingAnalyticsEditDao().change(record.id, "HISTORICAL", record.encode(), writer, expected)

    suspend fun deleteReading(entry: Entry) =
        saveReading(entry.record.copy(deleted = true), entry.edit)

    suspend fun saveReview(review: BookReview, expected: ReadingAnalyticsEdit?) =
        db.readingAnalyticsEditDao().change(review.id, BookReview.KIND, review.encode(), writer, expected)

    companion object {
        fun newReading(bookHash: String, started: LocalDate?, finished: LocalDate?, note: String) =
            HistoricalReading(UUID.randomUUID().toString(), bookHash, finished, note.trim(), false, started)

        /** Más reciente primero: la que sigue en curso, luego por fin o inicio. */
        val ORDER: Comparator<Entry> = compareByDescending<Entry> { it.record.inProgress }
            .thenByDescending { it.record.date ?: it.record.started ?: LocalDate.MIN }
            .thenBy { it.record.key }

        fun summarize(readings: List<HistoricalReading>, review: BookReview?): Summary {
            val live = readings.filter { !it.deleted }
            return Summary(live.size, live.count { it.date != null }, live.any { it.inProgress },
                live.mapNotNull { it.date }.maxOrNull(), review?.takeIf { !it.deleted }?.halfStars ?: 0)
        }

        /**
         * Estado que conviene tras guardar una lectura, o null si no hay que tocarlo.
         * Una lectura terminada marca «Leído» salvo que quede otra en curso; una en
         * curso marca «Leyendo». Nunca rebaja un abandono por una lectura antigua.
         */
        fun suggestedStatus(current: ReadingStatus, readings: List<HistoricalReading>,
                            saved: HistoricalReading): ReadingStatus? {
            val live = readings.filter { !it.deleted && it.key != saved.key } + saved
            val target = when {
                live.any { it.inProgress } -> ReadingStatus.READING
                saved.date != null -> ReadingStatus.FINISHED
                else -> return null
            }
            if (target == current) return null
            if (target == ReadingStatus.FINISHED && current == ReadingStatus.ABANDONED &&
                live.mapNotNull { it.date }.maxOrNull() != saved.date) return null
            return target
        }
    }
}
