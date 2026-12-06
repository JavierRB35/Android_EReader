package com.javierrb35.bibliotecaia.backup

import androidx.room.withTransaction
import com.javierrb35.bibliotecaia.backup.CataloguePages.Section
import com.javierrb35.bibliotecaia.data.AppDatabase
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Metadata-only reconciliation prepared for #193; not activated in SharedLibrary. */
internal class CatalogueRestorer(private val db: AppDatabase, private val appVersion: String,
                                 private val filesDir: File? = null) {
    data class Result(val pages: Int, val booksRestored: Long, val annotationsRestored: Long,
                      val versionsRestored: Long, val positionsUpdated: Long)

    suspend fun restoreMetadata(staged: CataloguePages.Staged, privateParent: File,
                                synchronize: Boolean = true,
                                onPage: (Section, Int) -> Unit = { _, _ -> }): Result =
        restore(staged, privateParent, synchronize, false, onPage)

    /** Explicit paged-catalogue receiver. Receipts are validated against the
     * source generation before touching Room; they are not local downloads and
     * do not authorize retirement of originals or legacy state. */
    suspend fun restoreCatalogue(staged: CataloguePages.Staged, privateParent: File,
                                 synchronize: Boolean = true,
                                 onPage: (Section, Int) -> Unit = { _, _ -> }): Result =
        restore(staged, privateParent, synchronize, true, onPage)

    private suspend fun restore(staged: CataloguePages.Staged, privateParent: File,
                                synchronize: Boolean, allowReceipts: Boolean,
                                onPage: (Section, Int) -> Unit): Result = withContext(Dispatchers.IO) {
        CatalogueIdentityIndex.create(staged, privateParent, allowReceipts).use { identities ->
            val manager = BackupManager(db, appVersion, filesDir)
            var pages = 0
            var books = 0L
            var notes = 0L
            var versions = 0L
            var positions = 0L
            db.withTransaction {
                identities.beginPlan()
                var planned = false
                try {
                    // Match legacy semantics: effective tombstones are applied
                    // before choosing book identities, within the SAME transaction.
                    staged.replay(setOf(Section.DELETED_BOOKS)) { section, rows ->
                        currentCoroutineContext().ensureActive()
                        manager.restoreMappedPage(BackupCodec.toJson(CatalogueRows.decode(section, rows), appVersion, 0),
                            synchronize, identities::deferRemoval)
                        pages++
                        onPage(section, pages)
                    }
                    identities.mapIdentities(db)
                    val remaining = Section.entries.toSet() - setOf(Section.DELETED_BOOKS, Section.ORIGINALS)
                    staged.replay(remaining) { section, rows ->
                        currentCoroutineContext().ensureActive()
                        val mapped = identities.remap(CatalogueRows.decode(section, rows))
                        val report = manager.restoreMappedPage(BackupCodec.toJson(mapped, appVersion, 0),
                            synchronize, identities::deferRemoval)
                        books += report.booksRestored
                        notes += report.annotationsRestored
                        versions += report.versionsRestored
                        positions += report.positionsUpdated
                        pages++
                        onPage(section, pages)
                    }
                    planned = true
                } finally { identities.finishPlan(planned) }
            }
            // Metadata commit succeeded globally. A failure/cancellation above
            // cannot have deleted any private copy. Remote originals are untouched.
            identities.drainRemovals(manager::cleanupRemoved)
            Result(pages, books, notes, versions, positions)
        }
    }
}
