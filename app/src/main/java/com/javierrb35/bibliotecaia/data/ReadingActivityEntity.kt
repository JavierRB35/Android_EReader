package com.javierrb35.bibliotecaia.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import com.javierrb35.bibliotecaia.analytics.ReadingInterval
import java.time.ZoneId

/**
 * Immutable local activity events. No FK to books: removing a local copy or
 * changing its local UUID must not destroy reading history.
 * A session groups events but event IDs are independent and stable on replay.
 */
@Entity(
    tableName = "reading_activity",
    indices = [Index(value = ["bookHash"]), Index(value = ["sessionId"]),
        Index(value = ["startMs", "endMs"])]
)
data class ReadingActivityEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val bookHash: String,
    val deviceKey: String,
    val startMs: Long,
    val endMs: Long,
    val zoneId: String,
    val modality: String,
    val advance: String? = null
) {
    fun validate() {
        require(id.isNotBlank() && sessionId.isNotBlank() && deviceKey.isNotBlank())
        require(bookHash.matches(Regex("[0-9a-f]{64}")))
        require(startMs >= 0 && endMs > startMs)
        ZoneId.of(zoneId)
        require(modality in setOf("VISUAL_ESTIMATED", "LISTENING", "ANNOTATION", "NAVIGATION", "AI", "MANUAL"))
        advance?.let { require(modality == "VISUAL_ESTIMATED"); ReadingAdvanceEvidence.decode(it) }
    }

    fun interval(): ReadingInterval = ReadingInterval(id, bookHash, deviceKey, startMs, endMs)
}

@Dao
abstract class ReadingActivityDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insertIgnoringDuplicates(events: List<ReadingActivityEntity>): List<Long>

    @Query("SELECT * FROM reading_activity WHERE id IN (:ids)")
    protected abstract suspend fun findBatch(ids: List<String>): List<ReadingActivityEntity>

    @Query("SELECT * FROM reading_activity ORDER BY sessionId, startMs, id")
    abstract suspend fun all(): List<ReadingActivityEntity>

    // Keyset pages avoid OFFSET cost and large CursorWindow allocations.
    @Query("SELECT * FROM reading_activity WHERE id > :afterId ORDER BY id LIMIT :limit")
    abstract suspend fun pageAfter(afterId: String, limit: Int): List<ReadingActivityEntity>

    @Query("SELECT * FROM reading_activity WHERE startMs < :untilMs AND endMs > :fromMs AND (startMs > :afterStart OR (startMs = :afterStart AND id > :afterId)) ORDER BY startMs, id LIMIT :limit")
    abstract suspend fun rangePage(fromMs: Long, untilMs: Long, afterStart: Long, afterId: String, limit: Int): List<ReadingActivityEntity>

    @Query("SELECT * FROM reading_activity WHERE id = :id")
    abstract suspend fun find(id: String): ReadingActivityEntity?

    @Query("SELECT * FROM reading_activity WHERE startMs < :untilMs AND endMs > :fromMs ORDER BY startMs, id")
    abstract suspend fun between(fromMs: Long, untilMs: Long): List<ReadingActivityEntity>

    @Query("SELECT * FROM reading_activity WHERE bookHash = :bookHash ORDER BY startMs, id")
    abstract suspend fun forBook(bookHash: String): List<ReadingActivityEntity>

    @Query("SELECT DISTINCT bookHash FROM reading_activity ORDER BY bookHash")
    abstract suspend fun bookHashes(): List<String>

    @Query("SELECT MIN(startMs) FROM reading_activity")
    abstract suspend fun earliestStart(): Long?

    /**
     * Atomic replay: repeated identical events are harmless. A conflicting ID
     * fails the entire batch without replacing the earlier event or losing it.
     */
    @Transaction
    open suspend fun record(events: List<ReadingActivityEntity>) {
        // A bounded batch retains atomic conflict detection without a separate
        // Room coroutine/SQL query per replayed event. Validate before insertion.
        for (page in events.chunked(256)) {
            page.forEach { it.validate() }
            val inserted = insertIgnoringDuplicates(page)
            val duplicates = page.filterIndexed { index, _ -> inserted[index] == -1L }
            if (duplicates.isNotEmpty()) {
                val existing = findBatch(duplicates.map { it.id }.distinct()).associateBy { it.id }
                duplicates.forEach { event ->
                    check(existing[event.id] == event) { "Conflicting reading event ID" }
                }
            }
        }
    }
}
