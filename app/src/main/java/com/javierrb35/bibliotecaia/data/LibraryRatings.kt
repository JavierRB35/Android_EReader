package com.javierrb35.bibliotecaia.data

/**
 * Valoraciones de «Mi lectura» para las fichas de la biblioteca: SHA-256 del
 * original → medias estrellas (1..10). Solo lee las filas REVIEW (una por obra
 * valorada, normalmente unas pocas), por páginas y fuera del hilo principal;
 * nunca recorre los libros del catálogo.
 */
object LibraryRatings {
    private const val PAGE = 500

    suspend fun load(dao: ReadingAnalyticsEditDao): Map<String, Int> {
        val out = HashMap<String, Int>()
        var after = ""
        while (true) {
            val page = dao.kindPage(BookReview.KIND, after, PAGE)
            page.forEach { edit -> rating(edit)?.let { (hash, half) -> out[hash] = half } }
            if (page.size < PAGE) return out
            after = page.last().id
        }
    }

    /** Valoración vigente de una fila, o null si está borrada, vacía o corrupta. */
    fun rating(edit: ReadingAnalyticsEdit): Pair<String, Int>? {
        if (edit.kind != BookReview.KIND) return null
        val review = runCatching { BookReview.decode(edit.payload) }.getOrNull() ?: return null
        if (review.deleted || review.halfStars <= 0 || review.id != edit.id) return null
        return review.bookHash to review.halfStars
    }

    /** «★★★★½»: estrellas enteras y media si la hay, sin huecos. */
    fun glyphs(halfStars: Int): String {
        val h = halfStars.coerceIn(0, BookReview.MAX_HALF_STARS)
        return "★".repeat(h / 2) + if (h % 2 == 1) "½" else ""
    }

    /** Lectura en voz alta: «valoración 4,5 de 5». */
    fun spoken(halfStars: Int): String {
        val h = halfStars.coerceIn(0, BookReview.MAX_HALF_STARS)
        val n = if (h % 2 == 0) (h / 2).toString() else "${h / 2},5"
        return "valoración $n de 5"
    }
}
