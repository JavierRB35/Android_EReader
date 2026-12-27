package com.javierrb35.bibliotecaia.reader.mobi

/**
 * How the single text of a MOBI is laid out: consecutive blocks, small enough to be drawn at
 * once, that together show every character. Offsets into the text never change, so positions
 * and marks saved by earlier versions stay where they were.
 */
internal object MobiBlocks {
    /** A chapter of the book: where its text starts and the title that announces it. */
    data class Chapter(val start: Int, val title: String)

    /** [start] until [end] of the text. [title] only when a chapter begins here. */
    data class Block(val start: Int, val end: Int, val title: String?)

    private const val MAX_TITLE = 90
    private val spaces = Regex("\\s+")

    /**
     * The breaks of the original file that open a chapter: those followed by a short line, its
     * title. A break before running text (a page of the paper edition, a plate) names nothing.
     */
    fun chapters(text: String, breaks: List<Int>): List<Chapter> {
        val found = ArrayList<Chapter>()
        for (at in breaks.sorted()) {
            var start = at.coerceIn(0, text.length)
            while (start < text.length && (text[start].isWhitespace() || text[start] == IMAGE)) start++
            if (start >= text.length || start <= (found.lastOrNull()?.start ?: -1)) continue
            val end = text.indexOf('\n', start).let { if (it < 0) text.length else it }
            val title = text.substring(start, end).replace(IMAGE, ' ').replace(spaces, " ").trim()
            // At the very end there is no chapter to open.
            if (title.isEmpty() || title.length > MAX_TITLE || end >= text.length) continue
            found += Chapter(start, title)
        }
        return found
    }

    /**
     * Cuts at every chapter and, inside a long one, at a line end near [size]. The line break at
     * the cut is not drawn: two texts one under another already are on different lines.
     */
    fun split(text: String, chapters: List<Chapter>, size: Int): List<Block> {
        if (text.isEmpty()) return emptyList()
        val blocks = ArrayList<Block>()
        val starts = (listOf(Chapter(0, "")) + chapters.filter { it.start in 1 until text.length })
        starts.forEachIndexed { index, chapter ->
            val limit = starts.getOrNull(index + 1)?.start ?: text.length
            var at = chapter.start
            var title = chapter.title.takeIf(String::isNotEmpty)
            while (at < limit) {
                val cut = if (limit - at <= size + size / 4) limit else cutNear(text, at, at + size, limit)
                // A chapter ends without the blank lines that the separator now replaces.
                var end = cut
                if (cut == limit && limit < text.length) while (end > at + 1 && text[end - 1].isWhitespace()) end--
                else if (cut < limit && text[cut - 1] == '\n') end = cut - 1
                blocks += Block(at, end.coerceAtLeast(at), title)
                title = null
                at = cut
            }
        }
        return blocks
    }

    /** Just after a line break close to [wanted]; after a space, or anywhere, when there is none. */
    private fun cutNear(text: String, from: Int, wanted: Int, limit: Int): Int {
        val back = text.lastIndexOf('\n', wanted - 1)
        if (back > from + (wanted - from) / 2) return back + 1
        val ahead = text.indexOf('\n', wanted)
        if (ahead in 0 until minOf(limit - 1, wanted + (wanted - from) / 2)) return ahead + 1
        val space = text.lastIndexOf(' ', wanted - 1)
        if (space > from + (wanted - from) / 2) return space + 1
        // Never split a UTF-16 surrogate pair between views or saved locators.
        return if (Character.isLowSurrogate(text[wanted])) wanted - 1 else wanted
    }

    /** The block that shows [offset]; a line break left out at a cut belongs to the block before it. */
    fun indexOf(blocks: List<Block>, offset: Int): Int =
        blocks.indexOfLast { it.start <= offset }.coerceAtLeast(0)

    /** What Android's HTML parser leaves in place of an image. */
    private const val IMAGE = '\uFFFC'
}
