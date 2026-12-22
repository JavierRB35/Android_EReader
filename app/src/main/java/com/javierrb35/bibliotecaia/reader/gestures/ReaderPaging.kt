package com.javierrb35.bibliotecaia.reader.gestures

/**
 * One-screen page turns over a continuously scrolling text column. Targets always
 * fall on a line boundary, so no line is cut at the top and none is skipped.
 * Coordinates are scroll offsets; [padTop] is the text's own top padding.
 */
object ReaderPaging {
    /**
     * Scroll offset of the next screen, or null when [scrollY] already shows the end: the
     * last line is completely visible, even if some bottom padding is still below.
     */
    fun next(scrollY: Int, viewport: Int, padTop: Int, maxScroll: Int, lineCount: Int,
             lineTop: (Int) -> Int, lineBottom: (Int) -> Int, lineForVertical: (Int) -> Int): Int? {
        if (viewport <= 0 || lineCount <= 0 || scrollY >= maxScroll) return null
        val visibleBottom = scrollY + viewport - padTop
        if (lineBottom(lineCount - 1) <= visibleBottom) return null
        var line = lineForVertical((visibleBottom - 1).coerceAtLeast(0))
        // A line that is completely visible has been read; the first cut line opens the next screen.
        if (lineBottom(line) <= visibleBottom) line++
        val top = lineForVertical((scrollY - padTop).coerceAtLeast(0))
        if (line <= top) line = top + 1
        if (line >= lineCount) return maxScroll
        return (lineTop(line) + padTop).coerceIn(scrollY + 1, maxScroll)
    }

    /**
     * Scroll offset of the previous screen, or null when [scrollY] is already the start: a
     * chapter opens with its first line at the top, that is, at [padTop] and not at 0.
     */
    fun previous(scrollY: Int, viewport: Int, padTop: Int, lineCount: Int,
                 lineTop: (Int) -> Int, lineForVertical: (Int) -> Int): Int? {
        if (viewport <= 0 || lineCount <= 0 || scrollY <= padTop) return null
        val wanted = scrollY - padTop - viewport
        if (wanted <= 0) return 0
        var line = lineForVertical(wanted)
        // Never start above the wanted offset: the old first line must stay off-screen below.
        if (lineTop(line) < wanted) line++
        val target = lineTop(line.coerceAtMost(lineCount - 1)) + padTop
        return if (target < scrollY) target else (scrollY - viewport).coerceAtLeast(0)
    }
}
