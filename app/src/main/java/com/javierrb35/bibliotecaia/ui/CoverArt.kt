package com.javierrb35.bibliotecaia.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import androidx.core.graphics.ColorUtils
import com.javierrb35.bibliotecaia.R
import com.javierrb35.bibliotecaia.data.BookEntity

/**
 * A plain cloth binding for books without a cover: colour, frame and lettering, never an
 * invented picture. The colour comes from the author, so their books look like a set.
 */
internal object CoverArt {
    /** Dark dyes: `bia_text` keeps a contrast above 7:1 on every one (CoverArtTest). */
    internal val CLOTHS = intArrayOf(
        0xff4a2c2a.toInt(), 0xff2f4034.toInt(), 0xff2b3a4e.toInt(), 0xff4b3b22.toInt(),
        0xff3e2f4a.toInt(), 0xff264448.toInt(), 0xff54332a.toInt(), 0xff3b3d35.toInt())

    fun cloth(authors: String?, title: String): Int {
        val key = authors?.trim()?.lowercase()?.takeIf(String::isNotEmpty) ?: title.trim().lowercase()
        return CLOTHS[Math.floorMod(key.hashCode(), CLOTHS.size)]
    }

    /** [framed]: the gilt line, only where the cover is large enough to carry it. */
    fun binding(context: Context, book: BookEntity, framed: Boolean): Drawable {
        val density = context.resources.displayMetrics.density
        val cloth = cloth(book.authors, book.title)
        val fill = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(ColorUtils.blendARGB(cloth, Color.BLACK, .35f), cloth, cloth, cloth))
        if (!framed) return fill
        val line = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            setStroke((density + .5f).toInt().coerceAtLeast(1), context.getColor(R.color.bia_accent_low))
        }
        return LayerDrawable(arrayOf(fill, line)).apply {
            val inset = (5 * density).toInt()
            setLayerInset(1, inset, inset, inset, inset)
        }
    }

    /**
     * The book page takes a hint of its cover's colour at the top and fades to the app's
     * background. Never lighter than [AMBIENT_LIGHTNESS]: the title over it must stay readable.
     */
    fun ambient(context: Context, color: Int): Drawable {
        val base = context.getColor(R.color.bia_background)
        return GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(ambientColor(color), base, base, base))
    }

    internal fun ambientColor(color: Int): Int {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(color, hsl)
        hsl[1] = hsl[1].coerceAtMost(.45f)
        hsl[2] = hsl[2].coerceAtMost(AMBIENT_LIGHTNESS)
        return ColorUtils.HSLToColor(hsl)
    }

    /** Colourful pixels weigh more: a white cover with a red title gives a red hint, not grey. */
    fun averageColor(cover: Bitmap): Int {
        val small = Bitmap.createScaledBitmap(cover, 12, 18, true)
        val pixels = IntArray(12 * 18)
        small.getPixels(pixels, 0, 12, 0, 0, 12, 18)
        var red = 0.0; var green = 0.0; var blue = 0.0; var total = 0.0
        val hsv = FloatArray(3)
        for (pixel in pixels) {
            Color.colorToHSV(pixel, hsv)
            val weight = .05 + hsv[1] * hsv[2]
            red += Color.red(pixel) * weight
            green += Color.green(pixel) * weight
            blue += Color.blue(pixel) * weight
            total += weight
        }
        return Color.rgb((red / total).toInt(), (green / total).toInt(), (blue / total).toInt())
    }

    private const val AMBIENT_LIGHTNESS = .2f
}
