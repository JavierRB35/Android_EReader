package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.*
import com.javierrb35.bibliotecaia.backup.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class ReadingGoalSyncTest {
    private val day = LocalDate.of(2026, 11, 30)
    private fun record(rev: Long, writer: String, deleted: Boolean = false) =
        ReadingAnalyticsEdit("goal", "GOAL", ReadingGoalSettings(300, day, day.plusDays(7), 150,
            setOf(day.minusWeeks(1)), deleted).encode(), rev, writer)
    @Test fun deterministicMergeAndTombstoneDoNotResurrectGoal() {
        val a = record(1, "a")
        val b = record(1, "b")
        val deleted = record(2, "a", true)
        assertEquals(b, ReadingAnalyticsEdit.newest(a, b))
        assertEquals(b, ReadingAnalyticsEdit.newest(b, a))
        assertEquals(deleted, ReadingAnalyticsEdit.newest(deleted, b))
        assertTrue(ReadingGoalSettings.decode(deleted.payload).deleted)
        assertThrows(IllegalArgumentException::class.java) {
            ReadingAnalyticsEdit.newest(a, record(1, "a", true))
        }
    }
    @Test fun optionalSnapshotRoundTrip() {
        val edits = listOf(record(1, "a"))
        val snap = LibrarySnapshot(books = emptyList(), categories = emptyList(), tags = emptyList(),
            collections = emptyList(), bookCategories = emptyList(), bookTags = emptyList(),
            collectionBooks = emptyList(), annotations = emptyList(), versions = emptyList(), positions = emptyList(),
            analyticsEdits = edits)
        assertEquals(edits, BackupCodec.fromJson(BackupCodec.toJson(snap, "test", 0)).analyticsEdits)
        assertTrue(BackupCodec.fromJson(BackupCodec.toJson(snap.copy(analyticsEdits = emptyList()), "test", 0)).analyticsEdits.isEmpty())
    }
}
