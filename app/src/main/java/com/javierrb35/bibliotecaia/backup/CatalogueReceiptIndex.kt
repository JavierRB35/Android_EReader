package com.javierrb35.bibliotecaia.backup

import android.database.sqlite.SQLiteDatabase
import com.javierrb35.bibliotecaia.sync.SharedLibrary
import java.io.Closeable
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Disposable disk-backed receipt index. A receipt is only a catalogued claim;
 * callers must still resolve and hash the actual original before download or
 * destructive operations. Index is scoped to one fully verified generation,
 * never an authority shared across libraries or devices.
 */
internal class CatalogueReceiptIndex private constructor(
    private val file: File,
    private val db: SQLiteDatabase
) : Closeable {
    private var closed = false

    fun addBatch(receipts: List<SharedLibrary.Receipt>) {
        check(!closed)
        require(receipts.size <= CataloguePages.MAX_ROWS)
        db.beginTransaction()
        try {
            db.compileStatement("INSERT INTO receipts (wire_key,hash,name,bytes) VALUES (?,?,?,?)").use { insert ->
                receipts.forEach { receipt ->
                    insert.bindString(1, CatalogueReceiptCodec.key(receipt))
                    insert.bindString(2, receipt.hash)
                    insert.bindString(3, receipt.name)
                    insert.bindLong(4, receipt.bytes)
                    insert.executeInsert()
                }
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    /** Union of independently validated generations. Exact repeats are normal;
     * a conflicting size or name for the same wire key is never overwritten. */
    fun mergeBatch(receipts: List<SharedLibrary.Receipt>) {
        check(!closed)
        require(receipts.size <= CataloguePages.MAX_ROWS)
        db.beginTransaction()
        try {
            db.compileStatement("INSERT OR IGNORE INTO receipts(wire_key,hash,name,bytes) VALUES (?,?,?,?)").use { insert ->
                for (receipt in receipts) {
                    val key = CatalogueReceiptCodec.key(receipt)
                    insert.bindString(1, key)
                    insert.bindString(2, receipt.hash)
                    insert.bindString(3, receipt.name)
                    insert.bindLong(4, receipt.bytes)
                    if (insert.executeInsert() == -1L) {
                        require(query("SELECT hash,name,bytes FROM receipts WHERE wire_key=?", arrayOf(key))
                            .singleOrNull() == receipt) { "Recibos incompatibles entre generaciones." }
                    }
                }
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    /** Bounded keyset lookup, including multiple names for one original. */
    fun forHash(hash: String, after: String = "", limit: Int = 64): List<SharedLibrary.Receipt> {
        check(!closed)
        require(hash.matches(Regex("[a-f0-9]{64}")) && limit in 1..CataloguePages.MAX_ROWS)
        return query("SELECT hash,name,bytes FROM receipts WHERE hash=? AND wire_key>? ORDER BY wire_key LIMIT ?",
            arrayOf(hash, after, limit.toString()))
    }

    private fun query(sql: String, args: Array<String>): List<SharedLibrary.Receipt> =
        db.rawQuery(sql, args).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(SharedLibrary.Receipt(cursor.getString(0),
                    cursor.getString(1), cursor.getLong(2)))
            }
        }

    fun count(): Long {
        check(!closed)
        return db.rawQuery("SELECT COUNT(*) FROM receipts", null).use {
            check(it.moveToFirst()); it.getLong(0)
        }
    }

    /** No database cursor survives a suspension; callers consume bounded batches. */
    fun ordered(): Sequence<SharedLibrary.Receipt> = sequence {
        var after = ""
        while (true) {
            check(!closed)
            val batch = query("SELECT hash,name,bytes FROM receipts WHERE wire_key>? ORDER BY wire_key LIMIT 64",
                arrayOf(after))
            if (batch.isEmpty()) break
            for (receipt in batch) yield(receipt)
            after = CatalogueReceiptCodec.key(batch.last())
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        try { db.close() } finally { SQLiteDatabase.deleteDatabase(file) }
    }

    companion object {
        fun create(privateParent: File): CatalogueReceiptIndex {
            val file = File.createTempFile("bia-receipts-", ".sqlite", privateParent)
            var opened: SQLiteDatabase? = null
            try {
                val db = SQLiteDatabase.openOrCreateDatabase(file, null)
                opened = db
                db.execSQL("PRAGMA cache_size=-4096")
                db.execSQL("PRAGMA temp_store=FILE")
                db.execSQL("CREATE TABLE receipts(wire_key TEXT PRIMARY KEY NOT NULL,hash TEXT NOT NULL,name TEXT NOT NULL,bytes INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX receipts_hash ON receipts(hash,wire_key)")
                return CatalogueReceiptIndex(file, db)
            } catch (failure: Throwable) {
                try { opened?.close() } finally { SQLiteDatabase.deleteDatabase(file) }
                throw failure
            }
        }

        /** The staging verifies bytes and structure; semantic association with
         * a book is checked independently by CatalogueRestorer before Room writes. */
        suspend fun fromStaged(staged: CataloguePages.Staged, privateParent: File): CatalogueReceiptIndex {
            val index = create(privateParent)
            try {
                staged.replay(setOf(CataloguePages.Section.ORIGINALS)) { _, rows ->
                    currentCoroutineContext().ensureActive()
                    index.addBatch(rows.map(CatalogueReceiptCodec::decode))
                }
                return index
            } catch (failure: Throwable) {
                index.close()
                throw failure
            }
        }
    }
}
