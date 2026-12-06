package com.javierrb35.bibliotecaia.catalog

import androidx.room.withTransaction
import com.javierrb35.bibliotecaia.data.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.ByteArrayOutputStream
import java.util.UUID

/** Importación excepcional #142. No es una restauración ni un escritor de snapshots. */
internal object OneOffCatalogPatch {
    private const val MAX_BYTES = 2 * 1024 * 1024
    private const val MAX_RECORDS = 5000
    private const val PROVIDER = "chatgpt"

    data class Record(
        val hash: String, val title: String, val authors: String,
        val categories: List<String>, val tags: List<String>,
        val review: Boolean, val synopsis: String?,
    )
    data class Entry(
        val bookId: String, val record: Record,
        val categories: List<String>, val tags: List<String>,
        val synopsis: String?, val status: String,
    )
    data class Preview(val entries: List<Entry>, val omitted: Int) {
        val summary: String get() = buildString {
            append("Fichas que se completarán: ").append(entries.size)
            append("\nCon categorías nuevas en la ficha: ").append(entries.count { it.categories.isNotEmpty() })
            append("\nCon etiquetas nuevas en la ficha: ").append(entries.count { it.tags.isNotEmpty() })
            append("\nCon argumento preliminar: ").append(entries.count { it.synopsis != null })
            append("\nPendientes de revisión: ").append(entries.count { it.status == BookClassificationEntity.STATUS_REVIEW })
            append("\nOmitidas (existentes, sin cambios o no coincidentes): ").append(omitted)
        }
    }

