package com.javierrb35.bibliotecaia.reader

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Typeface
import android.view.Window
import android.view.WindowManager
import android.widget.TextView
import com.javierrb35.bibliotecaia.ui.EditorialTypeface

/**
 * How a page looks, shared by EPUB and MOBI. Only the letter size stays with each
 * reader (they store it in different units). Kept in the EPUB reader's preferences,
 * where the common theme already lived.
 */
internal data class ReaderLook(
    val theme: Int, val serif: Boolean, val spacing: Int, val margins: Int,
    /** 0.01..1, or [SYSTEM_BRIGHTNESS] to follow the phone. */
    val brightness: Float, val volumeKeys: Boolean
) {
    val palette get() = ReaderPalette.at(theme)
    /** Readium's equivalents of the same three steps. */
    val lineHeight get() = LINE_HEIGHT[spacing]
    val pageMargins get() = PAGE_MARGINS[margins]

    /** Same page in both native readers. Every setter here only asks for layout if it changes something. */
    fun applyTo(text: TextView, topDp: Int, bottomDp: Int) {
        val metrics = text.resources.displayMetrics
        fun px(dp: Int) = (dp * metrics.density).toInt()
        val side = px(sideMargin(margins, text.resources.configuration.screenWidthDp))
        text.setPadding(side, px(topDp), side, px(bottomDp))
        text.setLineSpacing(px(EXTRA_DP[spacing]).toFloat(), MULTIPLIER[spacing])
        val face = if (serif) EditorialTypeface.serif(text.context) else Typeface.SANS_SERIF
        if (text.typeface != face) text.typeface = face
        text.setTextColor(palette.foreground)
        text.setHighlightColor(if (palette.light) 0x55C7A264 else 0x66D4B483)
    }

    fun applyBrightness(window: Window) {
        val wanted = if (brightness <= 0f) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            else brightness.coerceIn(MIN_BRIGHTNESS, 1f)
        val attributes = window.attributes
        if (attributes.screenBrightness == wanted) return
        attributes.screenBrightness = wanted
        window.attributes = attributes
    }

    companion object {
        const val PREFERENCES = "epub_reader"
        const val SYSTEM_BRIGHTNESS = -1f
        const val MIN_BRIGHTNESS = .01f
        private const val WIDEST_COLUMN_DP = 640
        private val EXTRA_DP = intArrayOf(2, 6, 11)
        private val MULTIPLIER = floatArrayOf(1f, 1.1f, 1.25f)
        private val LINE_HEIGHT = doubleArrayOf(1.35, 1.55, 1.85)
        private val SIDE_DP = intArrayOf(14, 24, 40)
        private val PAGE_MARGINS = doubleArrayOf(.7, 1.2, 2.0)

        fun preferences(context: Context): SharedPreferences =
            context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

        fun read(context: Context): ReaderLook = preferences(context).let {
            ReaderLook(
                theme = ReaderDialogs.themeIndex(context), serif = it.getBoolean("serif", true),
                spacing = it.getInt("line_spacing", 1).coerceIn(0, 2),
                margins = it.getInt("margins", 1).coerceIn(0, 2),
                brightness = it.getFloat("brightness", SYSTEM_BRIGHTNESS),
                volumeKeys = it.getBoolean("volume_keys", false))
        }

        /** On a tablet or in landscape the lines stop growing: beyond this width the eye loses the next one. */
        fun sideMargin(step: Int, screenWidthDp: Int): Int =
            maxOf(SIDE_DP[step.coerceIn(0, 2)], (screenWidthDp - WIDEST_COLUMN_DP) / 2)
    }
}
