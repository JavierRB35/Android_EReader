package com.javierrb35.bibliotecaia.data

import org.json.JSONObject

/** Explicit user-authored relation between editions (content identity, not local UUID).
 * Independent from annotation relations owned by Conocimiento #152. */
data class ReadingBookRelation(val first: String, val second: String, val note: String, val deleted: Boolean = false) {
    init {
        require(first.matches(Regex("[a-f0-9]{64}")) && second.matches(Regex("[a-f0-9]{64}")) && first < second)
        require(note.length <= 2000 && (deleted || note.isNotBlank()))
    }
    val id: String get() = "relation:$first:$second"
    fun encode() = JSONObject().put("first", first).put("second", second).put("note", note).put("deleted", deleted).toString()
    companion object {
        fun between(a: String, b: String, note: String) = ReadingBookRelation(minOf(a,b), maxOf(a,b), note.trim())
        fun decode(payload: String): ReadingBookRelation {
            val o = JSONObject(payload)
            return ReadingBookRelation(o.getString("first"), o.getString("second"), o.getString("note"), o.getBoolean("deleted"))
        }
    }
}
