package com.javierrb35.bibliotecaia.analytics

import androidx.room.withTransaction
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.ReadingActivityEntity
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import java.io.Writer
import java.time.ZoneId

/** The UI and instrumented regression use exactly this export path.
 * Catalogue dimensions and event/correction rows are read in one Room snapshot.
 * Preserve original event boundaries; analytical clipping belongs to the dashboard. */
internal object ReadingFilteredExport {
    suspend fun write(db: AppDatabase, scope: ReadingDashboardView.Scope, zone: ZoneId,
                      writer: Writer, json: Boolean, corrections: Boolean = false): Long = db.withTransaction {
        val from = scope.window.from.atStartOfDay(zone).toInstant().toEpochMilli().coerceAtLeast(0)
        val until = scope.window.until.atStartOfDay(zone).toInstant().toEpochMilli()
        val hashes = scope.dimensions.hashes(db.bookDao().searchDocuments().first(), scope.book)
        val selected: (ReadingActivityEntity) -> Boolean = {
            (hashes == null || it.bookHash in hashes) && it.modality in scope.mode.values &&
                ReadingHourFilter.intersects(it, from, until, zone, scope.dimensions.hours)
        }
        if (corrections) ReadingCorrectionExport.paged(writer, from, until,
            filters = JSONObject().put("book_sha256", scope.book ?: JSONObject.NULL)
                .put("modalities", JSONArray(scope.mode.values))
                .put("dimensions", JSONObject(scope.dimensions.encode())),
            select = selected, loadOriginal = { db.readingActivityDao().find(it) }) { after, limit ->
            db.readingAnalyticsEditDao().correctionPage(after, limit)
        } else ReadingHistoryExport.paged(writer, json, select = selected) { start, id, limit ->
            db.readingActivityDao().rangePage(from, until, start, id, limit)
        }
    }
}
