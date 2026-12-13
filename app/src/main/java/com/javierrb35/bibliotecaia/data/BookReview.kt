package com.javierrb35.bibliotecaia.data

import org.json.JSONObject
import java.time.LocalDate

/**
 * Valoración personal de una obra: de media a cinco estrellas (en medias
 * estrellas, 1..10; 0 = sin estrellas) y un comentario tipo reseña. Una por obra,
 * identificada por el SHA-256 del original, guardada en `reading_analytics_edits`
 * (tipo REVIEW) para que viaje en la copia íntegra sin migración de esquema.
 */
data class BookReview(val bookHash: String, val halfStars: Int, val comment: String,
                      val date: LocalDate, val deleted: Boolean = false) {
    init {
        require(bookHash.matches(Regex("[a-f0-9]{64}")))
        require(halfStars in 0..MAX_HALF_STARS && comment.length <= MAX_COMMENT)
        require(deleted || halfStars > 0 || comment.isNotBlank()) { "La reseña está vacía." }
    }
    val id get() = idFor(bookHash)
    fun encode(): String = JSONObject().put("book", bookHash).put("halfStars", halfStars)
        .put("comment", comment).put("date", date.toString()).put("deleted", deleted).toString()

    companion object {
        const val KIND = "REVIEW"
        const val MAX_HALF_STARS = 10
        const val MAX_COMMENT = 4000
        fun idFor(bookHash: String) = "review:$bookHash"
        fun decode(raw: String): BookReview {
            val o = JSONObject(raw)
            return BookReview(o.getString("book"), o.getInt("halfStars"), o.getString("comment"),
                LocalDate.parse(o.getString("date")), o.getBoolean("deleted"))
        }
        /** RatingBar trabaja en Float con paso 0,5. */
        fun halfStarsOf(rating: Float): Int = Math.round(rating * 2f).coerceIn(0, MAX_HALF_STARS)
    }
}
