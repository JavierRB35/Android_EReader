package com.javierrb35.bibliotecaia.data

import org.json.JSONObject
import java.time.LocalDate

/** Historical testimony is not a measured event. Unknown fields remain null,
 * and even a known date without a measured interval never contributes minutes.
 * [date] is the day the reading ended; [started] (optional, added with the book's
 * reading log) is the day it began. A reading with [started] and no [date] is
 * still in progress. Several records per book represent re-readings. */
data class HistoricalReading(val key: String, val bookHash: String, val date: LocalDate?,
                             val note: String, val deleted: Boolean = false,
                             val started: LocalDate? = null) {
    init {
        require(key.matches(Regex("[a-f0-9-]{36}")) && bookHash.matches(Regex("[a-f0-9]{64}")))
        require(note.length <= 4000 && (deleted || date != null || started != null || note.isNotBlank()))
        require(started == null || date == null || !started.isAfter(date)) { "La lectura no puede terminar antes de empezar." }
    }
    val inProgress get() = !deleted && started != null && date == null
    val id get() = "historical:$key"
    /** A dated recollection is separate from the measured history horizon. */
    fun visibleIn(hashes: Set<String>?, from: LocalDate, until: LocalDate, allDates: Boolean = false): Boolean =
        !deleted && (hashes == null || bookHash in hashes) &&
            (allDates || date == null || (date >= from && date < until))
    fun encode() = JSONObject().put("key", key).put("book", bookHash)
        .put("date", date?.toString() ?: JSONObject.NULL).put("note", note).put("deleted", deleted)
        .apply { if (started != null) put("started", started.toString()) }.toString()
    companion object {
        fun decode(raw: String): HistoricalReading {
            val o = JSONObject(raw)
            return HistoricalReading(o.getString("key"), o.getString("book"),
                if (o.isNull("date")) null else LocalDate.parse(o.getString("date")),
                o.getString("note"), o.getBoolean("deleted"),
                if (o.isNull("started")) null else LocalDate.parse(o.getString("started")))
        }
    }
}
