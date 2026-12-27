package com.javierrb35.bibliotecaia.reader

import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import com.javierrb35.bibliotecaia.reader.annotations.SavedMarkScrollView

/** Los capítulos comparten un solo desplazamiento: dónde está cada texto dentro de él. */
internal object ColumnViews {
    fun scrollOf(view: View): SavedMarkScrollView {
        var at = view.parent
        while (at !is SavedMarkScrollView) at = requireNotNull(at) { "Text outside the reading column" }.parent
        return at
    }

    /** Position of a view inside the scrolled content. */
    fun top(view: View): Int {
        var y = 0
        var at = view
        while (at !is ScrollView) { y += at.top; at = at.parent as View }
        return y
    }

    /** What is left of the scroll position once the chapters above [view] are taken away. */
    fun scrolledInto(view: View): Int = scrollOf(view).scrollY - top(view)

    /** The texts of the column, in reading order. */
    fun texts(scroll: ScrollView): List<TextView> {
        val found = ArrayList<TextView>()
        fun visit(view: View) {
            if (view is TextView && view.isTextSelectable) found += view
            if (view is ViewGroup) for (i in 0 until view.childCount) visit(view.getChildAt(i))
        }
        visit(scroll)
        return found
    }

    /** The separators on screen now, by the title they announce. */
    fun announced(root: View): List<String> {
        val found = ArrayList<String>()
        fun visit(view: View) {
            if (view is ChapterSeparator && view.isShown && view.getGlobalVisibleRect(android.graphics.Rect()))
                found += view.title.toString()
            if (view is ViewGroup) for (i in 0 until view.childCount) visit(view.getChildAt(i))
        }
        visit(root)
        return found
    }
}
