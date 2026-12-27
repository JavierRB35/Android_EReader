package com.javierrb35.bibliotecaia.reader

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import com.javierrb35.bibliotecaia.ui.EditorialTypeface

/** Between the end of a chapter and the next one: two thin rules and the title that begins. */
internal class ChapterSeparator(context: Context) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private val rules = List(2) { View(context) }
    private val label = TextView(context).apply {
        textSize = 19f
        typeface = EditorialTypeface.serif(context)
        gravity = Gravity.CENTER
        maxLines = 4
        ellipsize = android.text.TextUtils.TruncateAt.END
        setPadding(0, px(14), 0, px(14))
    }
    val title: CharSequence get() = label.text

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(px(32), px(20), px(32), px(20))
        addView(rules[0], LayoutParams(px(72), px(1)))
        addView(label, LayoutParams(-1, -2))
        addView(rules[1], LayoutParams(px(72), px(1)))
        ViewCompat.setAccessibilityHeading(this, true)
        show(null)
    }

    /** Null hides it: the text above and the text below belong to the same chapter. */
    fun show(title: String?) {
        label.text = title.orEmpty()
        contentDescription = title?.let { "Empieza: $it" }
        visibility = if (title.isNullOrBlank()) GONE else VISIBLE
    }

    fun paint(palette: ReaderPalette) {
        label.setTextColor(palette.accent)
        rules.forEach { it.setBackgroundColor(palette.secondary) }
    }

    private fun px(dp: Int) = (dp * density).toInt()
}
