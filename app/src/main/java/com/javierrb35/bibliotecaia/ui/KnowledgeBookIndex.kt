package com.javierrb35.bibliotecaia.ui

import com.javierrb35.bibliotecaia.data.AnnotationEntity

/** Adaptation of Scriptura's per-book annotation index; no biblical canon on arbitrary books. */
internal object KnowledgeBookIndex {
    const val ALL = "__ALL_BOOKS__"
    const val INDEPENDENT = "__INDEPENDENT__"

    data class Choice(val id: String, val title: String, val count: Int)

    fun byKind(notes: List<AnnotationEntity>, kind: String) = when (kind) {
        "NOTE" -> notes.filter { it.kind == "NOTE" && it.bookId != null }
        "BOOKMARK" -> notes.filter { it.kind == "BOOKMARK" }
        "QUOTE" -> notes.filter { it.kind != "BOOKMARK" && it.quote.isNotBlank() }
        "IDEAS" -> notes.filter { it.kind == "NOTE" && it.bookId == null }
        else -> notes
    }

    private fun normalized(value: String): String =
        java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").lowercase(java.util.Locale.ROOT)

    fun search(notes: List<AnnotationEntity>, query: String,
               titles: Map<String, String>, authors: Map<String, String>): List<AnnotationEntity> {
        val terms = normalized(query).trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (terms.isEmpty()) return notes
        return notes.filter { note ->
            val source = normalized(listOf(note.body, note.quote,
                titles[note.bookId].orEmpty(), authors[note.bookId].orEmpty()).joinToString(" "))
            terms.all { source.contains(it) }
        }
    }

    enum class Sort(val title: String) {
        MODIFIED("Última modificación"), CREATED("Fecha de creación"), BOOK("Libro"), RELEVANCE("Relevancia")
    }

    fun sorted(notes: List<AnnotationEntity>, sort: Sort, titles: Map<String, String>,
               query: String = "", authors: Map<String, String> = emptyMap()): List<AnnotationEntity> {
        val recent = compareByDescending<AnnotationEntity> { it.updatedAt }.thenBy { it.id }
        return when (sort) {
            Sort.MODIFIED -> notes.sortedWith(recent)
            Sort.CREATED -> notes.sortedWith(compareByDescending<AnnotationEntity> { it.createdAt }.then(recent))
            Sort.BOOK -> notes.sortedWith(compareBy<AnnotationEntity> {
                it.bookId == null
            }.thenBy { normalized(titles[it.bookId].orEmpty()) }.then(recent))
            Sort.RELEVANCE -> {
                val terms = normalized(query).trim().split(Regex("\\s+")).filter { it.isNotBlank() }.distinct()
                notes.sortedWith(compareByDescending<AnnotationEntity> { note ->
                    val body = normalized(note.body)
                    val quote = normalized(note.quote)
                    val title = normalized(titles[note.bookId].orEmpty())
                    val author = normalized(authors[note.bookId].orEmpty())
                    terms.sumOf { term: String ->
                        (if (term in body) 4 else 0) + (if (term in quote) 3 else 0) +
                            (if (term in title) 2 else 0) + (if (term in author) 2 else 0)
                    }
                }.then(recent))
            }
        }
    }

    enum class Period(val title: String, val days: Long?) {
        ALL("Cualquier fecha", null), WEEK("Últimos 7 días", 7), MONTH("Últimos 30 días", 30),
        YEAR("Últimos 365 días", 365)
    }

    enum class Group(val title: String) {
        NONE("Sin agrupar"), BOOK("Por libro"), DATE("Por fecha de creación")
    }

    fun byPeriod(notes: List<AnnotationEntity>, period: Period,
                 today: java.time.LocalDate, zone: java.time.ZoneId): List<AnnotationEntity> {
        val days = period.days ?: return notes
        val start = today.minusDays(days - 1).atStartOfDay(zone).toInstant().toEpochMilli()
        val end = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return notes.filter { it.createdAt >= start && it.createdAt < end }
    }

    data class Grouped(val notes: List<AnnotationEntity>, val headings: Map<String, String>)

    fun grouped(notes: List<AnnotationEntity>, group: Group, titles: Map<String, String>,
                zone: java.time.ZoneId): Grouped {
        if (group == Group.NONE) return Grouped(notes, emptyMap())
        val groups = notes.groupBy { note ->
            when (group) {
                Group.BOOK -> note.bookId ?: INDEPENDENT
                Group.DATE -> java.time.Instant.ofEpochMilli(note.createdAt).atZone(zone).toLocalDate().toString()
                Group.NONE -> error("No grouping")
            }
        }
        val headings = groups.map { (key, members) ->
            members.first().id to when (group) {
                Group.BOOK -> if (key == INDEPENDENT) "Notas independientes" else titles[key] ?: "Obra no disponible"
                Group.DATE -> java.time.LocalDate.parse(key).format(
                    java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM))
                Group.NONE -> error("No grouping")
            }
        }.toMap()
        return Grouped(groups.values.flatten(), headings)
    }

    fun byCategory(notes: List<AnnotationEntity>, category: String,
                   categories: Map<String, List<String>>): List<AnnotationEntity> =
        if (category.isBlank()) notes else notes.filter { category in categories[it.bookId].orEmpty() }

    fun byBook(notes: List<AnnotationEntity>, selected: String): List<AnnotationEntity> =
        when (selected) {
            ALL -> notes
            INDEPENDENT -> notes.filter { it.bookId == null }
            else -> notes.filter { it.bookId == selected }
        }

    fun choices(notes: List<AnnotationEntity>, titles: Map<String, String>): List<Choice> {
        val counts = notes.groupingBy { it.bookId ?: INDEPENDENT }.eachCount()
        val byTitle = counts.filterKeys { it != INDEPENDENT }.map { (id, count) ->
            Choice(id, titles[id] ?: "Libro no disponible", count)
        }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
        return listOf(Choice(ALL, "Todas las obras", notes.size)) +
            (if (counts.containsKey(INDEPENDENT)) listOf(Choice(INDEPENDENT, "Notas independientes",
                counts.getValue(INDEPENDENT))) else emptyList()) + byTitle
    }
}
