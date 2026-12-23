package com.javierrb35.bibliotecaia.ui

import android.content.Context
import com.javierrb35.bibliotecaia.backup.BackupRoutine
import com.javierrb35.bibliotecaia.backup.CentralCatalogue
import com.javierrb35.bibliotecaia.backup.TempReadingCache
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.BookEntity
import com.javierrb35.bibliotecaia.data.BookFormat
import com.javierrb35.bibliotecaia.sync.SharedLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * «Continuar leyendo» and the «Leer» button: the last book opened, downloaded
 * or read on demand from the library (UX mejora 1, 14/12/2026). Reads a few
 * recent rows only, never the whole catalogue.
 */
object RecentReading {
    const val CANDIDATES = 50

    data class Recent(val book: BookEntity, val downloaded: Boolean)

    /**
     * Pure choice: the first candidate (most recent first) that can be opened.
     * A downloaded book is skipped while its device copy is being removed; a
     * book without a device copy counts only if it can be read on demand.
     */
    fun pick(
        candidates: List<BookEntity>,
        downloaded: (BookEntity) -> Boolean,
        readableOnDemand: (BookEntity) -> Boolean,
        removing: (BookEntity) -> Boolean,
    ): Recent? {
        for (book in candidates) {
            if (book.lastOpenedAt == null || book.format == BookFormat.PDF) continue
            if (downloaded(book)) {
                if (!removing(book)) return Recent(book, true)
            } else if (readableOnDemand(book)) {
                return Recent(book, false)
            }
        }
        return null
    }

    suspend fun latest(context: Context, removing: (BookEntity) -> Boolean = { false }): Recent? =
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            val db = AppDatabase.get(app)
            val candidates = if (LibraryIndex.isLarge(db)) LibraryIndex.recentlyOpened(db, CANDIDATES)
                else db.backupDao().recentlyOpened(CANDIDATES)
            // Same rule as ReaderRouter: a valid temporary copy opens without network;
            // otherwise the original is fetched from the connected library.
            val libraryConnected by lazy {
                SharedLibrary.configured(app) || BackupRoutine.centralUri(app) != null
            }
            pick(candidates,
                downloaded = { CentralCatalogue.local(it) },
                readableOnDemand = {
                    libraryConnected || TempReadingCache.valid(app.cacheDir, it.contentHash, it.sizeBytes)
                },
                removing = removing)
        }
}
