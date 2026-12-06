package com.javierrb35.bibliotecaia.backup

import androidx.room.withTransaction
import com.javierrb35.bibliotecaia.backup.CataloguePages.Section
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.sync.SharedLibrary
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * One consistent Room metadata generation, produced with indexed keyset queries.
 * Local preparation only: no Drive writes, manifest publication or file deletion
 * outside its own staging directory. Receipts and history are separate obligations
 * of the future shared publisher; this alone is NOT a complete shared catalogue.
 */
internal class CatalogueExporter(private val db: AppDatabase) {
    data class Progress(val section: Section, val rows: Long, val pages: Int, val bytes: Long)

    class PreparedMetadata internal constructor(private val directory: File,
                                               val references: List<CataloguePages.Reference>) : Closeable {
        private val known = references.toSet()
        private var closed = false
        fun open(reference: CataloguePages.Reference): InputStream {
            check(!closed && reference in known)
            return File(directory, reference.name).inputStream()
        }
        override fun close() {
            if (closed) return
            closed = true
            references.forEach { File(directory, it.name).delete() }
            directory.delete()
        }
    }

    suspend fun prepare(privateParent: File, onProgress: (Progress) -> Unit = {}): PreparedMetadata =
        prepareWithReceipts(privateParent, emptySequence(), onProgress)

    /** Receipts must be ordered by CatalogueReceiptCodec.key, without duplicate
     * keys. Only identities and sizes present in this same Room generation may
     * be advertised. This does not verify the actual remote original bytes. */
    suspend fun prepareWithReceipts(privateParent: File, receipts: Sequence<SharedLibrary.Receipt>,
                                    onProgress: (Progress) -> Unit = {}): PreparedMetadata =
        withContext(Dispatchers.IO) {
            val directory = Files.createTempDirectory(privateParent.toPath(), "bia-metadata-").toFile()
            val refs = ArrayList<CataloguePages.Reference>()
            var totalBytes = 0L
            var totalRows = 0L
            // Typed Room batches are smaller than wire pages so large notes do
            // not multiply their memory cost by MAX_ROWS. Encoding bridges query
            // batches without forcing one under-filled wire page per SQL query.
            val queryRows = 32
            try {
                suspend fun save(page: CataloguePages.Page) {
                    currentCoroutineContext().ensureActive()
                    require(refs.size < CataloguePages.MAX_PAGES)
                    require(totalBytes + page.bytes.size <= CataloguePages.MAX_TOTAL_BYTES)
                    // Track before writing so partial disk-full files get cleaned too.
                    refs.add(page.reference)
                    File(directory, page.reference.name).outputStream().use { out ->
                        out.write(page.bytes)
                        out.fd.sync()
                    }
                    totalBytes += page.bytes.size
                    totalRows += page.reference.count
                    onProgress(Progress(page.reference.section, totalRows, refs.size, totalBytes))
                }
                suspend fun <T> export(section: Section, query: suspend (List<String>, Boolean) -> List<T>,
                                       encode: (T) -> JSONObject) {
                    val paired = section in setOf(Section.BOOK_CATEGORIES, Section.BOOK_TAGS, Section.COLLECTION_BOOKS)
                    var after = if (paired) listOf("", "") else listOf("")
                    var inclusive = true
                    val encoder = CataloguePages.Encoder(section)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val rows = query(after, inclusive)
                        check(rows.size <= queryRows)
                        if (rows.isEmpty()) break
                        for (entity in rows) {
                            val value = encode(entity)
                            val row = CatalogueRows.row(section, value)
                            encoder.add(row)?.let { save(it) }
                            after = CatalogueRows.components(section, value)
                        }
                        inclusive = false
                    }
                    encoder.finish()?.let { save(it) }
                }
                db.withTransaction {
                    val dao = db.backupDao()
                    export(Section.CATEGORIES, { k, first -> dao.catalogueCategories(k[0], first, queryRows) }, BackupCodec::categoryJson)
                    export(Section.TAGS, { k, first -> dao.catalogueTags(k[0], first, queryRows) }, BackupCodec::tagJson)
                    export(Section.COLLECTIONS, { k, first -> dao.catalogueCollections(k[0], first, queryRows) }, BackupCodec::collectionJson)
                    export(Section.DELETED_BOOKS, { k, first -> dao.catalogueDeletions(k[0], first, queryRows) }, BackupCodec::deletedBookJson)
                    export(Section.BOOKS, { k, first -> dao.catalogueBooks(k[0], first, queryRows) }, BackupCodec::bookJson)
                    export(Section.BOOK_CATEGORIES, { k, first -> dao.catalogueBookCategories(k[0], k[1], first, queryRows) }) {
                        BackupCodec.refJson(it.bookId, it.categoryId)
                    }
                    export(Section.BOOK_TAGS, { k, first -> dao.catalogueBookTags(k[0], k[1], first, queryRows) }) {
                        BackupCodec.refJson(it.bookId, it.tagId)
                    }
                    export(Section.COLLECTION_BOOKS, { k, first -> dao.catalogueCollectionBooks(k[0], k[1], first, queryRows) }) {
                        BackupCodec.refJson(it.collectionId, it.bookId)
                    }
                    export(Section.ANNOTATIONS, { k, first -> dao.catalogueAnnotations(k[0], first, queryRows) }, BackupCodec::annotationJson)
                    export(Section.VERSIONS, { k, first -> dao.catalogueVersions(k[0], first, queryRows) }, BackupCodec::versionJson)
                    export(Section.POSITIONS, { k, first -> dao.cataloguePositions(k[0], first, queryRows) }, BackupCodec::positionJson)
                    export(Section.SYNOPSES, { k, first -> dao.catalogueSynopses(k[0], first, queryRows) }, BackupCodec::synopsisJson)
                    export(Section.CLASSIFICATIONS, { k, first -> dao.catalogueClassifications(k[0], first, queryRows) }, BackupCodec::classificationJson)
                    export(Section.ANALYTICS_EDITS, { k, first -> dao.catalogueAnalytics(k[0], first, queryRows) }, BackupCodec::analyticsEditJson)
                    val receiptEncoder = CataloguePages.Encoder(Section.ORIGINALS)
                    for (batch in receipts.chunked(queryRows)) {
                        currentCoroutineContext().ensureActive()
                        val books = dao.booksByHashes(batch.map { it.hash }.distinct()).associateBy { it.contentHash }
                        for (receipt in batch) {
                            require(books[receipt.hash]?.sizeBytes == receipt.bytes) {
                                "Recibo sin identidad y tamaño de libro coincidentes."
                            }
                            receiptEncoder.add(CatalogueReceiptCodec.row(receipt))?.let { save(it) }
                        }
                    }
                    receiptEncoder.finish()?.let { save(it) }
                }
                // Validate ordering/count/manifest-size constraints now, but do
                // not publish this metadata-only manifest as a complete library.
                CataloguePages.encodeCompactManifest(refs)
                PreparedMetadata(directory, refs.toList())
            } catch (failure: Throwable) {
                refs.forEach { File(directory, it.name).delete() }
                directory.delete()
                throw failure
            }
        }
}
