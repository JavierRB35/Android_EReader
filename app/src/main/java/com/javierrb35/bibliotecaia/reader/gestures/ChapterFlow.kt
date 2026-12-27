package com.javierrb35.bibliotecaia.reader.gestures

/**
 * Scrolls through a row of pages as if they were one: each page scrolls inside itself and, at its
 * end, the next one follows it from below, with a separator between them. Every page is as tall
 * as the screen, so two at most are visible. Arithmetic only: [Pages] does the moving.
 */
class ChapterFlow(private val pages: Pages) {
    interface Pages {
        /** Height of the screen, and of every page. */
        val height: Int
        /** Loaded and able to be shown. False outside the book. */
        fun ready(index: Int): Boolean
        /** How far a page is scrolled inside itself, and how far it can be. */
        fun offset(index: Int): Int
        fun end(index: Int): Int
        fun scroll(index: Int, to: Int)
        /** Height of the separator between a page and the next one. */
        fun gap(index: Int): Int
    }

    /** The page at the top of the screen. */
    var top = 0
        private set
    /** How far that page has gone up to let the next one in; 0 while it fills the screen. */
    var shift = 0
        private set

    fun reset(index: Int) {
        top = index
        shift = 0
    }

    /** From the top of a page to the top of the next one, once the first is at its end. */
    fun stride(index: Int): Int = pages.height + pages.gap(index)

    /** Moves the text up ([dy] > 0) or down. Returns what could be moved: less at the ends of the book. */
    fun scrollBy(dy: Int): Int = if (dy >= 0) forwards(dy) else -backwards(-dy)

    private fun forwards(wanted: Int): Int {
        var left = wanted
        while (left > 0 && pages.ready(top)) {
            val at = pages.offset(top)
            val inside = minOf(left, pages.end(top) - at)
            if (inside > 0) {
                pages.scroll(top, at + inside)
                left -= inside
                continue
            }
            if (!pages.ready(top + 1)) break
            // A new page is always entered by its beginning.
            if (shift == 0) pages.scroll(top + 1, 0)
            val stride = stride(top)
            val step = minOf(left, stride - shift).coerceAtLeast(0)
            shift += step
            left -= step
            if (shift >= stride) reset(top + 1)
        }
        return wanted - left
    }

    private fun backwards(wanted: Int): Int {
        var left = wanted
        while (left > 0) {
            if (shift > 0) {
                // The page below may have been scrolled on its own, by a selection for instance.
                val below = if (pages.ready(top + 1)) pages.offset(top + 1) else 0
                val inside = minOf(left, below)
                if (inside > 0) pages.scroll(top + 1, below - inside)
                val step = minOf(left - inside, shift)
                shift -= step
                left -= inside + step
                continue
            }
            if (!pages.ready(top)) break
            val at = pages.offset(top)
            if (at > 0) {
                val step = minOf(left, at)
                pages.scroll(top, at - step)
                left -= step
                continue
            }
            if (!pages.ready(top - 1)) break
            // Backwards, a page is entered by its end.
            pages.scroll(top - 1, pages.end(top - 1))
            top -= 1
            shift = stride(top)
        }
        return wanted - left
    }
}
