package com.javierrb35.bibliotecaia.sync

import android.database.sqlite.SQLiteDatabase
import com.javierrb35.bibliotecaia.data.ReadingActivityEntity
import java.io.File

/** Scratch index contains only proven stable IDs; transaction boundaries never
 * cross a suspension. SQLite's bounded cache keeps reconciliation heap use
 * independent of the total event count. */
internal class VerifiedHistoryIndex(directory: File? = null) : java.io.Closeable {
    private val file = File.createTempFile("reading-verified-", ".sqlite", directory)
    private val sql: SQLiteDatabase
    init {
        var opened: SQLiteDatabase? = null
        try {
            val db = SQLiteDatabase.openOrCreateDatabase(file, null)
            opened = db
            db.execSQL("PRAGMA cache_size=-1024")
            db.execSQL("CREATE TABLE verified (id TEXT PRIMARY KEY NOT NULL)")
            sql = db
        } catch (e: Exception) {
            opened?.close()
            SQLiteDatabase.deleteDatabase(file)
            throw e
        }
    }
    fun add(rows: List<ReadingActivityEntity>) {
        sql.beginTransaction()
        try {
            sql.compileStatement("INSERT OR IGNORE INTO verified(id) VALUES (?)").use { insert ->
                rows.forEach { row -> insert.bindString(1, row.id); insert.executeInsert() }
            }
            sql.setTransactionSuccessful()
        } finally { sql.endTransaction() }
    }
    fun missing(rows: List<ReadingActivityEntity>): List<ReadingActivityEntity> =
        rows.chunked(256).flatMap { page ->
            val marks = page.joinToString(",") { "?" }
            val found = HashSet<String>()
            sql.rawQuery("SELECT id FROM verified WHERE id IN ($marks)", page.map { it.id }.toTypedArray()).use { cursor ->
                while (cursor.moveToNext()) found.add(cursor.getString(0))
            }
            page.filter { it.id !in found }
        }
    override fun close() {
        try { sql.close() } finally { SQLiteDatabase.deleteDatabase(file) }
    }
}

