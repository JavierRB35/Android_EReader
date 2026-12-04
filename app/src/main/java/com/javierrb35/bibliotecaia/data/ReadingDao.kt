package com.javierrb35.bibliotecaia.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

/** Metadata-only analytical projection: note text is never loaded for counts. */
data class ReadingNoteStamp(val id: String, val bookId: String?, val createdAt: Long)

@Dao
interface ReadingDao {
    @Query("SELECT * FROM reading_positions WHERE bookId = :bookId")
    suspend fun position(bookId: String): ReadingPositionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun savePosition(position: ReadingPositionEntity)

    @Query("UPDATE books SET progress = :progress, lastOpenedAt = :now, readingStatusUpdatedAt = CASE WHEN readingStatus IN ('PENDING','WANT_TO_READ') THEN MAX(:now, readingStatusUpdatedAt + 1) ELSE readingStatusUpdatedAt END, readingStatus = CASE WHEN readingStatus IN ('PENDING','WANT_TO_READ') THEN 'READING' ELSE readingStatus END WHERE id = :bookId")
    suspend fun updateBookProgress(bookId: String, progress: Float, now: Long)

    // Visiting a book is not a new reading position. Keep recency separate.
    @Query("UPDATE books SET lastOpenedAt = CASE WHEN lastOpenedAt IS NULL OR lastOpenedAt < :now THEN :now ELSE lastOpenedAt END, readingStatusUpdatedAt = CASE WHEN readingStatus IN ('PENDING','WANT_TO_READ') THEN MAX(:now, readingStatusUpdatedAt + 1) ELSE readingStatusUpdatedAt END, readingStatus = CASE WHEN readingStatus IN ('PENDING','WANT_TO_READ') THEN 'READING' ELSE readingStatus END WHERE id = :bookId")
    suspend fun markOpened(bookId: String, now: Long)

    // Update just the selected field; never replace a stale copy of the book.
    @Query("UPDATE books SET readingStatus = :status, readingStatusUpdatedAt = MAX(:now, readingStatusUpdatedAt + 1) WHERE id = :bookId AND (readingStatus != :status OR readingStatusUpdatedAt = 0)")
    suspend fun setReadingStatus(bookId: String, status: String, now: Long): Int

    // Resolve equal timestamps deterministically, independently of peer enumeration.
    // An unversioned legacy record cannot overwrite a versioned decision.
    @Query("UPDATE books SET readingStatus = :status, readingStatusUpdatedAt = :updatedAt WHERE id = :bookId AND :updatedAt > 0 AND (:updatedAt > readingStatusUpdatedAt OR (:updatedAt = readingStatusUpdatedAt AND :status > readingStatus))")
    suspend fun mergeReadingStatus(bookId: String, status: String, updatedAt: Long): Int

    @Query("SELECT * FROM annotations WHERE bookId = :bookId AND deletedAt IS NULL ORDER BY createdAt")
    fun observeAnnotations(bookId: String): Flow<List<AnnotationEntity>>

    @Query("SELECT * FROM annotations WHERE (:trash = 1 AND deletedAt IS NOT NULL OR :trash = 0 AND deletedAt IS NULL) AND (body LIKE '%' || :query || '%' OR quote LIKE '%' || :query || '%') ORDER BY updatedAt DESC")
    fun notebook(query: String, trash: Boolean): Flow<List<AnnotationEntity>>

    @Query("SELECT * FROM annotations WHERE id = :id")
    suspend fun annotation(id: String): AnnotationEntity?

    /** Exact persisted text anchor only: never remove a matching quote elsewhere in a book. */
    @Query("SELECT * FROM annotations WHERE bookId = :bookId AND locator = :locator " +
        "AND quote = :quote AND kind = 'HIGHLIGHT' AND body = '' AND deletedAt IS NULL")
    suspend fun activeHighlightsAt(bookId: String, locator: String, quote: String): List<AnnotationEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAnnotation(note: AnnotationEntity)

    @Update
    suspend fun updateAnnotation(note: AnnotationEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertVersion(version: AnnotationVersionEntity)

    @Query("SELECT * FROM annotation_versions WHERE annotationId = :id ORDER BY savedAt DESC")
    suspend fun versions(id: String): List<AnnotationVersionEntity>

    @Query("SELECT id, bookId, createdAt FROM annotations WHERE deletedAt IS NULL AND createdAt >= :fromMs AND createdAt < :untilMs AND id > :afterId ORDER BY id LIMIT :limit")
    suspend fun noteStampPage(fromMs: Long, untilMs: Long, afterId: String, limit: Int): List<ReadingNoteStamp>

    @Query("SELECT * FROM annotations WHERE deletedAt IS NULL ORDER BY createdAt")
    suspend fun allNotes(): List<AnnotationEntity>
}
