package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** One ordered pass. State grows with output days/books/dimensions, not heartbeat events.
 * Distinct session counts are supplied by the disk-backed snapshot, never a history-sized set.
 */
internal class ReadingAggregate(
    documents: List<CatalogSearchDocument>,
    private val scope: ReadingDashboardView.Scope,
    private val zone: ZoneId,
    private val previousWindow: ReadingDashboardFacts.Window?
) {
    data class Result(val current: ReadingDashboardFacts.Facts, val previous: ReadingDashboardFacts.Facts?,
                      val byBook: List<Pair<String, Long>>, val insights: ReadingInsights.Result)
    private fun stamp(day: LocalDate) = day.atStartOfDay(zone).toInstant().toEpochMilli().coerceAtLeast(0)
    private val from = stamp(scope.window.from)
    private val until = stamp(scope.window.until)
    private val hashes = scope.dimensions.hashes(documents, scope.book)
    private val catalog = documents.filter { (scope.book == null || it.book.contentHash == scope.book) && scope.dimensions.matches(it) }
    private val catalogueHashes = catalog.map { it.book.contentHash }.toSet()
    private val catalogueIds = catalog.map { it.book.id }.toSet()
    private val base = ReadingInsights.calculate(documents, emptyList(), emptyList(), scope, zone)
    private val current = WindowAccumulator(scope.window)
    private val previous = previousWindow?.let { WindowAccumulator(it) }
    private val books = linkedMapOf<String, OrderedUnion>()
    private val dimensionUnions = linkedMapOf<Pair<Int, String>, OrderedUnion>()
    private val dimensionsByHash: Map<String, List<Pair<Int, String>>> = catalog.groupBy { it.book.contentHash }.mapValues { (_, docs) ->
        docs.flatMap { doc ->
            val profile = ReadingBibliographicProfile.from(doc)
            listOf(listOfNotNull(doc.book.authors), doc.categories.orEmpty().lines(),
                doc.tags.orEmpty().lines(), listOfNotNull(profile?.language), listOfNotNull(profile?.era))
                .flatMapIndexed { index, labels ->
                    labels.map(String::trim).filter(String::isNotBlank).distinct()
                        .ifEmpty { listOf("Sin clasificar") }.map { index to it }
                }
        }.distinct()
    }
    private val dailyBooks = sortedMapOf<LocalDate, MutableSet<String>>()
    private val notes = sortedMapOf<LocalDate, Int>()
    private var lastStart = -1L

    fun add(event: ReadingActivityEntity) {
        require(event.startMs >= lastStart) { "Effective events must be sorted by start time" }
        lastStart = event.startMs
        if ((hashes != null && event.bookHash !in hashes) || event.modality !in scope.mode.values) return
        current.add(event)
        previous?.add(event)
        if (!ReadingHourFilter.intersects(event, from, until, zone, scope.dimensions.hours)) return
        books.getOrPut(event.bookHash) { OrderedUnion(from, until, false) }.add(event.startMs, event.endMs)
        for (key in dimensionsByHash[event.bookHash].orEmpty())
            dimensionUnions.getOrPut(key) { OrderedUnion(from, until, false) }.add(event.startMs, event.endMs)
        for (slice in ReadingHourFilter.slices(maxOf(from, event.startMs), minOf(until, event.endMs), zone)) {
            if (scope.dimensions.hours.isNotEmpty() && slice.hour !in scope.dimensions.hours) continue
            val day = Instant.ofEpochMilli(slice.start).atZone(zone).toLocalDate()
            dailyBooks.getOrPut(day) { hashSetOf() }.add(event.bookHash)
        }
    }

    fun addNote(bookId: String?, createdAt: Long) {
        if (createdAt < from || createdAt >= until ||
            ((scope.book != null || scope.dimensions.catalogueActive) && bookId !in catalogueIds)) return
        val time = Instant.ofEpochMilli(createdAt).atZone(zone)
        if (scope.dimensions.hours.isEmpty() || time.hour in scope.dimensions.hours)
            notes[time.toLocalDate()] = (notes[time.toLocalDate()] ?: 0) + 1
    }

    fun finish(currentSessions: Int, previousSessions: Int = 0): Result {
        val facts = current.finish(currentSessions)
        val prior = previous?.finish(previousSessions)
        val byBook = books.map { (hash, union) -> hash to union.finish() }.sortedByDescending { it.second }
        val times = dimensionUnions.mapValues { it.value.finish() }
        fun dimensions(index: Int, values: List<ReadingInsights.Dimension>) = values.map {
            it.copy(observedMs = times[index to it.label])
        }.sortedWith(compareByDescending<ReadingInsights.Dimension> { it.observedMs ?: -1L }.thenBy { it.label })
        val observed = books.keys
        val insights = base.copy(
            authors = dimensions(0, base.authors), categories = dimensions(1, base.categories),
            tags = dimensions(2, base.tags), languages = dimensions(3, base.languages), eras = dimensions(4, base.eras),
            diary = (facts.dailyMs.keys + notes.keys).sortedDescending().map {
                ReadingInsights.DiaryDay(it, facts.dailyMs[it] ?: 0, dailyBooks[it]?.size ?: 0, notes[it] ?: 0)
            },
            portfolio = base.portfolio.copy(observedBooks = observed.count { it in catalogueHashes },
                noActivityRecord = catalog.count { it.book.contentHash !in observed },
                historyWithoutCatalogue = observed.count { it !in catalogueHashes }))
        return Result(facts, prior, byBook, insights)
    }

    private inner class WindowAccumulator(window: ReadingDashboardFacts.Window) {
        val start = stamp(window.from)
        val end = stamp(window.until)
        val union = OrderedUnion(start, end, true)
        val bookHashes = hashSetOf<String>()
        val modalities = linkedMapOf<String, OrderedUnion>()
        fun add(event: ReadingActivityEntity) {
            if (!ReadingHourFilter.intersects(event, start, end, zone, scope.dimensions.hours)) return
            union.add(event.startMs, event.endMs)
            bookHashes.add(event.bookHash)
            modalities.getOrPut(event.modality) { OrderedUnion(start, end, false) }.add(event.startMs, event.endMs)
        }
        fun finish(sessions: Int): ReadingDashboardFacts.Facts {
            val total = union.finish()
            return ReadingDashboardFacts.Facts(total, union.daily.size, bookHashes.size, sessions,
                union.daily.toMap(), bookHashes.isNotEmpty(), modalities.mapValues { it.value.finish() }, union.hours.toMap())
        }
    }

    /** Merges ordered intervals before dividing them into local hours. A long event can overlap
     * later short events; splitting each event before this union would break ordering. */
    private inner class OrderedUnion(val from: Long, val until: Long, val timeline: Boolean) {
        private var pendingStart = -1L
        private var pendingEnd = -1L
        private var total = 0L
        val daily = sortedMapOf<LocalDate, Long>()
        val hours = sortedMapOf<Int, Long>()
        fun add(originalStart: Long, originalEnd: Long) {
            val start = maxOf(from, originalStart)
            val end = minOf(until, originalEnd)
            if (start >= end) return
            if (pendingStart >= 0 && start <= pendingEnd) pendingEnd = maxOf(pendingEnd, end)
            else {
                flush()
                pendingStart = start
                pendingEnd = end
            }
        }
        private fun flush() {
            if (pendingStart < 0) return
            for (slice in ReadingHourFilter.slices(pendingStart, pendingEnd, zone)) {
                if (scope.dimensions.hours.isNotEmpty() && slice.hour !in scope.dimensions.hours) continue
                val duration = slice.end - slice.start
                total += duration
                if (timeline) {
                    val day = Instant.ofEpochMilli(slice.start).atZone(zone).toLocalDate()
                    daily[day] = (daily[day] ?: 0) + duration
                    hours[slice.hour] = (hours[slice.hour] ?: 0) + duration
                }
            }
            pendingStart = -1
            pendingEnd = -1
        }
        fun finish(): Long { flush(); return total }
    }
}
