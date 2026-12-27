package com.javierrb35.bibliotecaia.reader.gestures

/**
 * The lines of several texts placed one under another, numbered as if they were one text, so
 * that [ReaderPaging] can turn a page from the end of a chapter into the next one. Coordinates
 * start at [origin], the first line of the first text; the space between two texts belongs to
 * no line.
 */
class ColumnLines(private val parts: List<Part>) {
    /** [top]: where its first line starts in the column. The rest is what an android Layout tells. */
    class Part(val top: Int, val count: Int, val lineTop: (Int) -> Int, val lineBottom: (Int) -> Int,
               val lineForVertical: (Int) -> Int) {
        companion object {
            /** Something that is never cut, such as the separator between two chapters. */
            fun single(top: Int, height: Int) = Part(top, 1, { 0 }, { height }, { 0 })
        }
    }

    val origin: Int = parts.firstOrNull()?.top ?: 0
    private val firstLine = IntArray(parts.size)
    val lineCount: Int

    init {
        var total = 0
        parts.forEachIndexed { index, part ->
            firstLine[index] = total
            total += part.count
        }
        lineCount = total
    }

    private fun partOf(line: Int): Int {
        var at = 0
        while (at + 1 < parts.size && firstLine[at + 1] <= line) at++
        return at
    }

    fun lineTop(line: Int): Int = partOf(line).let {
        parts[it].top - origin + parts[it].lineTop(line - firstLine[it])
    }

    fun lineBottom(line: Int): Int = partOf(line).let {
        parts[it].top - origin + parts[it].lineBottom(line - firstLine[it])
    }

    /** The line at that height or, between two texts, the last one above it. */
    fun lineForVertical(y: Int): Int {
        var at = 0
        while (at + 1 < parts.size && parts[at + 1].top - origin <= y) at++
        val part = parts[at]
        val line = part.lineForVertical((y - (part.top - origin)).coerceAtLeast(0))
        return firstLine[at] + line.coerceIn(0, (part.count - 1).coerceAtLeast(0))
    }
}
