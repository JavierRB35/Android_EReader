package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.CatalogSearchDocument
import org.json.JSONObject

/** Orthogonal catalogue dimensions: AND across fields, exact membership within a field.
 * Empty criteria mean no restriction, including historical works without catalogue rows. */
data class ReadingDimensions(val author: String = "", val category: String = "", val tag: String = "",
                             val collection: String = "", val status: String = "", val format: String = "",
                             val favorite: Boolean = false, val language: String = "", val era: String = "") {
    val active get() = this != ReadingDimensions()
    fun matches(d: CatalogSearchDocument): Boolean =
        (author.isEmpty() || d.book.authors == author) &&
        (category.isEmpty() || category in d.categories.orEmpty().lines()) &&
        (tag.isEmpty() || tag in d.tags.orEmpty().lines()) &&
        (collection.isEmpty() || collection in d.collections.orEmpty().lines()) &&
        (status.isEmpty() || d.book.readingStatus.name == status) &&
        (format.isEmpty() || d.book.format.name == format) && (!favorite || d.book.favorite) &&
        (language.isEmpty() || com.javierrb35.bibliotecaia.data.ReadingBibliographicProfile.from(d)?.language == language) &&
        (era.isEmpty() || com.javierrb35.bibliotecaia.data.ReadingBibliographicProfile.from(d)?.era == era)
    fun hashes(documents: List<CatalogSearchDocument>, book: String?): Set<String>? =
        if (!active) book?.let { setOf(it) }
        else documents.filter { matches(it) && (book == null || it.book.contentHash == book) }.map { it.book.contentHash }.toSet()
    fun labels(): List<String> = listOf("Autor" to author,"Categoría" to category,"Etiqueta" to tag,
        "Colección" to collection,"Estado" to status,"Formato" to format,"Idioma" to language,"Época" to era).filter { it.second.isNotBlank() }
        .map { "${it.first}: ${it.second}" } + if (favorite) listOf("Solo favoritos") else emptyList()
    fun encode(): String = JSONObject().put("author",author).put("category",category).put("tag",tag)
        .put("collection",collection).put("status",status).put("format",format).put("favorite",favorite).put("language",language).put("era",era).toString()
    companion object {
        fun decode(raw: String): ReadingDimensions {
            if (raw.isBlank()) return ReadingDimensions()
            val o = JSONObject(raw)
            return ReadingDimensions(o.optString("author"),o.optString("category"),o.optString("tag"),
                o.optString("collection"),o.optString("status"),o.optString("format"),o.optBoolean("favorite"), o.optString("language"), o.optString("era"))
        }
    }
}
