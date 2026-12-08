package com.javierrb35.bibliotecaia.sync

import java.util.Locale

/**
 * Genres of the catalogue index (ePubLibre taxonomy) used as browsable
 * categories. Index labels mix genres, composites («Novela, Drama») and free
 * keywords («vigilancia»); only known genres become categories, every label
 * stays a searchable tag. Derived locally, no AI.
 */
internal object CatalogueGenres {
    val GENRES: List<String> = listOf(
        // Types
        "Novela", "Relato", "Ensayo", "Poesía", "Teatro", "Infantil", "Juvenil", "Referencia",
        "Didáctico", "Interactivo", "Guion", "Obras completas", "Publicaciones periódicas",
        // Fiction
        "Romántico", "Intriga", "Policial", "Aventuras", "Fantástico", "Histórico", "Erótico",
        "Ciencia ficción", "Drama", "Realista", "Terror", "Humor", "Psicológico", "Sátira", "Bélico",
        "Filosófico", "Distopía", "Ucronía",
        // Non-fiction
        "Divulgación", "Historia", "Ciencias sociales", "Crónica", "Memorias", "Biografía", "Autoayuda",
        "Filosofía", "Espiritualidad", "Salud y bienestar", "Manuales y cursos", "Psicología",
        "Ciencias naturales", "Ciencias exactas", "Comunicación", "Viajes", "Crítica y teoría literaria",
        "Arte", "Hogar", "Sexualidad", "Padres e hijos", "Tecnología", "Deportes y juegos", "Política",
        "Sociología", "Música", "Idiomas", "Cinematografía", "Diccionarios y enciclopedias", "Economía",
    )
    private val byKey = GENRES.associateBy { it.lowercase(Locale.ROOT) }

    /** Known genres in these labels, splitting composites; canonical names, no duplicates. */
    fun genresOf(labels: List<String>): List<String> = labels.asSequence()
        .flatMap { it.split(',').asSequence() }
        .mapNotNull { byKey[it.trim().lowercase(Locale.ROOT)] }
        .distinct().toList()
}
