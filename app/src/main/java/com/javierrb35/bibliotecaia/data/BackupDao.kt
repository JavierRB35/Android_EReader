package com.javierrb35.bibliotecaia.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/** Consultas dedicadas a la copia de seguridad/restauración (§16). No altera los DAO de dominio. */
@Dao
interface BackupDao {

    // ---------- Exportación ----------

    @Query("SELECT * FROM books")
    suspend fun booksAll(): List<BookEntity>

    /**
     * «Retomar lectura»: only the most recently opened books with a local copy.
     * booksAll() materialised the whole catalogue (152.604 books) on every resume.
     */
    @Query("SELECT * FROM books WHERE lastOpenedAt IS NOT NULL AND localPath != '' ORDER BY lastOpenedAt DESC LIMIT :limit")
    suspend fun recentlyOpenedLocal(limit: Int): List<BookEntity>

    /** «Continuar leyendo» and «Leer»: the most recently opened books, downloaded or not. */
    @Query("SELECT * FROM books WHERE lastOpenedAt IS NOT NULL ORDER BY lastOpenedAt DESC LIMIT :limit")
    suspend fun recentlyOpened(limit: Int): List<BookEntity>

    @Query("SELECT * FROM books WHERE id IN (:ids)")
    suspend fun booksByIds(ids: List<String>): List<BookEntity>

    @Query("SELECT * FROM books WHERE contentHash IN (:hashes)")
    suspend fun booksByHashes(hashes: List<String>): List<BookEntity>

    @Query("SELECT id FROM books WHERE id IN (:ids)")
    suspend fun existingBookIds(ids: List<String>): List<String>

    @Query("SELECT * FROM categories ORDER BY sortOrder")
    suspend fun categoriesAll(): List<CategoryEntity>

    @Query("SELECT * FROM categories WHERE id IN (:ids)")
    suspend fun categoriesByIds(ids: List<String>): List<CategoryEntity>

    @Query("SELECT id FROM categories WHERE id IN (:ids)")
    suspend fun existingCategoryIds(ids: List<String>): List<String>

    @Query("SELECT * FROM tags ORDER BY name")
    suspend fun tagsAll(): List<TagEntity>

    @Query("SELECT * FROM tags WHERE id IN (:ids)")
    suspend fun tagsByIds(ids: List<String>): List<TagEntity>

    @Query("SELECT id FROM tags WHERE id IN (:ids)")
    suspend fun existingTagIds(ids: List<String>): List<String>

    @Query("SELECT * FROM collections ORDER BY createdAt")
    suspend fun collectionsAll(): List<CollectionEntity>

    @Query("SELECT id FROM collections WHERE id IN (:ids)")
    suspend fun existingCollectionIds(ids: List<String>): List<String>

    @Query("SELECT bookId, categoryId FROM book_categories")
    suspend fun bookCategoryPairs(): List<BookCategoryCrossRef>

    @Query("SELECT bookId, tagId FROM book_tags")
    suspend fun bookTagPairs(): List<BookTagCrossRef>

    @Query("SELECT collectionId, bookId FROM collection_books")
    suspend fun collectionBookPairs(): List<CollectionBookCrossRef>

    @Query("SELECT * FROM annotations")
    suspend fun annotationsAll(): List<AnnotationEntity>

    @Query("SELECT * FROM annotations WHERE id IN (:ids)")
    suspend fun annotationsByIds(ids: List<String>): List<AnnotationEntity>

    @Query("SELECT id FROM annotations WHERE id IN (:ids)")
    suspend fun existingAnnotationIds(ids: List<String>): List<String>

    @Query("SELECT * FROM reading_positions")
    suspend fun positionsAll(): List<ReadingPositionEntity>

    @Query("SELECT * FROM annotation_versions")
    suspend fun versionsAll(): List<AnnotationVersionEntity>

    @Query("SELECT * FROM annotation_versions WHERE id IN (:ids)")
    suspend fun versionsByIds(ids: List<String>): List<AnnotationVersionEntity>

    @Query("SELECT * FROM annotation_versions WHERE annotationId IN (:ids)")
    suspend fun versionsForAnnotations(ids: List<String>): List<AnnotationVersionEntity>

    @Query("SELECT * FROM deleted_books")
    suspend fun deletedBooksAll(): List<DeletedBookEntity>

    @Query("SELECT * FROM deleted_books WHERE contentHash IN (:hashes)")
    suspend fun deletedBooksByHashes(hashes: List<String>): List<DeletedBookEntity>
    @Query("SELECT * FROM deleted_books WHERE contentHash = :hash")
    suspend fun deletedBook(hash: String): DeletedBookEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveDeletedBook(deletion: DeletedBookEntity)
    /** Only on the user's explicit decision to show removed books again (catalogue recovery). */
    @Query("DELETE FROM deleted_books WHERE contentHash IN (:hashes)")
    suspend fun forgetDeletedBooks(hashes: List<String>): Int
    @Query("DELETE FROM annotation_versions WHERE annotationId IN (SELECT id FROM annotations WHERE bookId = :id)")
    suspend fun deleteBookAnnotationVersions(id: String)
    @Query("DELETE FROM annotations WHERE bookId = :id")
    suspend fun deleteBookAnnotations(id: String)
    @Query("DELETE FROM reading_positions WHERE bookId = :id")
    suspend fun deleteBookPosition(id: String)
    @Query("DELETE FROM book_categories WHERE bookId = :id")
    suspend fun deleteBookCategories(id: String)
    @Query("DELETE FROM book_tags WHERE bookId = :id")
    suspend fun deleteBookTags(id: String)
    @Query("DELETE FROM collection_books WHERE bookId = :id")
    suspend fun deleteBookCollections(id: String)
    @Query("DELETE FROM books WHERE id = :id")
    suspend fun deleteBookRow(id: String)

