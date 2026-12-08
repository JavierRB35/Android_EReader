package com.javierrb35.bibliotecaia.backup

import com.javierrb35.bibliotecaia.data.AnnotationEntity
import com.javierrb35.bibliotecaia.data.AnnotationVersionEntity
import com.javierrb35.bibliotecaia.data.BookCategoryCrossRef
import com.javierrb35.bibliotecaia.data.BookClassificationEntity
import com.javierrb35.bibliotecaia.data.BookSynopsisEntity
import com.javierrb35.bibliotecaia.data.BookEntity
import com.javierrb35.bibliotecaia.data.DeletedBookEntity
import com.javierrb35.bibliotecaia.data.BookFormat
import com.javierrb35.bibliotecaia.data.BookTagCrossRef
import com.javierrb35.bibliotecaia.data.CategoryEntity
import com.javierrb35.bibliotecaia.data.CollectionBookCrossRef
import com.javierrb35.bibliotecaia.data.CollectionEntity
import com.javierrb35.bibliotecaia.data.ReadingActivityEntity
import com.javierrb35.bibliotecaia.data.ReadingAnalyticsEdit
import com.javierrb35.bibliotecaia.data.ReadingPositionEntity
import com.javierrb35.bibliotecaia.data.ReadingStatus
import com.javierrb35.bibliotecaia.data.TagEntity
import org.json.JSONArray
import org.json.JSONObject

/** Instantánea completa de la biblioteca lista para serializar (§16.3). */
data class LibrarySnapshot(
    val books: List<BookEntity>,
    val categories: List<CategoryEntity>,
    val tags: List<TagEntity>,
    val collections: List<CollectionEntity>,
    val bookCategories: List<BookCategoryCrossRef>,
    val bookTags: List<BookTagCrossRef>,
    val collectionBooks: List<CollectionBookCrossRef>,
    val annotations: List<AnnotationEntity>,
    val versions: List<AnnotationVersionEntity>,
    val positions: List<ReadingPositionEntity>,
    val synopses: List<BookSynopsisEntity> = emptyList(),
    val deletedBooks: List<DeletedBookEntity> = emptyList(),
    /** Estado de catalogación automática (#142). Sección opcional del formato v2. */
    val classifications: List<BookClassificationEntity> = emptyList(),
    val readingActivity: List<ReadingActivityEntity> = emptyList(),
    val analyticsEdits: List<ReadingAnalyticsEdit> = emptyList(),
)

object BackupCodec {

    const val FORMAT_VERSION = 2
    private const val APP_ID = "biblioteca-ia"

