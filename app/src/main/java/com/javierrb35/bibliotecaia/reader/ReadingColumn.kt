package com.javierrb35.bibliotecaia.reader

import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.javierrb35.bibliotecaia.reader.annotations.SavedMarkScrollView

/** A piece of the book inside the column: a chapter file in EPUB, a block of text in MOBI. */
internal open class ColumnSection(val separator: ChapterSeparator, val text: TextView)

/**
 * The pieces around the reading point, one under another in a single scroll, so that the end of
 * a chapter runs into the next one. Only a few screens above and below are kept. What is added
 * or removed above the reader never moves the lines on screen.
 */
internal class ReadingColumn<S : ColumnSection>(private val scroll: SavedMarkScrollView) {
    val view = LinearLayout(scroll.context).apply { orientation = LinearLayout.VERTICAL }
    private val list = ArrayList<S>()
    val sections: List<S> get() = list
    val first: S get() = list.first()
    val last: S get() = list.last()

    init {
        scroll.addView(view, android.widget.FrameLayout.LayoutParams(-1, -2))
        scroll.separators = { list.map { it.separator } }
    }

    fun append(section: S) {
        list += section
        view.addView(section.separator, LinearLayout.LayoutParams(-1, -2))
        view.addView(section.text, LinearLayout.LayoutParams(-1, -2))
    }

    fun prepend(section: S) {
        list.firstOrNull()?.let { scroll.keepInPlace(it.separator.takeIf(View::isShown) ?: it.text) }
        list.add(0, section)
        view.addView(section.separator, 0, LinearLayout.LayoutParams(-1, -2))
        view.addView(section.text, 1, LinearLayout.LayoutParams(-1, -2))
    }

    private fun remove(section: S) {
        list -= section
        scroll.remove(section.text)
        view.removeView(section.separator)
        view.removeView(section.text)
    }

    /** A jump to another place of the book starts the column again around [section]. */
    fun keepOnly(section: S) = list.filter { it !== section }.forEach(::remove)

    /** Where the first line of a section starts in the scrolled content. */
    fun textTop(section: S): Int = scroll.topInContent(section.text) + section.text.totalPaddingTop

    /** Where its last line ends. */
    fun textBottom(section: S): Int =
        scroll.topInContent(section.text) + section.text.height - section.text.totalPaddingBottom

    /** The scroll position that leaves the line of [offset] at the top; the section must be laid out. */
    fun lineTop(section: S, offset: Int): Int {
        val layout = section.text.layout ?: return 0
        return textTop(section) + layout.getLineTop(
            layout.getLineForOffset(offset.coerceIn(0, section.text.length())))
    }

    /** First character of the line at the top of the screen, inside that section. */
    fun offsetAtTop(section: S): Int {
        val layout = section.text.layout ?: return 0
        return layout.getLineStart(layout.getLineForVertical(
            (scroll.scrollY - textTop(section)).coerceAtLeast(0)))
    }

    /** The section of the line at the top of the screen; [readable] leaves out those without text. */
    fun reading(readable: (S) -> Boolean = { true }): S? =
        list.firstOrNull { readable(it) && textBottom(it) > scroll.scrollY } ?: list.lastOrNull(readable)

    val laidOut: Boolean
        get() = scroll.height > 0 && !scroll.isLayoutRequested && !view.isLayoutRequested &&
            list.all { it.text.layout != null && !it.text.isLayoutRequested }

    private val below get() = view.height - scroll.scrollY - scroll.height

    /** Fewer than [screens] of text are left under the visible one. */
    fun shortBelow(screens: Int = AHEAD): Boolean = laidOut && below < scroll.height * screens
    fun shortAbove(screens: Int = AHEAD): Boolean = laidOut && scroll.scrollY < scroll.height * screens

    /** Lets go of what is far away. Call it only while nothing moves. */
    fun trim(keep: S) {
        if (!laidOut) return
        val far = scroll.height * FAR
        while (list.size > 1 && first !== keep && textBottom(first) < scroll.scrollY - far) {
            scroll.keepInPlace(keep.text)
            remove(first)
        }
        while (list.size > 1 && last !== keep && textTop(last) > scroll.scrollY + scroll.height + far) remove(last)
    }

    private companion object {
        const val AHEAD = 2
        const val FAR = 5
    }
}
