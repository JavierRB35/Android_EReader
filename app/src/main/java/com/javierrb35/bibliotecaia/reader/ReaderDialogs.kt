package com.javierrb35.bibliotecaia.reader

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.InsetDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.shape.MaterialShapeDrawable
import com.javierrb35.bibliotecaia.R
import com.javierrb35.bibliotecaia.reader.epub.EpubReaderActivity
import com.javierrb35.bibliotecaia.reader.mobi.MobiReaderActivity

/**
 * Dialogs opened from a reader follow the reading theme (revisión UX 1.0): with
 * Sepia or Claro they were still the app's dark graphite. Dark themes and every
 * other screen keep the app's own dialog style untouched.
 */
object ReaderDialogs {
    /** Use instead of `MaterialAlertDialogBuilder(context)` wherever a reader may be the host. */
    @JvmStatic
    fun builder(context: Context): MaterialAlertDialogBuilder {
        val palette = lightPalette(context) ?: return MaterialAlertDialogBuilder(context)
        return object : MaterialAlertDialogBuilder(context) {
            override fun create(): AlertDialog = super.create().also { dialog ->
                dialog.setOnShowListener { tint(dialog, palette) }
            }
        }
    }

    /** A dialog's text field, lined up with its title instead of touching the dialog's sides. */
    fun field(input: EditText): View = android.widget.FrameLayout(input.context).apply {
        val side = (20 * resources.displayMetrics.density).toInt()
        setPadding(side, 0, side, 0)
        addView(input)
    }

    /** For a dialog that sets its own show listener (which replaces the builder's). */
    @JvmStatic
    fun applyTo(dialog: AlertDialog, context: Context) {
        lightPalette(context)?.let { tint(dialog, it) }
    }

    /** The light reading palette in use, or null when the app's dark dialog already fits. */
    internal fun lightPalette(context: Context): ReaderPalette? {
        if (context !is EpubReaderActivity && context !is MobiReaderActivity) return null
        return palette(themeIndex(context)).takeIf { it.light }
    }

    internal fun palette(index: Int) = ReaderPalette.at(index.coerceIn(0, 3))

    /** One reading theme for every format; MOBI's own older choice is the fallback. */
    internal fun themeIndex(context: Context): Int {
        val shared = context.getSharedPreferences("epub_reader", Context.MODE_PRIVATE)
        return (if (shared.contains("theme")) shared.getInt("theme", 0)
        else context.getSharedPreferences("mobi_reader", Context.MODE_PRIVATE).getInt("theme", 0))
            .coerceIn(0, 3)
    }

    /**
     * One row of a reader's «Notas» list: what it is and the marked passage and, underneath,
     * what the reader wrote. Before, a note with a passage never showed its own text.
     */
    internal fun annotationLines(kind: String, quote: String, body: String): Pair<String, String?> {
        fun clean(value: String) = value.trim().replace(Regex("\\s+"), " ")
        val name = when (kind) { "HIGHLIGHT" -> "Subrayado"; "BOOKMARK" -> "Marcador"; else -> "Nota" }
        val passage = clean(quote); val written = clean(body)
        return when {
            passage.isNotEmpty() -> "$name · «${passage.take(100)}»" to written.take(160).ifEmpty { null }
            written.isNotEmpty() -> "$name · ${written.take(160)}" to null
            else -> "$name · Punto de lectura" to null
        }
    }

    internal fun annotationLabel(kind: String, quote: String, body: String): CharSequence {
        val (first, second) = annotationLines(kind, quote, body)
        if (second == null) return first
        return android.text.SpannableString("$first\n$second").apply {
            setSpan(android.text.style.RelativeSizeSpan(0.88f), first.length + 1, length, 0)
            setSpan(android.text.style.StyleSpan(android.graphics.Typeface.ITALIC), first.length + 1, length, 0)
        }
    }

    /** Same painting for the four themes, for a panel that changes the theme while it is open. */
    internal fun repaint(dialog: AlertDialog, palette: ReaderPalette) = tint(dialog, palette)

    /**
     * Chrome, text, accent and secondary colours of the screen that opens a panel: the reading
     * theme inside a reader, the app's own colours anywhere else.
     */
    @JvmStatic
    fun panelColors(context: Context): IntArray =
        if (context is EpubReaderActivity || context is MobiReaderActivity)
            palette(themeIndex(context)).let { intArrayOf(it.chrome, it.foreground, it.accent, it.secondary) }
        else intArrayOf(context.getColor(R.color.bia_surface), context.getColor(R.color.bia_text),
            context.getColor(R.color.bia_accent), context.getColor(R.color.bia_text_secondary))

    private fun tint(dialog: AlertDialog, palette: ReaderPalette) {
        val decor = dialog.window?.decorView ?: return
        val shape = (decor.background as? InsetDrawable)?.drawable as? MaterialShapeDrawable
        if (shape != null) shape.fillColor = ColorStateList.valueOf(palette.chrome)
        else decor.setBackgroundColor(palette.chrome)
        paint(decor, palette)
    }

    private fun paint(view: View, palette: ReaderPalette) {
        when (view) {
            is Button -> view.setTextColor(palette.accent)
            is EditText -> {
                view.setTextColor(palette.foreground)
                view.setHintTextColor(palette.secondary)
                view.backgroundTintList = ColorStateList.valueOf(palette.secondary)
            }
            is TextView -> view.setTextColor(palette.foreground)
            is ViewGroup -> {
                // List rows are created while scrolling: paint each one as it arrives.
                if (view is ListView) view.setOnHierarchyChangeListener(
                    object : ViewGroup.OnHierarchyChangeListener {
                        override fun onChildViewAdded(parent: View?, child: View?) {
                            child?.let { paint(it, palette) }
                        }
                        override fun onChildViewRemoved(parent: View?, child: View?) {}
                    })
                for (i in 0 until view.childCount) paint(view.getChildAt(i), palette)
            }
        }
    }
}