    fun toJson(snapshot: LibrarySnapshot, appVersion: String, exportedAt: Long): String {
        val root = JSONObject()
        root.put(
            "manifest",
            JSONObject()
                .put("app", APP_ID)
                .put("formatVersion", FORMAT_VERSION)
                .put("appVersion", appVersion)
                .put("exportedAt", exportedAt)
                .put("counts", JSONObject()
                    .put("books", snapshot.books.size)
                    .put("annotations", snapshot.annotations.size)
                    .put("versions", snapshot.versions.size)
                    .put("positions", snapshot.positions.size)
                    .put("synopses", snapshot.synopses.size)
                    .put("classifications", snapshot.classifications.size))
        )
        root.put("books", JSONArray().apply { snapshot.books.forEach { put(bookJson(it)) } })
        root.put("categories", JSONArray().apply { snapshot.categories.forEach { put(categoryJson(it)) } })
        root.put("tags", JSONArray().apply { snapshot.tags.forEach { put(tagJson(it)) } })
        root.put("collections", JSONArray().apply { snapshot.collections.forEach { put(collectionJson(it)) } })
        root.put("bookCategories", JSONArray().apply { snapshot.bookCategories.forEach { put(refJson(it.bookId, it.categoryId)) } })
        root.put("bookTags", JSONArray().apply { snapshot.bookTags.forEach { put(refJson(it.bookId, it.tagId)) } })
        root.put("collectionBooks", JSONArray().apply { snapshot.collectionBooks.forEach { put(refJson(it.collectionId, it.bookId)) } })
        root.put("annotations", JSONArray().apply { snapshot.annotations.forEach { put(annotationJson(it)) } })
        root.put("annotationVersions", JSONArray().apply { snapshot.versions.forEach { put(versionJson(it)) } })
        root.put("readingPositions", JSONArray().apply { snapshot.positions.forEach { put(positionJson(it)) } })
        root.put("bookSynopses", JSONArray().apply { snapshot.synopses.forEach { put(synopsisJson(it)) } })
        root.put("bookClassifications", JSONArray().apply {
            snapshot.classifications.sortedBy { it.bookId }.forEach { put(classificationJson(it)) }
        })
        root.put("deletedBooks", JSONArray().apply {
            snapshot.deletedBooks.sortedBy { it.contentHash }.forEach {
                put(deletedBookJson(it))
            }
        })
        if (snapshot.readingActivity.isNotEmpty()) {
            val history = ReadingHistoryCodec.union(snapshot.readingActivity)
            root.getJSONObject("manifest").getJSONObject("counts").put("readingActivity", history.size)
            root.put("readingActivity", ReadingHistoryCodec.encode(history))
        }
        if (snapshot.analyticsEdits.isNotEmpty()) {
            require(snapshot.analyticsEdits.map { it.id }.distinct().size == snapshot.analyticsEdits.size)
            root.getJSONObject("manifest").getJSONObject("counts").put("analyticsEdits", snapshot.analyticsEdits.size)
            root.put("analyticsEdits", JSONArray().apply {
                snapshot.analyticsEdits.sortedBy { it.id }.forEach {
                    put(analyticsEditJson(it))
                }
            })
        }
        return root.toString(2)
    }

    internal fun deletedBookJson(book: DeletedBookEntity): JSONObject =
        JSONObject().put("hash", book.contentHash).put("deletedAt", book.deletedAt)

    internal fun analyticsEditJson(edit: ReadingAnalyticsEdit): JSONObject {
        edit.validate()
        return JSONObject().put("id", edit.id).put("kind", edit.kind).put("payload", edit.payload)
            .put("revision", edit.revision).put("writer", edit.writer)
    }

    internal fun bookJson(b: BookEntity): JSONObject = JSONObject()
        .put("id", b.id)
        .put("title", b.title)
        .put("authors", b.authors ?: JSONObject.NULL)
        .put("format", b.format.name)
        .put("file_name", b.fileName)
        .put("content_hash", b.contentHash)
        .put("size_bytes", b.sizeBytes)
        .put("added_at", b.addedAt)
        .put("last_opened_at", b.lastOpenedAt ?: JSONObject.NULL)
        .put("reading_status", b.readingStatus.name)
        .put("reading_status_updated_at", b.readingStatusUpdatedAt)
        .put("original_publication_year", b.originalPublicationYear ?: JSONObject.NULL)
        .put("publication_year", b.publicationYear ?: JSONObject.NULL)
        .put("publication_year_checked", b.publicationYearChecked)
        .put("series", b.series ?: JSONObject.NULL)
        .put("series_index", b.seriesIndex ?: JSONObject.NULL)
        .put("favorite", b.favorite)
        .put("progress", b.progress.toDouble())

    internal fun synopsisJson(s: BookSynopsisEntity): JSONObject = JSONObject()
        .put("book_id", s.bookId).put("text", s.text)
        .put("provider", s.provider).put("generated_at", s.generatedAt)
        .put("spoiler_safe", s.spoilerSafe)

    internal fun classificationJson(c: BookClassificationEntity): JSONObject = JSONObject()
        .put("book_id", c.bookId).put("status", c.status).put("basis", c.basis)
        .put("provider", c.provider ?: JSONObject.NULL)
        .put("processed_at", c.processedAt)

    internal fun categoryJson(c: CategoryEntity): JSONObject = JSONObject()
        .put("id", c.id).put("name", c.name)
        .put("parent_id", c.parentId ?: JSONObject.NULL).put("sort_order", c.sortOrder)

    internal fun tagJson(t: TagEntity): JSONObject = JSONObject().put("id", t.id).put("name", t.name)

