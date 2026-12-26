package com.javierrb35.bibliotecaia.reader

/** A rough reading time, always shown as approximate. It is not measured nor stored. */
internal object ReadingTimeLeft {
    /** About 230 words a minute, with the six characters (space included) of an average Spanish word. */
    private const val CHARS_PER_MINUTE = 1_380

    fun minutes(characters: Int): Int =
        ((characters.coerceAtLeast(0) + CHARS_PER_MINUTE / 2) / CHARS_PER_MINUTE)

    fun label(characters: Int): String {
        val minutes = minutes(characters)
        return when {
            minutes < 1 -> "menos de 1 min"
            minutes < 60 -> "aprox. $minutes min"
            minutes % 60 == 0 -> "aprox. ${minutes / 60} h"
            else -> "aprox. ${minutes / 60} h ${minutes % 60} min"
        }
    }
}
