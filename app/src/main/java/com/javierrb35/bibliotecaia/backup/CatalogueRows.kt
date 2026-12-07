package com.javierrb35.bibliotecaia.backup

import com.javierrb35.bibliotecaia.backup.CataloguePages.Section
import org.json.JSONArray
import org.json.JSONObject

/** Existing backup field names and entity codecs, carried in bounded catalogue pages. */
internal object CatalogueRows {
    fun components(section: Section, value: JSONObject): List<String> = when (section) {
        Section.BOOKS -> listOf(value.getString("content_hash"))
        Section.DELETED_BOOKS -> listOf(value.getString("hash"))
        Section.BOOK_CATEGORIES, Section.BOOK_TAGS, Section.COLLECTION_BOOKS ->
            listOf(value.getString("first"), value.getString("second"))
        Section.POSITIONS, Section.SYNOPSES, Section.CLASSIFICATIONS -> listOf(value.getString("book_id"))
        Section.ORIGINALS -> throw IllegalArgumentException("Los recibos necesitan validación de originales independiente.")
        else -> listOf(value.getString("id"))
    }

    /**
     * SQLite BINARY uses UTF-8 byte order, unlike Kotlin UTF-16 string ordering.
     * Hex preserves that order; '/' sorts before any hex digit, preserving tuple
     * prefix order and distinguishing ('a','bc') from ('ab','c'). 'k' retains
     * historical empty IDs without using an empty wire key.
     */
    fun key(components: List<String>): String = "k" + components.joinToString("/") { component ->
        val bytes = component.toByteArray(Charsets.UTF_8)
        val digits = "0123456789abcdef"
        buildString(bytes.size * 2) { bytes.forEach { byte ->
            val value = byte.toInt() and 255
            append(digits[value ushr 4]); append(digits[value and 15])
        } }
    }

    fun row(section: Section, value: JSONObject): CataloguePages.Row =
        CataloguePages.Row(key(components(section, value)), value)

    /** Entity validation only. Cross-page identities/relations require staged validation. */
    fun decode(section: Section, rows: List<CataloguePages.Row>): LibrarySnapshot {
        require(section != Section.ORIGINALS && rows.size <= CataloguePages.MAX_ROWS)
        rows.forEach { require(it.key == key(components(section, it.value))) { "Clave de entidad incorrecta." } }
        val manifest = JSONObject().put("app", "biblioteca-ia").put("formatVersion", BackupCodec.FORMAT_VERSION)
            .put("exportedAt", 0)
        if (section == Section.ANALYTICS_EDITS) manifest.put("counts", JSONObject().put("analyticsEdits", rows.size))
        val root = JSONObject().put("manifest", manifest).put("books", JSONArray())
            .put("categories", JSONArray()).put("annotations", JSONArray())
        root.put(section.wire, JSONArray().apply { rows.forEach { put(it.value) } })
        return BackupCodec.fromJson(root.toString())
    }
}
