package com.javierrb35.bibliotecaia.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import org.json.JSONObject
import java.time.LocalDate
import java.time.DayOfWeek

/** Versioned, small analytical preferences, not raw activity. A tombstone is retained. */
@Entity(tableName = "reading_analytics_edits")
data class ReadingAnalyticsEdit(
    @PrimaryKey val id: String,
    val kind: String,
    val payload: String,
    val revision: Long,
    val writer: String
) {
    fun validate() {
        require(revision in 1 until Long.MAX_VALUE && writer.isNotBlank() && writer.length <= 128)
        require(payload.length <= 16384 && id.length in 1..256)
        when (kind) {
            "GOAL" -> {
                require(id == "goal")
                ReadingGoalSettings.decode(payload)
            }
            "CORRECTION" -> {
                require(id.startsWith("event:") && id.length > 6)
                ReadingActivityCorrection.decode(payload)
            }
            "BOOK_PROFILE" -> require(ReadingBibliographicProfile.decode(payload).id == id)
            "BOOK_RELATION" -> require(ReadingBookRelation.decode(payload).id == id)
            "HISTORICAL" -> require(HistoricalReading.decode(payload).id == id)
            BookReview.KIND -> require(BookReview.decode(payload).id == id)
            "ANNOTATION_RELATION" -> require(AnnotationRelation.decode(payload).id == id)
            else -> throw IllegalArgumentException("Tipo de edición analítica no compatible.")
        }
    }

    companion object {
        /** Total order converges on every peer; a same-writer/revision collision is corruption. */
        fun newest(a: ReadingAnalyticsEdit, b: ReadingAnalyticsEdit): ReadingAnalyticsEdit {
            a.validate(); b.validate()
            require(a.id == b.id && a.kind == b.kind)
            val order = compareValuesBy(a, b, { it.revision }, { it.writer })
            if (order == 0) require(a == b) { "Colisión de revisión analítica." }
            return if (order >= 0) a else b
        }
    }
}

data class ReadingGoalSettings(val target: Long, val from: LocalDate, val deadline: LocalDate,
                               val pace: Long, val confirmed: Set<LocalDate>, val deleted: Boolean = false) {
    init {
        require(target in 1..10_000_000 && pace in 0..10080 && from >= LocalDate.of(1970, 1, 2))
        require(deadline >= from && deadline <= from.plusYears(100))
        require(confirmed.size <= 1040 && confirmed.all { it.dayOfWeek == DayOfWeek.MONDAY })
    }
    fun encode(): String = JSONObject().put("target", target).put("from", from.toString())
        .put("deadline", deadline.toString()).put("pace", pace).put("deleted", deleted)
        .put("confirmed", org.json.JSONArray(confirmed.sorted().map { it.toString() })).toString()
    companion object {
        fun decode(payload: String): ReadingGoalSettings {
            val o = JSONObject(payload)
            val days = o.getJSONArray("confirmed")
            require(days.length() <= 1040)
            val confirmed = (0 until days.length()).map { LocalDate.parse(days.getString(it)) }.toSet()
            return ReadingGoalSettings(o.getLong("target"), LocalDate.parse(o.getString("from")),
                LocalDate.parse(o.getString("deadline")), o.getLong("pace"), confirmed, o.getBoolean("deleted"))
        }
    }
}

@Dao
abstract class ReadingAnalyticsEditDao {
    @Query("SELECT * FROM reading_analytics_edits ORDER BY id")
    abstract suspend fun all(): List<ReadingAnalyticsEdit>
    @Query("SELECT * FROM reading_analytics_edits WHERE kind = 'CORRECTION' AND id > :afterId ORDER BY id LIMIT :limit")
    abstract suspend fun correctionPage(afterId: String, limit: Int): List<ReadingAnalyticsEdit>
    @Query("SELECT * FROM reading_analytics_edits WHERE id IN (:ids)")
    abstract suspend fun findMany(ids: List<String>): List<ReadingAnalyticsEdit>
    @Query("SELECT * FROM reading_analytics_edits WHERE kind = :kind AND id > :afterId ORDER BY id LIMIT :limit")
    abstract suspend fun kindPage(kind: String, afterId: String, limit: Int): List<ReadingAnalyticsEdit>
    @Query("SELECT * FROM reading_analytics_edits WHERE id = :id")
    abstract suspend fun find(id: String): ReadingAnalyticsEdit?
    /** Candidate rows of one book; callers decode and re-check the hash. */
    @Query("SELECT * FROM reading_analytics_edits WHERE kind = :kind AND instr(payload, :bookHash) > 0 ORDER BY id")
    abstract suspend fun kindForBook(kind: String, bookHash: String): List<ReadingAnalyticsEdit>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun put(edit: ReadingAnalyticsEdit)

    @Transaction
    open suspend fun merge(edits: List<ReadingAnalyticsEdit>) {
        for (edit in edits) {
            edit.validate()
            val old = find(edit.id)
            val winner = if (old == null) edit else ReadingAnalyticsEdit.newest(old, edit)
            if (old != winner) put(winner)
        }
    }

    @Transaction
    open suspend fun change(id: String, kind: String, payload: String, writer: String,
                            expected: ReadingAnalyticsEdit?): ReadingAnalyticsEdit {
        val old = find(id)
        check(old == expected) { "El registro ha cambiado; vuelve a abrirlo." }
        val revision = maxOf(System.currentTimeMillis(), (old?.revision ?: 0L) + 1)
        val edit = ReadingAnalyticsEdit(id, kind, payload, revision, writer)
        edit.validate()
        put(edit)
        return edit
    }
}
