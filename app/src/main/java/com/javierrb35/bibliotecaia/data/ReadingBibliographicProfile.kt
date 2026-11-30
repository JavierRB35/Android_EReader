package com.javierrb35.bibliotecaia.data

import org.json.JSONObject

/** Optional user-authored catalogue dimensions, keyed by content identity across devices.
 * An empty value means unknown, never inferred from title, author, format or filename. */
data class ReadingBibliographicProfile(val bookHash: String, val language: String = "",
    val era: String = "", val deleted: Boolean = false) {
    init {
        require(bookHash.matches(Regex("[a-f0-9]{64}")))
        require(language == language.trim() && era == era.trim())
        require(language.length <= 80 && era.length <= 120)
        require(language.none { it.isISOControl() } && era.none { it.isISOControl() })
    }
    val id: String get() = "book-profile:" + bookHash
    fun encode(): String = JSONObject().put("bookHash", bookHash).put("language", language)
        .put("era", era).put("deleted", deleted).toString()
    companion object {
        fun decode(payload: String): ReadingBibliographicProfile {
            val o = JSONObject(payload)
            return ReadingBibliographicProfile(o.getString("bookHash"), o.getString("language"),
                o.getString("era"), o.getBoolean("deleted"))
        }
        fun from(document: CatalogSearchDocument): ReadingBibliographicProfile? {
            val value = document.readingProfile?.let(::decode) ?: return null
            require(value.bookHash == document.book.contentHash)
            return value.takeUnless { it.deleted }
        }
    }
}
