package com.javierrb35.bibliotecaia.sync

import androidx.room.withTransaction
import com.javierrb35.bibliotecaia.backup.BackupCodec
import com.javierrb35.bibliotecaia.backup.BookMetadataPlaceholders
import com.javierrb35.bibliotecaia.backup.LibrarySnapshot
import com.javierrb35.bibliotecaia.backup.MetadataReconciler
import com.javierrb35.bibliotecaia.data.*
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.UUID

/**
 * Exceptional recovery from a previous catalogue (#155, #142). A temporary,
 * digest-named metadata packet is not a peer state and never imports originals,
 * resurrects deletions or changes reading data. Retire only after publication
 * by the existing Android synchronizer; no permanent external writer.
 */
internal object SharedCatalogRecovery {
    const val MAX_BYTES = 4L * 1024 * 1024
    private val pattern = Regex("bia-catalog-recovery-v1-([a-f0-9]{64})\\.json")
    private val digest = Regex("[a-f0-9]{64}")
    fun hash(name: String): String? = pattern.matchEntire(name)?.groupValues?.get(1)
    fun validSize(size: Long) = size == -1L || size in 1L..MAX_BYTES
    private fun normal(value: String) = value.trim().lowercase(Locale.ROOT)

    fun read(store: SharedStore, item: SharedDocumentStore.Item): LibrarySnapshot {
        require(!item.directory && validSize(item.size))
        val expected = requireNotNull(hash(item.name))
        val bytes = store.open(item).use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                require(out.size().toLong() + n <= MAX_BYTES) { "Recuperación demasiado grande." }
                if (n > 0) out.write(buffer, 0, n)
            }
            out.toByteArray()
        }
        require(bytes.isNotEmpty() && (item.size < 0 || bytes.size.toLong() == item.size) &&
            SharedDocumentStore.hash(bytes) == expected) { "Recuperación de catálogo incompleta." }
        val snapshot = BackupCodec.fromJson(String(bytes, Charsets.UTF_8))
        validate(snapshot)
        return snapshot
    }

    private fun validate(s: LibrarySnapshot) {
        require(s.books.size in 1..5000 && s.books.map { it.contentHash }.toSet().size == s.books.size &&
            s.books.map { it.id }.toSet().size == s.books.size)
        require(s.books.all { digest.matches(it.contentHash) && it.sizeBytes > 0 &&
            it.title.length in 1..2048 && (it.authors?.length ?: 0) <= 2048 &&
            it.format != BookFormat.PDF })
        require(s.collections.isEmpty() && s.collectionBooks.isEmpty() && s.annotations.isEmpty() &&
            s.versions.isEmpty() && s.positions.isEmpty() && s.deletedBooks.isEmpty())
        fun validName(name: String) = name.isNotBlank() && name.length <= 160 &&
            name.none { Character.isISOControl(it) }
        require(s.categories.size <= 500 && s.tags.size <= 10000 &&
            s.categories.all { it.parentId == null && validName(it.name) } &&
            s.tags.all { validName(it.name) })
        val ids = s.books.map { it.id }.toSet()
        val categoryIds = s.categories.map { it.id }.toSet()
        val tagIds = s.tags.map { it.id }.toSet()
        require(categoryIds.size == s.categories.size && tagIds.size == s.tags.size)
        require(s.bookCategories.all { it.bookId in ids && it.categoryId in categoryIds } &&
            s.bookTags.all { it.bookId in ids && it.tagId in tagIds } &&
            s.synopses.all { it.bookId in ids } && s.classifications.all { it.bookId in ids })
        require(s.synopses.map { it.bookId }.toSet().size == s.synopses.size &&
            s.classifications.map { it.bookId }.toSet().size == s.classifications.size)
    }

    suspend fun apply(db: AppDatabase, s: LibrarySnapshot) = db.withTransaction {
        validate(s)
        val current = db.backupDao().booksAll().associateBy { it.contentHash }
        val deleted = db.backupDao().deletedBooksAll().map { it.contentHash }.toSet()
        // Fail closed on an unrelated/incomplete library. A deleted book is
        // skipped, never restored even if the historical packet contains it.
        require(s.books.all { source -> source.contentHash in deleted ||
            current[source.contentHash]?.let { it.sizeBytes == source.sizeBytes &&
                it.format == source.format } == true }) { "La recuperación no corresponde a esta biblioteca." }
        val categoryById = s.categories.associateBy { it.id }
        val tagById = s.tags.associateBy { it.id }
        val sourceCategories = s.bookCategories.groupBy { it.bookId }
        val sourceTags = s.bookTags.groupBy { it.bookId }
        val sourceSynopses = s.synopses.associateBy { it.bookId }
        val sourceClassifications = s.classifications.associateBy { it.bookId }
        val categories = db.categoryDao().allOnce().filter { it.parentId == null }.toMutableList()
        val tags = db.tagDao().allOnce().toMutableList()

        for (source in s.books) {
            if (source.contentHash in deleted) continue
            val book = current.getValue(source.contentHash)
            val plan = MetadataReconciler.plan(book, source)
            if (plan.hasChanges) db.bookDao().update(MetadataReconciler.apply(book, plan))
            // Never replace a category, tag, or synopsis already present.
            if (db.refsDao().categoryIdsForBook(book.id).isEmpty()) {
                for (ref in sourceCategories[source.id].orEmpty()) {
                    val name = categoryById.getValue(ref.categoryId).name.trim()
                    val category = categories.firstOrNull { normal(it.name) == normal(name) } ?: run {
                        val row = CategoryEntity(UUID.randomUUID().toString(), name, null,
                            (categories.maxOfOrNull { it.sortOrder } ?: -1) + 1)
                        db.categoryDao().insert(row)
                        categories.add(row)
                        row
                    }
                    db.refsDao().addBookCategory(BookCategoryCrossRef(book.id, category.id))
                }
            }
            if (db.refsDao().tagIdsForBook(book.id).isEmpty()) {
                for (ref in sourceTags[source.id].orEmpty()) {
                    val name = tagById.getValue(ref.tagId).name.trim()
                    val tag = tags.firstOrNull { normal(it.name) == normal(name) } ?: run {
                        val row = TagEntity(UUID.randomUUID().toString(), name)
                        db.tagDao().insert(row)
                        tags.add(row)
                        row
                    }
                    db.refsDao().addBookTag(BookTagCrossRef(book.id, tag.id))
                }
            }
            if (db.synopsisDao().byBook(book.id) == null)
                sourceSynopses[source.id]?.let { db.synopsisDao().insertIgnore(listOf(it.copy(bookId = book.id))) }
            val previous = db.classificationDao().byBook(book.id)
            val historical = sourceClassifications[source.id]
            if ((previous == null || previous.status == BookClassificationEntity.STATUS_PENDING) &&
                historical != null && historical.status != BookClassificationEntity.STATUS_PENDING) {
                val repaired = MetadataReconciler.apply(book, plan)
                val complete = !BookMetadataPlaceholders.isGenericTitle(repaired.title) &&
                    db.refsDao().categoryIdsForBook(book.id).isNotEmpty() &&
                    db.refsDao().tagIdsForBook(book.id).isNotEmpty() &&
                    db.synopsisDao().byBook(book.id)?.text?.isNotBlank() == true
                db.classificationDao().save(historical.copy(bookId = book.id,
                    status = if (complete) historical.status else BookClassificationEntity.STATUS_REVIEW,
                    processedAt = System.currentTimeMillis()))
            }
        }
    }
}
