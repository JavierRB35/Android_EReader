package com.javierrb35.bibliotecaia.analytics

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.withTransaction
import com.javierrb35.bibliotecaia.data.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.time.ZoneId

/** Private, disposable query workspace. No schema migration, shared file, or user data mutation.
 * Room pages bound input memory; SQLite orders moved corrections and counts distinct sessions
 * on disk. Only output-sized aggregates survive. The workspace is removed even on cancellation.
 */
internal object ReadingSummary {
    suspend fun load(context: Context, db: AppDatabase, documents: List<CatalogSearchDocument>,
                     scope: ReadingDashboardView.Scope, zone: ZoneId,
                     previous: ReadingDashboardFacts.Window?): ReadingAggregate.Result {
        fun stamp(day: java.time.LocalDate) = day.atStartOfDay(zone).toInstant().toEpochMilli().coerceAtLeast(0)
        val from = stamp(previous?.from ?: scope.window.from)
        val currentFrom = stamp(scope.window.from)
        val until = stamp(scope.window.until)
        val priorUntil = previous?.let { stamp(it.until) } ?: from
        val hashes = scope.dimensions.hashes(documents, scope.book)
        val aggregate = ReadingAggregate(documents, scope, zone, previous)
        val workspace = File.createTempFile("reading-query-", ".sqlite", context.cacheDir)
        var scratch: SQLiteDatabase? = null
        try {
            val sql = SQLiteDatabase.openOrCreateDatabase(workspace, null)
            scratch = sql
            sql.execSQL("PRAGMA cache_size=-1024")
            sql.execSQL("PRAGMA temp_store=FILE")
            sql.execSQL("CREATE TABLE events (id TEXT PRIMARY KEY, session_id TEXT NOT NULL, book_hash TEXT NOT NULL, device_key TEXT NOT NULL, start_ms INTEGER NOT NULL, end_ms INTEGER NOT NULL, modality TEXT NOT NULL, is_current INTEGER NOT NULL, is_prior INTEGER NOT NULL)")
            ReadingAdvanceCoverage.prepare(sql)
            sql.compileStatement("INSERT INTO events VALUES (?,?,?,?,?,?,?,?,?)").use { insert ->
              sql.compileStatement("INSERT INTO advance_ranges VALUES (?,?,?,?,?,?,?,?,?,?,?)").use { advanceInsert ->
                db.withTransaction {
                    EffectiveReadingHistory.visit(db, from, until) { page ->
                        if (page.isNotEmpty()) {
                            sql.beginTransaction()
                            try {
                                for (row in page) {
                                    if ((hashes != null && row.bookHash !in hashes) || row.modality !in scope.mode.values) continue
                                    val current = ReadingHourFilter.intersects(row, currentFrom, until, zone, scope.dimensions.hours)
                                    val prior = previous != null && ReadingHourFilter.intersects(row, from, priorUntil, zone, scope.dimensions.hours)
                                    if (!current && !prior) continue
                                    insert.clearBindings()
                                    insert.bindString(1, row.id); insert.bindString(2, row.sessionId)
                                    insert.bindString(3, row.bookHash); insert.bindString(4, row.deviceKey)
                                    insert.bindLong(5, row.startMs); insert.bindLong(6, row.endMs)
                                    insert.bindString(7, row.modality)
                                    insert.bindLong(8, if (current) 1 else 0); insert.bindLong(9, if (prior) 1 else 0)
                                    insert.executeInsert()
                                    // A traversal is observed at the end of its event, not spread
                                    // across an arbitrary time filter or duplicated across hours.
                                    row.advance?.let { encoded ->
                                        val evidence = ReadingAdvanceEvidence.decode(encoded)
                                        val instant = row.endMs - 1
                                        val hour = java.time.Instant.ofEpochMilli(instant).atZone(zone).hour
                                        val selectedHour = scope.dimensions.hours.isEmpty() || hour in scope.dimensions.hours
                                        val currentAdvance = current && selectedHour && instant >= currentFrom && instant < until
                                        val priorAdvance = prior && selectedHour && instant >= from && instant < priorUntil
                                        if (currentAdvance || priorAdvance) {
                                            advanceInsert.clearBindings()
                                            advanceInsert.bindString(1, row.id); advanceInsert.bindString(2, row.sessionId)
                                            advanceInsert.bindString(3, row.deviceKey); advanceInsert.bindString(4, row.bookHash)
                                            advanceInsert.bindString(5, evidence.sectionKey)
                                            advanceInsert.bindLong(6, evidence.from.toLong()); advanceInsert.bindLong(7, evidence.until.toLong())
                                            advanceInsert.bindLong(8, row.startMs); advanceInsert.bindLong(9, row.endMs)
                                            advanceInsert.bindLong(10, if (currentAdvance) 1 else 0)
                                            advanceInsert.bindLong(11, if (priorAdvance) 1 else 0)
                                            advanceInsert.executeInsert()
                                        }
                                    }
                                }
                                sql.setTransactionSuccessful()
                            } finally { sql.endTransaction() }
                        }
                    }
                    var after = ""
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val notes = db.readingDao().noteStampPage(currentFrom, until, after, 256)
                        if (notes.isEmpty()) break
                        notes.forEach { aggregate.addNote(it.bookId, it.createdAt) }
                        after = notes.last().id
                    }
                }
              }
            }
            val coroutine = currentCoroutineContext()
            coroutine.ensureActive()
            // SQLite temporary sorting uses disk; CursorWindow fetches bounded portions.
            sql.rawQuery("SELECT id, session_id, book_hash, start_ms, end_ms, modality FROM events ORDER BY start_ms, id", null).use { cursor ->
                var count = 0
                while (cursor.moveToNext()) {
                    if (count++ % 256 == 0) coroutine.ensureActive()
                    aggregate.add(ReadingActivityEntity(cursor.getString(0), cursor.getString(1),
                        cursor.getString(2), "query", cursor.getLong(3), cursor.getLong(4), zone.id, cursor.getString(5)))
                }
            }
            fun sessions(column: String): Int {
                require(column == "is_current" || column == "is_prior")
                return sql.compileStatement("SELECT COUNT(DISTINCT session_id) FROM events WHERE " + column + " = 1")
                    .use { Math.toIntExact(it.simpleQueryForLong()) }
            }
            val result = aggregate.finish(sessions("is_current"), if (previous == null) 0 else sessions("is_prior"))
            // Legacy histories and listening-only filters avoid the spatial sweep entirely.
            if (sql.compileStatement("SELECT EXISTS(SELECT 1 FROM advance_ranges)")
                    .use { it.simpleQueryForLong() } == 0L) return result
            ReadingAdvanceCoverage.sessionBounds(sql)
            val advance = ReadingAdvanceCoverage.calculate(sql, false, coroutine)
            val priorAdvance = if (previous == null) null else ReadingAdvanceCoverage.calculate(sql, true, coroutine)
            val sample = if (advance == null) null else ReadingAdvanceCoverage.rateSampleMs(
                sql, false, currentFrom, until, zone, scope.dimensions.hours, coroutine)
            val priorSample = if (priorAdvance == null) null else ReadingAdvanceCoverage.rateSampleMs(
                sql, true, from, priorUntil, zone, scope.dimensions.hours, coroutine)
            return result.copy(current = result.current.copy(advanceUnits = advance?.unique,
                repeatedUnits = advance?.repeated, advanceRateSampleMs = sample), previous = result.previous?.copy(
                advanceUnits = priorAdvance?.unique, repeatedUnits = priorAdvance?.repeated,
                advanceRateSampleMs = priorSample))
        } finally {
            scratch?.close()
            SQLiteDatabase.deleteDatabase(workspace)
        }
    }

    suspend fun facts(context: Context, db: AppDatabase, window: ReadingDashboardFacts.Window,
                      zone: ZoneId): ReadingDashboardFacts.Facts =
        load(context, db, emptyList(), ReadingDashboardView.Scope(window, null, ReadingDashboardView.Mode.READING), zone, null).current
}
