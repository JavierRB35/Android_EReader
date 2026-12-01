package com.javierrb35.bibliotecaia.analytics

import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.CoroutineContext

/** Spatial sweep in the existing disposable SQLite workspace. No event-sized
 * in-memory set. Each section/engine has independent UTF-16 coordinates.
 * Repetition requires disjoint observations on one device or disjoint recorded
 * sessions; simultaneously active devices cannot multiply covered text. */
internal object ReadingAdvanceCoverage {
    data class Result(val unique: Long, val repeated: Long)

    fun prepare(sql: SQLiteDatabase) {
        sql.execSQL("CREATE TABLE advance_ranges (id TEXT PRIMARY KEY, session_id TEXT NOT NULL, device_key TEXT NOT NULL, book_hash TEXT NOT NULL, section_key TEXT NOT NULL, lo INTEGER NOT NULL, hi INTEGER NOT NULL, start_ms INTEGER NOT NULL, end_ms INTEGER NOT NULL, is_current INTEGER NOT NULL, is_prior INTEGER NOT NULL)")
        sql.execSQL("CREATE TABLE advance_active (id TEXT PRIMARY KEY, device_key TEXT NOT NULL, start_ms INTEGER NOT NULL, end_ms INTEGER NOT NULL, session_start INTEGER NOT NULL, session_end INTEGER NOT NULL)")
        sql.execSQL("CREATE INDEX advance_active_device ON advance_active(device_key, start_ms, end_ms)")
        sql.execSQL("CREATE INDEX advance_active_session_start ON advance_active(session_start)")
        sql.execSQL("CREATE INDEX advance_active_session_end ON advance_active(session_end)")
    }

    fun sessionBounds(sql: SQLiteDatabase) {
        sql.execSQL("CREATE TABLE advance_sessions AS SELECT device_key,session_id,MIN(start_ms) AS session_start,MAX(end_ms) AS session_end FROM events GROUP BY device_key,session_id")
        sql.execSQL("CREATE UNIQUE INDEX advance_session_key ON advance_sessions(device_key,session_id)")
    }

    /** Rate denominator uses only complete, unambiguous traversal observations.
     * A range is attributed to the end of its event for coverage, but clipping
     * that event for rate would inflate the numerator relative to its duration.
     * Concurrent ranges cannot be attributed to one reader; withhold the rate
     * instead of estimating it. Scan the existing disk table, never retain rows.
     */
    fun rateSampleMs(sql: SQLiteDatabase, prior: Boolean, from: Long, until: Long,
                     zone: java.time.ZoneId, hours: Set<Int>, context: CoroutineContext): Long? {
        val scope = if (prior) "is_prior" else "is_current"
        var lastEnd = -1L
        var total = 0L
        sql.rawQuery("SELECT start_ms,end_ms FROM advance_ranges WHERE " + scope +
            "=1 ORDER BY start_ms,end_ms,id", null).use { cursor ->
            while (cursor.moveToNext()) {
                context.ensureActive()
                val start = cursor.getLong(0)
                val end = cursor.getLong(1)
                if (start < from || end > until || start < lastEnd ||
                    (hours.isNotEmpty() && ReadingHourFilter.slices(start, end, zone).any { it.hour !in hours }))
                    return null
                total = Math.addExact(total, end - start)
                lastEnd = end
            }
        }
        return total.takeIf { it > 0L }
    }

    fun calculate(sql: SQLiteDatabase, prior: Boolean, context: CoroutineContext): Result? {
        val scope = if (prior) "is_prior" else "is_current"
        val base = " FROM advance_ranges r JOIN advance_sessions s ON r.device_key=s.device_key AND r.session_id=s.session_id WHERE r." + scope + "=1"
        val columns = "r.book_hash AS book_hash,r.section_key AS section_key,r.id AS id,r.device_key AS device_key,r.start_ms AS start_ms,r.end_ms AS end_ms,s.session_start AS session_start,s.session_end AS session_end,"
        val query = "SELECT " + columns + "r.lo AS position,1 AS delta" + base +
            " UNION ALL SELECT " + columns + "r.hi AS position,-1 AS delta" + base +
            " ORDER BY book_hash,section_key,position,delta,id"
        sql.execSQL("DELETE FROM advance_active")
        var count = 0
        var rows = 0L
        var unique = 0L
        var repeated = 0L
        var book: String? = null
        var section: String? = null
        var previous = 0L
        val repeatQuery = "SELECT CASE WHEN " +
            "(SELECT session_end FROM advance_active ORDER BY session_end LIMIT 1) <= " +
            "(SELECT session_start FROM advance_active ORDER BY session_start DESC LIMIT 1) " +
            "OR EXISTS(SELECT 1 FROM advance_active GROUP BY device_key HAVING MIN(end_ms)<=MAX(start_ms)) " +
            "THEN 1 ELSE 0 END"
        sql.beginTransaction()
        try {
            sql.compileStatement("INSERT INTO advance_active VALUES (?,?,?,?,?,?)").use { insert ->
                sql.compileStatement("DELETE FROM advance_active WHERE id=?").use { remove ->
                    sql.compileStatement(repeatQuery).use { repeat ->
                        sql.rawQuery(query, null).use { cursor ->
                            while (cursor.moveToNext()) {
                                if (rows++ % 256 == 0L) context.ensureActive()
                                val b = cursor.getString(0)
                                val s = cursor.getString(1)
                                val at = cursor.getLong(8)
                                if (b != book || s != section) {
                                    check(count == 0)
                                    book = b; section = s; previous = at
                                }
                                check(at >= previous)
                                if (at > previous && count > 0) {
                                    val span = at - previous
                                    unique = Math.addExact(unique, span)
                                    if (count > 1 && repeat.simpleQueryForLong() == 1L)
                                        repeated = Math.addExact(repeated, span)
                                }
                                previous = at
                                val id = cursor.getString(2)
                                if (cursor.getInt(9) == 1) {
                                    insert.clearBindings()
                                    insert.bindString(1, id); insert.bindString(2, cursor.getString(3))
                                    for (i in 4..7) insert.bindLong(i - 1, cursor.getLong(i))
                                    insert.executeInsert()
                                    count++
                                } else {
                                    remove.bindString(1, id)
                                    check(remove.executeUpdateDelete() == 1)
                                    count--
                                    check(count >= 0)
                                }
                            }
                        }
                    }
                }
            }
            check(count == 0)
            sql.setTransactionSuccessful()
        } finally { sql.endTransaction() }
        return if (rows == 0L) null else Result(unique, repeated)
    }
}