    fun read(input: InputStream): List<Record> {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            require(bytes.size() + n <= MAX_BYTES) { "El JSON excede el límite permitido." }
            bytes.write(buffer, 0, n)
        }
        val root = JSONObject(bytes.toString("UTF-8"))
        require(root.getString("format") == "bibliotecaai.metadata-patch" &&
            root.getInt("version") == 1 && root.getString("provider") == PROVIDER) {
            "No es el archivo de catalogación excepcional de ChatGPT."
        }
        val rows = root.getJSONArray("records")
        require(rows.length() in 1..MAX_RECORDS) { "Número de fichas no válido." }
        val hashes = HashSet<String>()
        return (0 until rows.length()).map { index ->
            val row = rows.getJSONObject(index)
            val hash = row.getString("sha256")
            require(hash.matches(Regex("[a-f0-9]{64}")) && hashes.add(hash)) { "Identificador inválido o duplicado." }
            val title = row.getString("expected_title")
            val authors = row.getString("expected_authors")
            require(title.length in 1..2048 && authors.length <= 2048) { "Identidad bibliográfica no válida." }
            val status = row.getString("classification_status")
            require(status in listOf("classified", "review")) { "Estado de catalogación no válido." }
            val basis = row.getString("classification_basis")
            require(basis in listOf("existing_synopsis_ai", "bibliographic_inference_review", "insufficient_evidence_review")) {
                "Procedencia de catalogación desconocida."
            }
            val synopsis = if (row.has("synopsis") && !row.isNull("synopsis")) {
                require(row.getString("synopsis_status") == "preliminary" &&
                    row.getString("synopsis_basis") == "title_author_model_inference_not_verified") {
                    "Procedencia del argumento desconocida."
                }
                row.getString("synopsis").trim().also {
                    require(it.length in 1..100000) { "Argumento no válido." }
                }
            } else null
            Record(hash, title, authors, names(row.getJSONArray("categories"), 3),
                names(row.optJSONArray("tags") ?: JSONArray(), 5),
                status == "review" || basis != "existing_synopsis_ai", synopsis)
        }
    }

    private fun names(array: JSONArray, limit: Int): List<String> {
        require(array.length() <= limit) { "Demasiadas categorías o etiquetas." }
        return (0 until array.length()).map { i ->
            array.getString(i).trim().replace(Regex("""\s+"""), " ").also {
                require(it.length in 2..40 && it.none { ch -> Character.isISOControl(ch) }) {
                    "Categoría o etiqueta no válida."
                }
            }
        }.distinctBy { it.lowercase(java.util.Locale.ROOT) }
    }

    suspend fun preview(db: AppDatabase, records: List<Record>): Preview =
        db.withTransaction { plan(db, records) }

    private suspend fun plan(db: AppDatabase, records: List<Record>): Preview {
        val entries = mutableListOf<Entry>()
        val categoryNames = db.categoryDao().allOnce().map { it.name }.toMutableList()
        for (record in records) {
            val book = db.bookDao().findByHash(record.hash) ?: continue
            if (book.title != record.title || book.authors.orEmpty() != record.authors) continue
            // A patch must never resurrect a deleted edition, even if a stale row remains.
            if (db.backupDao().deletedBook(record.hash) != null) continue
            val previous = db.classificationDao().byBook(book.id)
            if (previous != null && previous.status != BookClassificationEntity.STATUS_PENDING) continue
            val currentSynopsis = db.synopsisDao().byBook(book.id)
            val hasCategories = db.refsDao().categoryIdsForBook(book.id).isNotEmpty()
            val hasTags = db.refsDao().tagIdsForBook(book.id).isNotEmpty()
            val categories = mutableListOf<String>()
            var newCategory: String? = null
            if (!hasCategories) {
                for (name in record.categories) {
                    val match = categoryNames.firstOrNull { it.equals(name, true) }
                    if (match != null) categories.add(match)
                    else if (!record.review && newCategory == null) {
                        newCategory = name
                        categories.add(name)
                    }
                }
            }
            val tags = if (hasTags) emptyList() else record.tags
            val synopsis = if (currentSynopsis == null) record.synopsis else null
            val complete = (hasCategories || categories.isNotEmpty()) &&
                (hasTags || tags.isNotEmpty()) &&
                (currentSynopsis?.text?.isNotBlank() == true || synopsis != null)
            if (categories.isEmpty() && tags.isEmpty() && synopsis == null &&
                (!complete || record.review)) continue
            val status = if (complete && !record.review && synopsis == null)
                BookClassificationEntity.STATUS_CLASSIFIED
            else BookClassificationEntity.STATUS_REVIEW
            newCategory?.let { categoryNames.add(it) }
            entries.add(Entry(book.id, record, categories, tags, synopsis, status))
        }
        return Preview(entries, records.size - entries.size)
    }

    /** Revalidate exactly what was previewed, inside the write transaction. */
    suspend fun apply(db: AppDatabase, records: List<Record>, expected: Preview): Preview =
        db.withTransaction {
            val actual = plan(db, records)
            require(actual == expected) { "La biblioteca ha cambiado. Vuelve a comprobar el archivo." }
            val categories = db.categoryDao().allOnce().toMutableList()
            val tags = db.tagDao().allOnce().toMutableList()
            for (entry in actual.entries) {
                for (name in entry.categories) {
                    val category = categories.firstOrNull { it.name.equals(name, true) } ?: run {
                        val next = (categories.maxOfOrNull { it.sortOrder } ?: -1) + 1
                        CategoryEntity(UUID.randomUUID().toString(), name, null, next).also {
                            db.categoryDao().insert(it)
                            categories.add(it)
                        }
                    }
                    db.refsDao().addBookCategory(BookCategoryCrossRef(entry.bookId, category.id))
                }
                for (name in entry.tags) {
                    val tag = tags.firstOrNull { it.name.equals(name, true) } ?: run {
                        TagEntity(UUID.randomUUID().toString(), name).also {
                            db.tagDao().insert(it)
                            tags.add(it)
                        }
                    }
                    db.refsDao().addBookTag(BookTagCrossRef(entry.bookId, tag.id))
                }
                entry.synopsis?.let {
                    db.synopsisDao().save(BookSynopsisEntity(
                        entry.bookId, "Argumento preliminar de ChatGPT (no contrastado con el original).\n\n" + it,
                        PROVIDER, System.currentTimeMillis(), false))
                }
                db.classificationDao().save(BookClassificationEntity(
                    entry.bookId, entry.status, BookClassificationEntity.BASIS_AI,
                    PROVIDER, System.currentTimeMillis()))
            }
            actual
        }
}
