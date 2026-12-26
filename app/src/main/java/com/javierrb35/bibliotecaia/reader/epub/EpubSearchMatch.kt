package com.javierrb35.bibliotecaia.reader.epub

/**
 * Which occurrence of a word a search result refers to. Results carry the words around the
 * match; jumping to the first equal word of the chapter opened the wrong passage.
 */
internal object EpubSearchMatch {
    private const val CONTEXT = 200

    fun offset(text: String, match: String, before: String?, after: String?): Int? {
        if (match.isEmpty()) return null
        val left = before.orEmpty().filterNot(Char::isWhitespace).takeLast(CONTEXT)
        val right = after.orEmpty().filterNot(Char::isWhitespace).take(CONTEXT)
        var best: Int? = null
        var bestScore = -1
        var at = text.indexOf(match, ignoreCase = true)
        while (at >= 0) {
            val score = sharedBefore(text, at, left) + sharedAfter(text, at + match.length, right)
            if (score > bestScore) { best = at; bestScore = score }
            at = text.indexOf(match, at + 1, ignoreCase = true)
        }
        return best
    }

    private fun sharedBefore(text: String, end: Int, context: String): Int {
        var at = end - 1
        var shared = 0
        while (at >= 0 && shared < context.length) {
            if (!text[at].isWhitespace()) {
                if (text[at] != context[context.length - 1 - shared]) return shared
                shared++
            }
            at--
        }
        return shared
    }

    private fun sharedAfter(text: String, start: Int, context: String): Int {
        var at = start
        var shared = 0
        while (at < text.length && shared < context.length) {
            if (!text[at].isWhitespace()) {
                if (text[at] != context[shared]) return shared
                shared++
            }
            at++
        }
        return shared
    }
}
