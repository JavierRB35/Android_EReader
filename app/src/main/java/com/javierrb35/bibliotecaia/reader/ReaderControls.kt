package com.javierrb35.bibliotecaia.reader

import android.content.Context
import android.graphics.Color
import android.content.res.ColorStateList
import android.text.TextUtils
import android.widget.LinearLayout
import com.google.android.material.button.MaterialButton

/**
 * At the very start of a text there is nothing left to scroll, so the bar would hide the first lines.
 * While it is on screen the page is drawn lower: no layout, no scroll, the reading point stays.
 * A chapter opens either at the top or, from the index, with its first line at the edge (scrolled
 * by the padding): in both cases that line ends up right below the bar.
 * The text moves, not the scroll: a drag puts the bar away, and a scroll that moves under the
 * finger takes that for a drag backwards.
 */
internal fun clearTopBar(scroll: android.view.View, text: android.view.View, bar: android.view.View, hidden: Boolean,
                         /** Where the first line starts: in a column of chapters, that of the visible one. */
                         firstLine: Int = text.paddingTop) {
    text.translationY = if (hidden) 0f
        else (bar.height - kotlin.math.abs(scroll.scrollY - firstLine)).coerceAtLeast(0).toFloat()
}

/** One reader action: icon over label. Five of them share the width, so none is cut on a narrow phone. */
internal class ReaderControl(context: Context, icon: Int, label: String, action: () -> Unit) :
    MaterialButton(context, null, com.google.android.material.R.attr.borderlessButtonStyle) {
    init {
        val density = resources.displayMetrics.density
        setIconResource(icon)
        iconGravity = ICON_GRAVITY_TOP
        iconSize = (22 * density).toInt()
        iconPadding = (2 * density).toInt()
        text = label
        isAllCaps = false
        textSize = 12f
        letterSpacing = 0f
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        minWidth = 0
        minimumWidth = 0
        minHeight = (56 * density).toInt()
        insetTop = 0
        insetBottom = 0
        setPadding(0, (4 * density).toInt(), 0, (4 * density).toInt())
        setOnClickListener { action() }
    }

    fun paint(palette: ReaderPalette) {
        backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
        rippleColor = ColorStateList.valueOf(palette.accent and 0x00ffffff or 0x33000000)
        setTextColor(palette.foreground)
        iconTint = ColorStateList.valueOf(palette.accent)
    }

    companion object {
        /** The whole width in equal parts. */
        fun row(context: Context, controls: List<ReaderControl>) = LinearLayout(context).apply {
            for (control in controls) addView(control, LinearLayout.LayoutParams(0, -2, 1f))
        }
    }
}
