package com.javierrb35.bibliotecaia.analytics

/** A transient observation of visible text, never persisted or sent to a provider. */
internal data class ReadingViewport(val section: String, val start: Int, val end: Int, val units: Int) {
    init { require(section.isNotBlank() && start >= 0 && end > start && units > 0) }
}

/**
 * Conservative estimate, not attention, comprehension or completed reading.
 * Learns only from forward, nearby view changes with uninterrupted credited time.
 * Missing text keeps the historical fallback; navigation jumps are never pace samples.
 */
internal class AdaptiveReadingEstimate {
    private var viewport: ReadingViewport? = null
    private var creditedMs = 0L
    private var continuous = true
    private var unitsPerMinute = 180.0
    private var previousBudget = FALLBACK_MS

    fun credit(ms: Long) {
        if (ms > 0) creditedMs = (creditedMs + ms.coerceAtMost(MAX_MS)).coerceAtMost(MAX_MS)
    }

    fun interrupt() {
        viewport = null
        creditedMs = 0
        continuous = false
    }

    fun budget(view: ReadingViewport?, deliberateMove: Boolean): Long {
        val old = viewport
        if (view != old) {
            if (view != null && old != null && deliberateMove && continuous &&
                old.section == view.section && creditedMs in 5_000L..240_000L &&
                creditedMs < previousBudget) {
                val width = old.end - old.start
                val advance = view.start.toLong() - old.start
                // Reject small flicks, backwards navigation and search/chapter jumps.
                if (advance * 2 >= width && advance * 2 <= width.toLong() * 3) {
                    val traversed = old.units.toDouble() * advance / width
                    val observed = traversed * 60_000.0 / creditedMs
                    if (observed in 60.0..600.0) {
                        unitsPerMinute = unitsPerMinute * 0.75 + observed * 0.25
                    }
                }
            }
            viewport = view
            creditedMs = 0
            continuous = true
        }
        previousBudget = if (view == null) FALLBACK_MS else
            (15_000.0 + view.units.coerceAtMost(20_000) * 60_000.0 / unitsPerMinute * 1.75)
                .toLong().coerceIn(MIN_MS, MAX_MS)
        return previousBudget
    }

    companion object {
        const val FALLBACK_MS = 180_000L
        const val MIN_MS = 30_000L
        const val MAX_MS = 300_000L

        /** Scan only the supplied visible range, without copying the full chapter.
         * Ideographs count individually; all other letter/digit runs count once. */
        fun units(text: CharSequence, start: Int, end: Int): Int {
            require(start in 0..text.length && end in start..text.length)
            var count = 0
            var inWord = false
            var at = start
            while (at < end) {
                val code = Character.codePointAt(text, at)
                val ideograph = Character.isIdeographic(code)
                val word = Character.isLetterOrDigit(code)
                if (ideograph || (word && !inWord)) count++
                inWord = word && !ideograph
                at += Character.charCount(code)
            }
            return count
        }
    }
}