    internal fun collectionJson(c: CollectionEntity): JSONObject =
        JSONObject().put("id", c.id).put("name", c.name).put("created_at", c.createdAt)

    internal fun refJson(first: String, second: String): JSONObject =
        JSONObject().put("first", first).put("second", second)

    internal fun annotationJson(a: AnnotationEntity): JSONObject = JSONObject()
        .put("id", a.id)
        .put("book_id", a.bookId ?: JSONObject.NULL)
        .put("locator", a.locator ?: JSONObject.NULL)
        .put("quote", a.quote)
        .put("body", a.body)
        .put("kind", a.kind)
        .put("color", a.color)
        .put("created_at", a.createdAt)
        .put("updated_at", a.updatedAt)
        .put("deleted_at", a.deletedAt ?: JSONObject.NULL)

    internal fun versionJson(v: AnnotationVersionEntity): JSONObject = JSONObject()
        .put("id", v.id).put("annotation_id", v.annotationId)
        .put("body", v.body).put("color", v.color).put("saved_at", v.savedAt)

    internal fun positionJson(p: ReadingPositionEntity): JSONObject = JSONObject()
        .put("book_id", p.bookId).put("locator", p.locator)
        .put("progress", p.progress.toDouble()).put("updated_at", p.updatedAt)

    /** Deserialización estricta (Issue #10.4): valida manifiesto, secciones y recuentos. */
    fun fromJson(json: String): LibrarySnapshot {
        val root = try { JSONObject(json) } catch (e: Exception) {
            throw IllegalArgumentException("El archivo no es una copia válida de Biblioteca IA.")
        }
        val manifest = root.optJSONObject("manifest")
            ?: throw IllegalArgumentException("El archivo no es una copia válida de Biblioteca IA.")
        if (manifest.optString("app") != APP_ID) {
            throw IllegalArgumentException("La copia pertenece a otra aplicación.")
        }
        if (!manifest.has("formatVersion") || !manifest.has("exportedAt")) {
            throw IllegalArgumentException("La copia está incompleta (manifiesto sin versión o fecha).")
        }
        val format = manifest.optInt("formatVersion", -1)
        if (format !in 1..FORMAT_VERSION) {
            throw IllegalArgumentException("La copia usa un formato no compatible (versión $format).")
        }
        listOf("books", "categories", "annotations").forEach { key ->
            if (!root.has(key) || root.optJSONArray(key) == null) {
                throw IllegalArgumentException("La copia está incompleta: falta la sección $key.")
            }
        }
        val counts = manifest.optJSONObject("counts")
        if (counts != null) {
            val expectedBooks = counts.optInt("books", -1)
            if (expectedBooks >= 0 && root.optJSONArray("books")?.length() != expectedBooks) {
                throw IllegalArgumentException("La copia está incompleta (libros declarados: $expectedBooks).")
            }
            val expectedSynopses = counts.optInt("synopses", -1)
            if (expectedSynopses >= 0 && root.optJSONArray("bookSynopses")?.length() != expectedSynopses) {
                throw IllegalArgumentException("La copia contiene argumentos incompletos.")
            }
            val expectedClassifications = counts.optInt("classifications", -1)
            if (expectedClassifications >= 0 &&
                root.optJSONArray("bookClassifications")?.length() != expectedClassifications) {
                throw IllegalArgumentException("La copia contiene clasificaciones incompletas.")
            }
            val expectedAnnotations = counts.optInt("annotations", -1)
            if (expectedAnnotations >= 0 && root.optJSONArray("annotations")?.length() != expectedAnnotations) {
                throw IllegalArgumentException("La copia está incompleta (anotaciones declaradas: $expectedAnnotations).")
            }
        }
        val historyDeclared = counts?.has("readingActivity") == true
        require(historyDeclared == root.has("readingActivity")) { "La copia contiene historial lector incompleto." }
        val history = if (historyDeclared) ReadingHistoryCodec.decode(
            root.getJSONObject("readingActivity"), requireNotNull(counts).getInt("readingActivity")) else emptyList()
        val editsDeclared = counts?.has("analyticsEdits") == true
        require(editsDeclared == root.has("analyticsEdits")) { "Ediciones analíticas incompletas." }
        val edits = if (editsDeclared) {
            val arr = root.getJSONArray("analyticsEdits")
            require(arr.length() == requireNotNull(counts).getInt("analyticsEdits"))
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                ReadingAnalyticsEdit(o.getString("id"), o.getString("kind"), o.getString("payload"),
                    o.getLong("revision"), o.getString("writer")).also { it.validate() }
            }.also { require(it.map { e -> e.id }.distinct().size == it.size) }
        } else emptyList()
        return LibrarySnapshot(
            books = root.optJSONArray("books").mapList { bookFrom(it) },
            categories = root.optJSONArray("categories").mapList { categoryFrom(it) },
            tags = root.optJSONArray("tags").mapList { tagFrom(it) },
            collections = root.optJSONArray("collections").mapList { collectionFrom(it) },
            bookCategories = root.optJSONArray("bookCategories").mapList { refPair(it) }
                .map { BookCategoryCrossRef(it.first, it.second) },
            bookTags = root.optJSONArray("bookTags").mapList { refPair(it) }
                .map { BookTagCrossRef(it.first, it.second) },
            collectionBooks = root.optJSONArray("collectionBooks").mapList { refPair(it) }
                .map { CollectionBookCrossRef(it.first, it.second) },
            annotations = root.optJSONArray("annotations").mapList { annotationFrom(it) },
            versions = root.optJSONArray("annotationVersions").mapList { versionFrom(it) },
            positions = root.optJSONArray("readingPositions").mapList { positionFrom(it) },
            synopses = root.optJSONArray("bookSynopses").mapList { synopsisFrom(it) },
            deletedBooks = root.optJSONArray("deletedBooks").mapList {
                val hash = it.getString("hash")
                val time = it.getLong("deletedAt")
                require(Regex("[a-f0-9]{64}").matches(hash) && time > 0L) { "Baja de libro no válida." }
                DeletedBookEntity(hash, time)
            },
            // Sección opcional del formato v2: las copias antiguas no la incluyen.
            classifications = root.optJSONArray("bookClassifications").mapList { classificationFrom(it) },
            readingActivity = history,
            analyticsEdits = edits,
        )
    }

    private fun <T> JSONArray?.mapList(transform: (JSONObject) -> T): List<T> {
        this ?: return emptyList()
        return List(length()) { i -> transform(optJSONObject(i) ?: JSONObject()) }
    }

    private fun safePathSegment(value: String, label: String): String {
        require(value.isNotBlank() && value.length <= 255 &&
            value != "." && value != ".." &&
            value.none { it == '/' || it == '\\' || it.code < 32 || it.code == 127 }) {
            "Copia dañada: $label contiene una ruta o nombre no permitido."
        }
        return value
    }

    private fun bookFrom(o: JSONObject): BookEntity = BookEntity(
        id = safePathSegment(o.getString("id"), "identificador del libro"),
        title = o.getString("title"),
        contentHash = o.getString("content_hash").also { require(it.isNotBlank()) { "Libro sin hash en la copia." } },
        authors = o.optString("authors").ifEmpty { null },
        format = runCatching { BookFormat.valueOf(o.getString("format")) }
            .getOrElse { throw IllegalArgumentException("La copia contiene un formato de libro desconocido.") },
        fileName = safePathSegment(o.optString("file_name", "libro"), "nombre del libro"),
        localPath = "", // se reconstruye en la restauración; revinculación por hash (ADR-008)
        sizeBytes = o.optLong("size_bytes", 0),
        addedAt = o.optLong("added_at", System.currentTimeMillis()),
        lastOpenedAt = if (o.isNull("last_opened_at")) null else o.optLong("last_opened_at"),
        readingStatus = runCatching { ReadingStatus.valueOf(o.getString("reading_status")) }
            .getOrDefault(ReadingStatus.PENDING),
        favorite = o.optBoolean("favorite", false),
        progress = o.optDouble("progress", 0.0).toFloat(),
        // Legacy snapshots (and unknown future status values) have no authority
        // to overwrite a locally versioned reading status.
        readingStatusUpdatedAt = o.optLong("reading_status_updated_at", 0L)
            .takeIf { it in 1L until Long.MAX_VALUE &&
                ReadingStatus.values().any { status -> status.name == o.optString("reading_status") } } ?: 0L,
        originalPublicationYear = o.optInt("original_publication_year", 0).takeIf { it in 1..9999 },
        publicationYear = o.optInt("publication_year", 0).takeIf { it in 1..9999 },
        publicationYearChecked = o.optBoolean("publication_year_checked", false),
        series = if (o.isNull("series")) null else o.optString("series", "").trim().take(512).ifBlank { null },
        seriesIndex = if (o.isNull("series_index")) null else o.optDouble("series_index", Double.NaN)
            .takeIf { it.isFinite() && it in 0.0..100_000.0 },
    )

    private fun categoryFrom(o: JSONObject): CategoryEntity = CategoryEntity(
        id = o.getString("id"), name = o.getString("name"),
        parentId = if (o.isNull("parent_id")) null else o.optString("parent_id"),
        sortOrder = o.optInt("sort_order", 0),
    )

    private fun tagFrom(o: JSONObject): TagEntity = TagEntity(id = o.getString("id"), name = o.getString("name"))

    private fun collectionFrom(o: JSONObject): CollectionEntity = CollectionEntity(
        id = o.getString("id"), name = o.getString("name"), createdAt = o.optLong("created_at", 0),
    )

    private fun refPair(o: JSONObject): Pair<String, String> =
        Pair(o.getString("first"), o.getString("second"))

    private fun annotationFrom(o: JSONObject): AnnotationEntity = AnnotationEntity(
        id = o.getString("id"),
        bookId = if (o.isNull("book_id")) null else o.optString("book_id"),
        locator = if (o.isNull("locator")) null else o.optString("locator"),
        quote = o.optString("quote"),
        body = o.optString("body"),
        kind = o.optString("kind", "NOTE"),
        color = o.optInt("color", 0),
        createdAt = o.optLong("created_at", System.currentTimeMillis()),
        updatedAt = o.optLong("updated_at", System.currentTimeMillis()),
        deletedAt = if (o.isNull("deleted_at")) null else o.optLong("deleted_at"),
    )

    private fun versionFrom(o: JSONObject): AnnotationVersionEntity = AnnotationVersionEntity(
        id = o.getString("id"),
        annotationId = o.getString("annotation_id"),
        body = o.optString("body"),
        color = o.optInt("color", 0),
        savedAt = o.optLong("saved_at", 0),
    )

    private fun synopsisFrom(o: JSONObject): BookSynopsisEntity = BookSynopsisEntity(
        bookId = safePathSegment(o.getString("book_id"), "identificador de argumento"),
        text = o.getString("text").also { require(it.isNotBlank() && it.length <= 100_000) {
            "La copia contiene un argumento vacío o excesivo."
        } },
        provider = o.optString("provider").take(100),
        generatedAt = o.optLong("generated_at", 0L),
        spoilerSafe = o.optBoolean("spoiler_safe", true),
    )

    private fun classificationFrom(o: JSONObject): BookClassificationEntity {
        val status = o.getString("status")
        val basis = o.getString("basis")
        require(BookClassificationEntity.validStatus(status)) { "La copia contiene un estado de clasificación no válido." }
        require(BookClassificationEntity.validBasis(basis)) { "La copia contiene una procedencia de clasificación no válida." }
        return BookClassificationEntity(
            bookId = safePathSegment(o.getString("book_id"), "identificador de clasificación"),
            status = status,
            basis = basis,
            provider = if (o.isNull("provider")) null else o.optString("provider").take(32),
            processedAt = o.optLong("processed_at", 0L),
        )
    }

    private fun positionFrom(o: JSONObject): ReadingPositionEntity = ReadingPositionEntity(
        bookId = o.getString("book_id"),
        locator = o.getString("locator"),
        progress = o.optDouble("progress", 0.0).toFloat(),
        updatedAt = o.optLong("updated_at", 0),
    )
}