    // ---------- Bounded catalogue export (#193; not activated in shared sync) ----------
    // The leading >= predicate is indexable even on the first inclusive page.
    // Empty historical IDs are retained. No OFFSET and no whole-table DTO lists.

    @Query("SELECT contentHash FROM books")
    suspend fun bookHashes(): List<String>

    @Query("SELECT * FROM books WHERE contentHash >= :after AND (:inclusive OR contentHash > :after) ORDER BY contentHash LIMIT :limit")
    suspend fun catalogueBooks(after: String, inclusive: Boolean, limit: Int): List<BookEntity>

    @Query("SELECT * FROM categories WHERE id >= :after AND (:inclusive OR id > :after) ORDER BY id LIMIT :limit")
    suspend fun catalogueCategories(after: String, inclusive: Boolean, limit: Int): List<CategoryEntity>

    @Query("SELECT * FROM tags WHERE id >= :after AND (:inclusive OR id > :after) ORDER BY id LIMIT :limit")
    suspend fun catalogueTags(after: String, inclusive: Boolean, limit: Int): List<TagEntity>

    @Query("SELECT * FROM collections WHERE id >= :after AND (:inclusive OR id > :after) ORDER BY id LIMIT :limit")
    suspend fun catalogueCollections(after: String, inclusive: Boolean, limit: Int): List<CollectionEntity>

    @Query("SELECT * FROM deleted_books WHERE contentHash >= :after AND (:inclusive OR contentHash > :after) ORDER BY contentHash LIMIT :limit")
    suspend fun catalogueDeletions(after: String, inclusive: Boolean, limit: Int): List<DeletedBookEntity>

    @Query("SELECT * FROM annotations WHERE id >= :after AND (:inclusive OR id > :after) ORDER BY id LIMIT :limit")
    suspend fun catalogueAnnotations(after: String, inclusive: Boolean, limit: Int): List<AnnotationEntity>

    @Query("SELECT * FROM annotation_versions WHERE id >= :after AND (:inclusive OR id > :after) ORDER BY id LIMIT :limit")
    suspend fun catalogueVersions(after: String, inclusive: Boolean, limit: Int): List<AnnotationVersionEntity>

    @Query("SELECT * FROM reading_positions WHERE bookId >= :after AND (:inclusive OR bookId > :after) ORDER BY bookId LIMIT :limit")
    suspend fun cataloguePositions(after: String, inclusive: Boolean, limit: Int): List<ReadingPositionEntity>

    @Query("SELECT * FROM book_synopses WHERE bookId >= :after AND (:inclusive OR bookId > :after) ORDER BY bookId LIMIT :limit")
    suspend fun catalogueSynopses(after: String, inclusive: Boolean, limit: Int): List<BookSynopsisEntity>

    @Query("SELECT * FROM book_classifications WHERE bookId >= :after AND (:inclusive OR bookId > :after) ORDER BY bookId LIMIT :limit")
    suspend fun catalogueClassifications(after: String, inclusive: Boolean, limit: Int): List<BookClassificationEntity>

    @Query("SELECT * FROM reading_analytics_edits WHERE id >= :after AND (:inclusive OR id > :after) ORDER BY id LIMIT :limit")
    suspend fun catalogueAnalytics(after: String, inclusive: Boolean, limit: Int): List<ReadingAnalyticsEdit>

    @Query("SELECT * FROM book_categories WHERE (bookId, categoryId) >= (:first, :second) AND (:inclusive OR (bookId, categoryId) > (:first, :second)) ORDER BY bookId, categoryId LIMIT :limit")
    suspend fun catalogueBookCategories(first: String, second: String, inclusive: Boolean, limit: Int): List<BookCategoryCrossRef>

    @Query("SELECT * FROM book_tags WHERE (bookId, tagId) >= (:first, :second) AND (:inclusive OR (bookId, tagId) > (:first, :second)) ORDER BY bookId, tagId LIMIT :limit")
    suspend fun catalogueBookTags(first: String, second: String, inclusive: Boolean, limit: Int): List<BookTagCrossRef>

    @Query("SELECT * FROM collection_books WHERE (collectionId, bookId) >= (:first, :second) AND (:inclusive OR (collectionId, bookId) > (:first, :second)) ORDER BY collectionId, bookId LIMIT :limit")
    suspend fun catalogueCollectionBooks(first: String, second: String, inclusive: Boolean, limit: Int): List<CollectionBookCrossRef>

    // ---------- Restauración (aditiva; jamás borra ni sobrescribe libros existentes) ----------

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertBooksIgnore(books: List<BookEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCategoriesIgnore(categories: List<CategoryEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTagsIgnore(tags: List<TagEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCollectionsIgnore(collections: List<CollectionEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertBookCategoriesIgnore(refs: List<BookCategoryCrossRef>): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertBookTagsIgnore(refs: List<BookTagCrossRef>): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCollectionBooksIgnore(refs: List<CollectionBookCrossRef>): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAnnotationsIgnore(annotations: List<AnnotationEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertVersionsIgnore(versions: List<AnnotationVersionEntity>): List<Long>

    @Query("UPDATE books SET progress = :progress WHERE id = :bookId")
    suspend fun updateBookProgressAfterRestore(bookId: String, progress: Float)

    @Query("SELECT * FROM reading_positions WHERE bookId = :bookId")
    suspend fun positionFor(bookId: String): ReadingPositionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPositionReplace(position: ReadingPositionEntity)
}
