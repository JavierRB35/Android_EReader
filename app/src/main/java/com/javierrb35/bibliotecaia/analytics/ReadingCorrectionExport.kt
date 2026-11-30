package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.ReadingActivityCorrection
import com.javierrb35.bibliotecaia.data.ReadingActivityEntity
import com.javierrb35.bibliotecaia.data.ReadingAnalyticsEdit
import java.io.Writer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

/** Separate portable correction document: raw evidence is never overwritten. */
internal object ReadingCorrectionExport {
    class MissingOriginal : IllegalStateException()
    fun matches(original: ReadingActivityEntity, edit: ReadingAnalyticsEdit, from: Long, until: Long,
                select: (ReadingActivityEntity) -> Boolean): Boolean {
        require(from >= 0 && until >= from)
        edit.validate()
        require(edit.kind == "CORRECTION" && edit.id == "event:" + original.id)
        fun included(event: ReadingActivityEntity) =
            event.startMs < until && event.endMs > from && select(event)
        return included(original) ||
            ReadingActivityCorrection.decode(edit.payload).apply(original)?.let(::included) == true
    }

    suspend fun paged(output: Writer, from: Long, until: Long, pageSize: Int = 256,
        filters: JSONObject = JSONObject(),
        select: (ReadingActivityEntity) -> Boolean = { true },
        loadOriginal: suspend (String) -> ReadingActivityEntity?,
        loadPage: suspend (String, Int) -> List<ReadingAnalyticsEdit>): Long {
        require(from >= 0 && until >= from && pageSize in 1..2048)
        output.write("{\"schema\":\"bibliotecaai-reading-corrections-v2\",\"scope\":")
        output.write(JSONObject().put("from_utc_ms", from).put("until_utc_ms", until)
            .put("membership", "original_or_corrected_event_matches_filters").put("filters", filters).toString())
        output.write(",\"corrections\":[")
        var after = ""
        var count = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val edits = loadPage(after, pageSize)
            require(edits.size <= pageSize)
            if (edits.isEmpty()) break
            for (edit in edits) {
                currentCoroutineContext().ensureActive()
                edit.validate()
                require(edit.kind == "CORRECTION" && edit.id != after) { "Correction cursor did not advance" }
                after = edit.id
                // A partial synchronization cannot silently become a complete export.
                val original = loadOriginal(edit.id.removePrefix("event:")) ?: throw MissingOriginal()
                original.validate()
                if (!matches(original, edit, from, until, select)) continue
                if (count > 0) output.write(",")
                val raw = JSONObject().put("id", original.id).put("session_id", original.sessionId)
                    .put("book_sha256", original.bookHash).put("device_key", original.deviceKey)
                    .put("start_utc_ms", original.startMs).put("end_utc_ms", original.endMs)
                    .put("zone_id", original.zoneId).put("modality", original.modality)
                    .put("advance", original.advance ?: JSONObject.NULL)
                output.write(JSONObject().put("id", edit.id).put("kind", edit.kind)
                    .put("revision", edit.revision).put("writer", edit.writer)
                    .put("correction", JSONObject(edit.payload)).put("original", raw).toString())
                count++
            }
        }
        output.write("]}")
        return count
    }
}
