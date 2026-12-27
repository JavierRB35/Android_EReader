package com.javierrb35.bibliotecaia.reader

/** Which title, if any, announces a piece of the book when the previous one runs into it. */
internal object ChapterBreak {
    /** A title found this close to the beginning names the whole piece. */
    const val LEADING = 400
    private val spaces = Regex("\\s+")

    /**
     * [entries]: contents entries that open in this file, with their place in it. [heading]: first
     * title of the text, with its place. Null when the book has contents and nothing starts here:
     * it is the same chapter, kept in several files, and nothing must interrupt it.
     */
    fun title(entries: List<Pair<Int, String>>, bookHasContents: Boolean,
              heading: Pair<Int, String>?, index: Int): String? {
        val named = entries.firstOrNull { it.first <= LEADING }?.second
            ?: heading?.takeIf { it.first <= LEADING }?.second
        val title = named?.replace(spaces, " ")?.trim()?.take(160)
        if (!title.isNullOrEmpty()) return title
        return if (bookHasContents) null else "Parte ${index + 1}"
    }
}
