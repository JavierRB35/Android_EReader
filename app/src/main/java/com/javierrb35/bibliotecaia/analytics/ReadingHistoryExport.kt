package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.ReadingActivityEntity
import org.json.JSONObject
import java.io.Writer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** AN-012: portable, lossless event export. No credentials, paths or network. */
object ReadingHistoryExport {
    private val columns = listOf("id", "session_id", "book_sha256", "device_key",
        "start_utc_ms", "end_utc_ms", "zone_id", "modality", "advance")

    private fun ordered(events: List<ReadingActivityEntity>): List<ReadingActivityEntity> {
        val unique = linkedMapOf<String, ReadingActivityEntity>()
        for (event in events) {
            event.validate()
            val old = unique.putIfAbsent(event.id, event)
            require(old == null || old == event) { "Conflicting reading event ID" }
        }
        return unique.values.sortedWith(compareBy({ it.startMs }, { it.id }))
    }

    private fun values(e: ReadingActivityEntity): List<Any> = listOf(e.id, e.sessionId,
        e.bookHash, e.deviceKey, e.startMs, e.endMs, e.zoneId, e.modality, e.advance ?: JSONObject.NULL)

    // Spreadsheet formula injection protection for imported text. JSON remains lossless.
    private fun csvCell(value: Any): String {
        var raw = if (value == JSONObject.NULL) "" else value.toString()
        if (value is String && (raw.trimStart().firstOrNull() in listOf('=', '+', '-', '@') ||
                raw.firstOrNull() in listOf('\t', '\r', '\n'))) raw = "'" + raw
        return "\"" + raw.replace("\"", "\"\"") + "\""
    }

    fun csv(events: List<ReadingActivityEntity>, output: Writer) {
        val rows = ordered(events)
        output.write(columns.joinToString(",") + "\r\n")
        for (event in rows) output.write(values(event).joinToString(",") { csvCell(it) } + "\r\n")
    }

    fun json(events: List<ReadingActivityEntity>, output: Writer) {
        val rows = ordered(events)
        output.write("{\"schema\":\"bibliotecaai-reading-events-v2\",\"coverage\":\"observed_events_only\",\"events\":[")
        rows.forEachIndexed { index, event ->
            if (index != 0) output.write(",")
            val obj = JSONObject()
            columns.zip(values(event)).forEach { (key, value) -> obj.put(key, value) }
            output.write(obj.toString())
        }
        output.write("]}")
    }

    /**
     * Streams a Room keyset snapshot without retaining the history or an ID set.
     * The source MUST enforce unique IDs and ORDER BY startMs, id (rangePage).
     * Unlike the list API, an arbitrary unvalidated import is not a valid source.
     * A thrown write/read/cancellation leaves the destination incomplete, never successful.
     */
    internal suspend fun paged(output: Writer, json: Boolean, pageSize: Int = 2048,
        select: (ReadingActivityEntity) -> Boolean = { true },
        loadPage: suspend (Long, String, Int) -> List<ReadingActivityEntity>): Long {
        require(pageSize in 1..2048)
        var afterStart = -1L
        var afterId = ""
        var count = 0L
        if (json) output.write("{\"schema\":\"bibliotecaai-reading-events-v2\",\"coverage\":\"observed_events_only\",\"events\":[")
        else output.write(columns.joinToString(",") + "\r\n")
        while (true) {
            currentCoroutineContext().ensureActive()
            val page = loadPage(afterStart, afterId, pageSize)
            require(page.size <= pageSize) { "History page exceeds requested bound" }
            if (page.isEmpty()) break
            for (event in page) {
                currentCoroutineContext().ensureActive()
                event.validate()
                require(event.startMs >= afterStart &&
                    (event.startMs != afterStart || event.id != afterId)) { "History cursor did not advance" }
                afterStart = event.startMs
                afterId = event.id
                if (!select(event)) continue
                if (json) {
                    if (count > 0) output.write(",")
                    val obj = JSONObject()
                    columns.zip(values(event)).forEach { (key, value) -> obj.put(key, value) }
                    output.write(obj.toString())
                } else output.write(values(event).joinToString(",") { csvCell(it) } + "\r\n")
                count++
            }
        }
        if (json) output.write("]}")
        return count
    }
}
