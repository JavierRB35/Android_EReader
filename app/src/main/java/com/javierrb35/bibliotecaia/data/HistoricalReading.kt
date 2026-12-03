package com.javierrb35.bibliotecaia.data

import org.json.JSONObject
import java.time.LocalDate

/** Historical testimony is not a measured event. Unknown fields remain null,
 * and even a known date without a measured interval never contributes minutes. */
data class HistoricalReading(val key: String, val bookHash: String, val date: LocalDate?,
                             val note: String, val deleted: Boolean = false) {
    init {
        require(key.matches(Regex("[a-f0-9-]{36}")) && bookHash.matches(Regex("[a-f0-9]{64}")))
        require(note.length <= 4000 && (deleted || date != null || note.isNotBlank()))
    }
    val id get() = "historical:$key"
    /** A dated recollection is separate from the measured history horizon. */
    fun visibleIn(hashes: Set<String>?, from: LocalDate, until: LocalDate, allDates: Boolean = false): Boolean =
        !deleted && (hashes == null || bookHash in hashes) &&
            (allDates || date == null || (date >= from && date < until))
    fun encode() = JSONObject().put("key", key).put("book", bookHash)
        .put("date", date?.toString() ?: JSONObject.NULL).put("note", note).put("deleted", deleted).toString()
    companion object {
        fun decode(raw: String): HistoricalReading {
            val o = JSONObject(raw)
            return HistoricalReading(o.getString("key"), o.getString("book"),
                if (o.isNull("date")) null else LocalDate.parse(o.getString("date")),
                o.getString("note"), o.getBoolean("deleted"))
        }
    }
}
