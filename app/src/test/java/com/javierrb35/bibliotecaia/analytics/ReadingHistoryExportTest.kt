package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.ReadingActivityEntity
import java.io.StringWriter
import java.io.Writer
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReadingHistoryExportTest {
    private val row = ReadingActivityEntity("=1+1", "session", "a".repeat(64),
        "device", 1000, 2000, "Europe/Madrid", "VISUAL_ESTIMATED")

    @Test fun csvProtectsFormulaAndDeduplicates() {
        val out = StringWriter()
        ReadingHistoryExport.csv(listOf(row, row), out)
        assertTrue(out.toString().contains("\"'=1+1\""))
        assertEquals(2, out.toString().trimEnd().lines().size)
    }

    @Test fun jsonPreservesIdentityAndNumericTimes() {
        val out = StringWriter()
        ReadingHistoryExport.json(listOf(row), out)
        val root = JSONObject(out.toString())
        assertEquals("observed_events_only", root.getString("coverage"))
        val event = root.getJSONArray("events").getJSONObject(0)
        assertEquals(row.id, event.getString("id"))
        assertEquals(1000L, event.getLong("start_utc_ms"))
    }

    @Test fun exportPreservesAdvanceAndExplicitUnknown() {
        val evidence = com.javierrb35.bibliotecaia.data.ReadingAdvanceEvidence("b".repeat(64), 1, 100).encode()
        val out = StringWriter()
        ReadingHistoryExport.json(listOf(row, row.copy(id = "observed", advance = evidence)), out)
        val events = JSONObject(out.toString()).getJSONArray("events")
        assertTrue(events.getJSONObject(0).isNull("advance"))
        assertEquals(evidence, events.getJSONObject(1).getString("advance"))
    }

    @Test fun conflictFailsBeforeWriting() {
        val out = StringWriter()
        assertThrows(IllegalArgumentException::class.java) {
            ReadingHistoryExport.csv(listOf(row, row.copy(endMs = 3000)), out)
        }
        assertEquals("", out.toString())
    }

    @Test fun pagedOutputMatchesLegacyWithTiesFiltersAndEscaping() = runBlocking {
        val rows = (0 until 4103).map { i ->
            row.copy(id = "event-%05d".format(i), startMs = 1000L + i / 9,
                endMs = 3000L + i / 9, deviceKey = "device,\"quoted\"\n",
                modality = if (i % 3 == 0) "LISTENING" else "VISUAL_ESTIMATED")
        }
        for (json in listOf(false, true)) {
            val expected = StringWriter()
            val selected = rows.filter { it.modality == "LISTENING" }
            if (json) ReadingHistoryExport.json(selected, expected) else ReadingHistoryExport.csv(selected, expected)
            val actual = StringWriter()
            val count = ReadingHistoryExport.paged(actual, json, pageSize = 127,
                select = { it.modality == "LISTENING" }) { start, id, limit ->
                rows.filter { it.startMs > start || (it.startMs == start && it.id > id) }.take(limit)
            }
            assertEquals(selected.size.toLong(), count)
            assertEquals(expected.toString(), actual.toString())
        }
    }

    @Test fun largeHistoryWritesEachPageBeforeFetchingTheNext() = runBlocking {
        val size = 250_003
        var emitted = 0
        var lines = 0
        var largestPage = 0
        val output = object : Writer() {
            override fun write(chars: CharArray, offset: Int, length: Int) {
                for (i in offset until offset + length) if (chars[i] == '\n') lines++
            }
            override fun flush() {}
            override fun close() {}
        }
        val count = ReadingHistoryExport.paged(output, false, pageSize = 257) { _, _, limit ->
            // A collecting implementation fails here even without measuring a flaky JVM heap.
            assertEquals(emitted + 1, lines)
            val end = minOf(size, emitted + limit)
            val page = (emitted until end).map { i ->
                row.copy(id = "event-$i", startMs = i.toLong(), endMs = i + 1L)
            }
            largestPage = maxOf(largestPage, page.size)
            emitted = end
            page
        }
        assertEquals(size.toLong(), count)
        assertEquals(size + 1, lines)
        assertEquals(257, largestPage)
    }

    @Test fun writeFailureStopsBeforeFetchingAnotherPage() = runBlocking {
        var requests = 0
        val output = object : Writer() {
            override fun write(chars: CharArray, offset: Int, length: Int) {
                if (requests > 0) throw IOException("Destination unavailable")
            }
            override fun flush() {}
            override fun close() {}
        }
        try {
            ReadingHistoryExport.paged(output, true) { _, _, _ -> requests++; listOf(row) }
            fail("Write failure must propagate")
        } catch (_: IOException) { assertEquals(1, requests) }
    }
}
