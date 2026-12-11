package com.javierrb35.bibliotecaia.ui

import com.javierrb35.bibliotecaia.data.ReadingJournal

/** Texto corto de «Mi lectura» en la ficha (cabe en una línea de ~100 dp). */
object ReadingJournalSummaryText {
    fun stars(halfStars: Int): String =
        if (halfStars % 2 == 0) (halfStars / 2).toString() else "${halfStars / 2},5"

    fun label(s: ReadingJournal.Summary): String {
        val parts = mutableListOf<String>()
        if (s.halfStars > 0) parts += stars(s.halfStars) + "/5"
        when {
            s.inProgress && s.finished == 0 -> parts += "leyendo"
            s.readings == 1 -> parts += "1 lectura"
            s.readings > 1 -> parts += "${s.readings} lecturas"
        }
        return if (parts.isEmpty()) "Valorar ›" else parts.joinToString(" · ")
    }

    fun spoken(s: ReadingJournal.Summary): String {
        val parts = mutableListOf<String>()
        parts += if (s.halfStars > 0) "Valoración ${stars(s.halfStars)} de 5." else "Sin valorar."
        parts += when (s.readings) {
            0 -> "Ninguna lectura registrada."
            1 -> "Una lectura registrada."
            else -> "${s.readings} lecturas registradas."
        }
        return parts.joinToString(" ")
    }
}
