package com.javierrb35.bibliotecaia.backup

import com.javierrb35.bibliotecaia.data.ReadingActivityEntity
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReadingHistoryCodecTest {
    private fun row(id: String, start: Long = 1000L) = ReadingActivityEntity(
        id, "session", "a".repeat(64), "device", start, start + 1000,
        "Europe/Madrid", "VISUAL_ESTIMATED")
    private fun snapshot(events: List<ReadingActivityEntity> = emptyList()) = LibrarySnapshot(
        books = emptyList(), categories = emptyList(), tags = emptyList(), collections = emptyList(),
        bookCategories = emptyList(), bookTags = emptyList(), collectionBooks = emptyList(),
        annotations = emptyList(), versions = emptyList(), positions = emptyList(), readingActivity = events)

    @Test fun legacyAndCanonicalRoundTrip() {
        val rows = listOf(row("b", 2000), row("a"))
        val json = BackupCodec.toJson(snapshot(rows), "test", 0)
        assertEquals(rows.reversed(), BackupCodec.fromJson(json).readingActivity)
        assertEquals(json, BackupCodec.toJson(snapshot(rows.reversed()), "test", 0))
        assertTrue(BackupCodec.fromJson(BackupCodec.toJson(snapshot(), "test", 0)).readingActivity.isEmpty())
        assertEquals(2, JSONObject(json).getJSONObject("manifest").getJSONObject("counts").getInt("readingActivity"))
    }

    @Test fun advanceRoundTripsMixedWithLegacyAndConflictsFailClosed() {
        val old = row("old")
        val evidence = com.javierrb35.bibliotecaia.data.ReadingAdvanceEvidence("b".repeat(64), 100, 200).encode()
        val observed = row("new", 2000).copy(advance = evidence)
        val legacy = ReadingHistoryCodec.encode(listOf(old))
        assertEquals("gzip-tuples-v1", legacy.getString("encoding"))
        assertEquals(listOf(old), ReadingHistoryCodec.decode(legacy, 1))
        val encoded = ReadingHistoryCodec.encode(listOf(old, observed))
        assertEquals("gzip-tuples-v2", encoded.getString("encoding"))
        assertEquals(listOf(old, observed), ReadingHistoryCodec.decode(encoded, 2))
        assertThrows(IllegalArgumentException::class.java) {
            ReadingHistoryCodec.union(listOf(observed), listOf(observed.copy(advance = null)))
        }
    }

    @Test fun missingAndCorruptSectionsFailClosed() {
        val json = BackupCodec.toJson(snapshot(listOf(row("a"))), "test", 0)
        val missing = JSONObject(json).apply { remove("readingActivity") }
        assertThrows(IllegalArgumentException::class.java) { BackupCodec.fromJson(missing.toString()) }
        val wrongCount = JSONObject(json).apply {
            getJSONObject("manifest").getJSONObject("counts").put("readingActivity", 2)
        }
        assertThrows(IllegalArgumentException::class.java) { BackupCodec.fromJson(wrongCount.toString()) }
        val corrupt = JSONObject(json).apply { getJSONObject("readingActivity").put("data", "not-gzip") }
        assertThrows(IllegalArgumentException::class.java) { BackupCodec.fromJson(corrupt.toString()) }
    }

    @Test fun unionDoesNotOverwriteOrDuplicate() {
        val a = row("a")
        assertEquals(listOf(a, row("b", 2000)), ReadingHistoryCodec.union(listOf(a), listOf(a, row("b", 2000))))
        assertThrows(IllegalArgumentException::class.java) {
            ReadingHistoryCodec.union(listOf(a), listOf(a.copy(endMs = 3000)))
        }
    }

    @Test fun compactEncodingForLongSequentialSessions() {
        val rows = (0 until 20_000).map { n -> row("session:" + n, 10_000L * n) }
        val packed = ReadingHistoryCodec.encode(rows)
        assertTrue(packed.getString("data").length < 700_000)
        assertEquals(rows, ReadingHistoryCodec.decode(packed, rows.size))
    }
}
