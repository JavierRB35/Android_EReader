package com.javierrb35.bibliotecaia.data

import org.json.JSONObject
import java.time.ZoneId

/** Correction overlay retains immutable evidence even when excluded or replaced.
 * RESTORE cancels an earlier correction, including across offline peers. */
data class ReadingActivityCorrection(val action: Action, val startMs: Long? = null,
                                     val endMs: Long? = null, val zoneId: String? = null) {
    enum class Action { REPLACE, EXCLUDE, RESTORE }
    init {
        if (action == Action.REPLACE) {
            require(startMs != null && endMs != null && zoneId != null &&
                startMs >= 0 && endMs > startMs && endMs - startMs <= 86_400_000)
            ZoneId.of(zoneId)
        } else require(startMs == null && endMs == null && zoneId == null)
    }
    fun encode() = JSONObject().put("action", action.name)
        .put("startMs", startMs ?: JSONObject.NULL).put("endMs", endMs ?: JSONObject.NULL)
        .put("zoneId", zoneId ?: JSONObject.NULL).toString()
    fun apply(original: ReadingActivityEntity): ReadingActivityEntity? = when (action) {
        Action.RESTORE -> original
        Action.EXCLUDE -> null
        Action.REPLACE -> original.copy(startMs = requireNotNull(startMs), endMs = requireNotNull(endMs),
            zoneId = requireNotNull(zoneId), modality = "MANUAL", advance = null)
    }
    companion object {
        fun decode(payload: String): ReadingActivityCorrection {
            val o = JSONObject(payload)
            return ReadingActivityCorrection(Action.valueOf(o.getString("action")),
                if (o.isNull("startMs")) null else o.getLong("startMs"),
                if (o.isNull("endMs")) null else o.getLong("endMs"),
                if (o.isNull("zoneId")) null else o.getString("zoneId"))
        }
    }
}
