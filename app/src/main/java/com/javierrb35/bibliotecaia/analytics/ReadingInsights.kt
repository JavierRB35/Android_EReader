package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.CatalogSearchDocument
import com.javierrb35.bibliotecaia.data.AnnotationEntity
import com.javierrb35.bibliotecaia.data.ReadingActivityEntity
import com.javierrb35.bibliotecaia.data.ReadingStatus
import java.time.LocalDate
import java.time.ZoneId

/** Bibliographic dimensions use actual catalogue metadata, not inferred genres or authors. */
internal object ReadingInsights {
    data class Dimension(val label: String, val books: Int, val observedMs: Long?)
    data class DiaryDay(val day: LocalDate, val observedMs: Long, val books: Int, val annotations: Int)
    data class Portfolio(val total: Int, val statuses: Map<ReadingStatus, Int>, val observedBooks: Int,
                         val noActivityRecord: Int, val historyWithoutCatalogue: Int,
                         val finishedMarkedInWindow: Int? = null, val finishedWithoutTimestamp: Int? = null)
    data class Relation(val label: String, val titles: List<String>)
    data class Result(val authors: List<Dimension>, val categories: List<Dimension>, val tags: List<Dimension>,
        val diary: List<DiaryDay>, val portfolio: Portfolio, val relations: List<Relation>,
        val languages: List<Dimension> = emptyList(), val eras: List<Dimension> = emptyList())

    fun calculate(documents: List<CatalogSearchDocument>, rows: List<ReadingActivityEntity>,
                  notes: List<AnnotationEntity>, scope: ReadingDashboardView.Scope, zone: ZoneId): Result {
        val hashes = scope.dimensions.hashes(documents, scope.book)
        val selected = ReadingDashboardView.select(rows, scope, zone).filter { hashes == null || it.bookHash in hashes }
        val catalog = documents.filter { (scope.book == null || it.book.contentHash == scope.book) && scope.dimensions.matches(it) }
        val hashById = catalog.associate { it.book.id to it.book.contentHash }
        val from = scope.window.from.atStartOfDay(zone).toInstant().toEpochMilli().coerceAtLeast(0)
        val until = scope.window.until.atStartOfDay(zone).toInstant().toEpochMilli()
        val byHash = selected.groupBy { it.bookHash }
        val observed = byHash.keys
        fun dimension(labels: (CatalogSearchDocument) -> List<String>): List<Dimension> =
            catalog.flatMap { document ->
                labels(document).map(String::trim).filter(String::isNotBlank).distinct()
                    .ifEmpty { listOf("Sin clasificar") }.map { it to document.book.contentHash }
            }.groupBy({ it.first }, { it.second }).map { (name, hashes) ->
                val unique = hashes.toSet()
                val events = unique.flatMap { byHash[it].orEmpty() }
                Dimension(name, unique.size, if (events.isEmpty()) null else
                    ReadingTimeAnalytics.totalMs(events.map { it.interval() }, from, until))
            }.sortedWith(compareByDescending<Dimension> { it.observedMs ?: -1L }.thenBy { it.label })

        val daily = ReadingTimeAnalytics.byDay(selected.map { it.interval() }, from, until, zone)
        val booksByDay = mutableMapOf<LocalDate, MutableSet<String>>()
        for (event in selected) {
            ReadingTimeAnalytics.byDay(listOf(event.interval()), from, until, zone).keys.forEach {
                booksByDay.getOrPut(it) { mutableSetOf() }.add(event.bookHash)
            }
        }
        val notesByDay = notes.asSequence().filter { note ->
            note.deletedAt == null && note.createdAt >= from && note.createdAt < until &&
                (scope.dimensions.hours.isEmpty() || java.time.Instant.ofEpochMilli(note.createdAt).atZone(zone).hour in scope.dimensions.hours) &&
                (if (scope.dimensions.catalogueActive || scope.book != null) note.bookId in hashById else true)
        }.groupingBy { java.time.Instant.ofEpochMilli(it.createdAt).atZone(zone).toLocalDate() }.eachCount()
        val diary = (daily.keys + notesByDay.keys).sortedDescending().map {
            DiaryDay(it, daily[it] ?: 0L, booksByDay[it]?.size ?: 0, notesByDay[it] ?: 0)
        }
        // The current catalogue keeps only the last state stamp, not a
        // historical series of completions. Never substitute import/open dates.
        val finished = catalog.filter { it.book.readingStatus == ReadingStatus.FINISHED }
        val finishedInWindow = finished.count { doc ->
            val stamp = doc.book.readingStatusUpdatedAt
            stamp > 0 && stamp >= from && stamp < until &&
                (scope.dimensions.hours.isEmpty() ||
                    java.time.Instant.ofEpochMilli(stamp).atZone(zone).hour in scope.dimensions.hours)
        }
        val portfolio = Portfolio(catalog.size, catalog.groupingBy { it.book.readingStatus }.eachCount(),
            observed.count { it in hashById.values }, catalog.count { it.book.contentHash !in observed },
            observed.count { it !in hashById.values }, finishedInWindow,
            finished.count { it.book.readingStatusUpdatedAt <= 0L })
        val relationGroups = catalog.flatMap { doc ->
            val names = (doc.categories.orEmpty().lines().map { "Categoría: " + it.trim() }.filter { it != "Categoría: " } +
                doc.tags.orEmpty().lines().map { "Etiqueta: " + it.trim() }.filter { it != "Etiqueta: " }).distinct()
            names.map { it to doc.book }
        }.groupBy({ it.first }, { it.second }).mapNotNull { (label, books) ->
            val unique = books.distinctBy { it.contentHash }
            if (unique.size < 2) null else Relation(label, unique.map { it.title }.sorted())
        }.sortedBy { it.label }
        return Result(dimension { listOfNotNull(it.book.authors) },
            dimension { it.categories.orEmpty().lines() }, dimension { it.tags.orEmpty().lines() },
            diary, portfolio, relationGroups,
            dimension { listOfNotNull(com.javierrb35.bibliotecaia.data.ReadingBibliographicProfile.from(it)?.language) },
            dimension { listOfNotNull(com.javierrb35.bibliotecaia.data.ReadingBibliographicProfile.from(it)?.era) })
    }
}
