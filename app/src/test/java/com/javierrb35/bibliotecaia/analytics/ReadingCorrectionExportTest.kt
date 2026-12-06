package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.*
import java.io.StringWriter
import java.io.Writer
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReadingCorrectionExportTest {
    private fun original(id: String, start: Long = 1000) = ReadingActivityEntity(
        id, "session", "a".repeat(64), "device", start, start + 1000, "UTC", "VISUAL_ESTIMATED")
    private fun edit(event: ReadingActivityEntity, correction: ReadingActivityCorrection) =
        ReadingAnalyticsEdit("event:" + event.id, "CORRECTION", correction.encode(), 1234, "writer")

    @Test fun filteredExportRetainsRawEvidenceRevisionAndEveryCorrectionAction() = runBlocking {
        val raw = listOf(original("a", 5000), original("b"), original("c"), original("d", 5000))
        val edits = listOf(
            edit(raw[0], ReadingActivityCorrection(ReadingActivityCorrection.Action.REPLACE, 1200, 1800, "UTC")),
            edit(raw[1], ReadingActivityCorrection(ReadingActivityCorrection.Action.EXCLUDE)),
            edit(raw[2], ReadingActivityCorrection(ReadingActivityCorrection.Action.RESTORE)),
            edit(raw[3], ReadingActivityCorrection(ReadingActivityCorrection.Action.RESTORE)))
        val out = StringWriter()
        val count = ReadingCorrectionExport.paged(out, 1000, 2000, pageSize = 1,
            loadOriginal = { id -> raw.single { it.id == id } }) { after, limit ->
            edits.filter { it.id > after }.take(limit)
        }
        assertEquals(3L, count)
        val doc = JSONObject(out.toString())
        assertEquals("bibliotecaai-reading-corrections-v2", doc.getString("schema"))
        val exported = doc.getJSONArray("corrections")
        assertEquals(5000L, exported.getJSONObject(0).getJSONObject("original").getLong("start_utc_ms"))
        assertEquals(1200L, exported.getJSONObject(0).getJSONObject("correction").getLong("startMs"))
        assertEquals(1234L, exported.getJSONObject(0).getLong("revision"))
        assertEquals("writer", exported.getJSONObject(0).getString("writer"))
        assertEquals(listOf("REPLACE", "EXCLUDE", "RESTORE"),
            (0 until exported.length()).map { exported.getJSONObject(it).getJSONObject("correction").getString("action") })
        assertEquals(5000L, raw[0].startMs)
    }

    @Test fun movedOutOfPeriodAndIntoManualModeRemainTraceableButOtherBooksDoNot() {
        val raw = original("a")
        val move = edit(raw, ReadingActivityCorrection(ReadingActivityCorrection.Action.REPLACE, 9000, 10000, "UTC"))
        assertTrue(ReadingCorrectionExport.matches(raw, move, 1000, 2000) { it.modality == "VISUAL_ESTIMATED" })
        assertTrue(ReadingCorrectionExport.matches(raw, move, 9000, 10000) { it.modality == "MANUAL" })
        assertFalse(ReadingCorrectionExport.matches(raw, move, 9000, 10000) { it.bookHash == "b".repeat(64) })
        assertFalse(ReadingCorrectionExport.matches(raw, move, 2000, 9000) { true })
    }

    @Test fun missingEvidenceAndWriteFailureCannotBeReportedAsSuccess() = runBlocking {
        val raw = original("a")
        val correction = edit(raw, ReadingActivityCorrection(ReadingActivityCorrection.Action.EXCLUDE))
        try {
            ReadingCorrectionExport.paged(StringWriter(), 0, 10000, loadOriginal = { null }) { _, _ -> listOf(correction) }
            fail("Missing evidence must abort")
        } catch (_: ReadingCorrectionExport.MissingOriginal) { }
        var loaded = false
        val broken = object : Writer() {
            override fun write(chars: CharArray, offset: Int, length: Int) { throw IOException("destination") }
            override fun flush() {}
            override fun close() {}
        }
        try {
            ReadingCorrectionExport.paged(broken, 0, 10000, loadOriginal = { raw }) { _, _ ->
                loaded = true; listOf(correction)
            }
            fail("Destination failure must propagate")
        } catch (_: IOException) { }
        assertFalse(loaded)
    }

    @Test fun keysetPagesAreWrittenBeforeTheNextFetch() = runBlocking {
        var fetched = 0
        var written = 0L
        val output = object : Writer() {
            override fun write(chars: CharArray, offset: Int, length: Int) { written += length }
            override fun flush() {}
            override fun close() {}
        }
        var lastWritten = 0L
        val count = ReadingCorrectionExport.paged(output, 0, 10000, pageSize = 31,
            loadOriginal = { original(it) }) { after, limit ->
            assertTrue("Previous page must be flushed to the Writer before loading another", written > lastWritten)
            lastWritten = written
            val start = if (after.isEmpty()) 0 else after.removePrefix("event:").toInt() + 1
            val page = (start until minOf(start + limit, 10_003)).map { i ->
                edit(original("%05d".format(i)), ReadingActivityCorrection(ReadingActivityCorrection.Action.RESTORE))
            }
            fetched += page.size
            page
        }
        assertEquals(10_003, fetched)
        assertEquals(10_003L, count)
    }
}
