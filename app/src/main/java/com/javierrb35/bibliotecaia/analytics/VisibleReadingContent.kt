package com.javierrb35.bibliotecaia.analytics

import android.graphics.Rect
import android.widget.TextView

/** Reads existing layout only. Does not scroll, select, mutate a locator or reopen a book. */
internal object VisibleReadingContent {
    fun from(view: TextView, section: String, baseOffset: Int = 0): ReadingViewport? {
        if (!view.isShown || view.isLayoutRequested || baseOffset < 0 || section.isBlank()) return null
        val layout = view.layout ?: return null
        val rect = Rect()
        if (!view.getLocalVisibleRect(rect) || rect.height() <= 0 || view.text.isEmpty()) return null
        val top = (rect.top - view.totalPaddingTop).coerceAtLeast(0)
        val bottom = (rect.bottom - view.totalPaddingTop - 1).coerceAtLeast(top)
        val start = layout.getLineStart(layout.getLineForVertical(top)).coerceIn(0, view.length())
        val end = layout.getLineEnd(layout.getLineForVertical(bottom)).coerceIn(start, view.length())
        // Bound processing per observation even with unusual layouts/very long lines.
        val limitedEnd = minOf(end.toLong(), start.toLong() + 16_384L).toInt()
        if (limitedEnd <= start || baseOffset.toLong() + limitedEnd > Int.MAX_VALUE) return null
        val units = AdaptiveReadingEstimate.units(view.text, start, limitedEnd)
        if (units == 0) return null
        return ReadingViewport(section, baseOffset + start, baseOffset + limitedEnd, units)
    }
}
