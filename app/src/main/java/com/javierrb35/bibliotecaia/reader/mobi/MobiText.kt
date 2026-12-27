package com.javierrb35.bibliotecaia.reader.mobi

import android.text.Editable
import android.text.Html
import android.text.Spanned
import android.text.style.RelativeSizeSpan

/** The readable text of a MOBI and where its original file breaks into chapters. */
internal class MobiText(val text: String, val chapters: List<MobiBlocks.Chapter>) {
    private class Break

    companion object {
        /** Android's parser draws h1 and h2 at least this large; smaller titles are sections. */
        private const val CHAPTER_TITLE = 1.4f

        /**
         * Html's parser creates no browser and cannot execute scripts or fetch images. The tag
         * handler only notes positions: the text is, character by character, the usual one.
         */
        fun parse(html: String): MobiText {
            val spanned = Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY, null) { opening, tag, output, _ ->
                if (opening && tag.endsWith("pagebreak", ignoreCase = true)) mark(output)
            }
            val whole = spanned.toString()
            val text = whole.trim()
            val lead = whole.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
            fun <T> places(type: Class<T>, accept: (T) -> Boolean = { true }): List<Int> =
                spanned.getSpans(0, spanned.length, type).filter(accept)
                    .map { (spanned.getSpanStart(it) - lead).coerceAtLeast(0) }
            val breaks = MobiBlocks.chapters(text, places(Break::class.java))
            // Without page breaks, the main titles of the text are the only sign of a chapter.
            val chapters = if (breaks.size > 1) breaks else MobiBlocks.chapters(text,
                places(RelativeSizeSpan::class.java) { it.sizeChange >= CHAPTER_TITLE })
            return MobiText(text, chapters)
        }

        private fun mark(output: Editable) =
            output.setSpan(Break(), output.length, output.length, Spanned.SPAN_MARK_MARK)
    }
}
