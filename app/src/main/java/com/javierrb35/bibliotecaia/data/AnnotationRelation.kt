package com.javierrb35.bibliotecaia.data

import org.json.JSONObject
import java.security.MessageDigest

/** One canonical undirected link between persistent annotation IDs. Soft deletion
 * of an annotation hides the link in normal UI; it does not destroy the link. */
data class AnnotationRelation(val first: String, val second: String, val reason: String, val deleted: Boolean = false) {
    init {
        require(first.isNotBlank() && second.isNotBlank() && first.length <= 256 && second.length <= 256 && first < second)
        require(reason.length <= 2000 && (deleted || reason.isNotBlank()))
    }
    val id: String get() {
        val key = JSONObject().put("a", first).put("b", second).toString()
        return "annotation-relation:" + MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
    fun visible(activeIds: Set<String>) = !deleted && first in activeIds && second in activeIds
    fun encode() = JSONObject().put("first",first).put("second",second).put("reason",reason).put("deleted",deleted).toString()
    companion object {
        fun between(a:String,b:String,reason:String) = AnnotationRelation(minOf(a,b),maxOf(a,b),reason.trim())
        fun decode(raw:String): AnnotationRelation {
            val o=JSONObject(raw)
            return AnnotationRelation(o.getString("first"),o.getString("second"),o.getString("reason"),o.getBoolean("deleted"))
        }
    }
}
