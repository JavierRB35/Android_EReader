package com.javierrb35.bibliotecaia.reader.epub

/** Navigation follows EPUB spine resources, independent of viewport scroll position. */
internal object EpubChapterNavigation {
    fun chapterIndex(readingOrderUrls: List<String>, currentHref: String?): Int? {
        val href = currentHref?.substringBefore('#') ?: return null
        if (href.isBlank()) return null
        return readingOrderUrls.indexOfFirst {
            it.substringBefore('#') == href
        }.takeIf { it >= 0 }
    }

    /**
     * Which entry of the table of contents the reader is in: the last entry that opens the
     * current resource or, when that resource has no entry of its own, the last entry
     * before it in reading order. Null when it cannot be told.
     */
    fun currentTocIndex(
        tocHrefs: List<String>, readingOrderUrls: List<String>, currentHref: String?
    ): Int? {
        val current = chapterIndex(readingOrderUrls, currentHref) ?: return null
        var best: Int? = null
        var bestChapter = -1
        tocHrefs.forEachIndexed { index, href ->
            val chapter = chapterIndex(readingOrderUrls, href) ?: return@forEachIndexed
            if (chapter <= current && chapter >= bestChapter) { best = index; bestChapter = chapter }
        }
        // Several entries inside the current resource (sections): the first is the chapter itself.
        if (bestChapter == current) return tocHrefs.indexOfFirst { chapterIndex(readingOrderUrls, it) == current }
        return best
    }

    fun adjacentIndex(
        readingOrderUrls: List<String>, currentHref: String?, direction: Int
    ): Int? {
        if (direction != -1 && direction != 1) return null
        val current = chapterIndex(readingOrderUrls, currentHref) ?: return null
        return (current + direction).takeIf { it in readingOrderUrls.indices }
    }
}
