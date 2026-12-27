@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)

package com.javierrb35.bibliotecaia.reader.epub

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeTraversor
import org.jsoup.select.NodeVisitor
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.util.getOrElse
import java.io.IOException

/**
 * Native TextView reading surface. Unlike Readium's WebView selection, Android
 * owns the gesture, handles, magnifier and selection ActionMode exactly as in
 * Scriptura Android. The publication remains Readium-owned and unchanged.
 *
 * Only reflowable XHTML text is rendered here. Readers can switch to the
 * original Readium layout for images, tables and complex typography.
 */
internal object NativeEpubText {
    /** A title inside [Chapter.text]: [start] until [end], [level] 1..6. Styling only. */
    data class Heading(val start: Int, val end: Int, val level: Int)

    /**
     * [text] and every offset into it are exactly what they were before headings were
     * recorded: [headings] only says which of its lines were h1..h6 in the book.
     */
    data class Chapter(val href: String, val title: String, val text: String,
                       val headings: List<Heading> = emptyList(),
                       /** Where each element with an id starts: many books keep several chapters in one file. */
                       val anchors: Map<String, Int> = emptyMap()) {
        fun anchorOffset(href: String): Int? =
            href.substringAfter('#', "").takeIf(String::isNotEmpty)?.let(anchors::get)
    }

    internal class Parsed(val text: String, val headings: List<Heading>, val anchors: Map<String, Int>)

    private const val MAX_SOURCE_BYTES = 4 * 1024 * 1024
    private const val MAX_TEXT_CHARS = 700_000
    private val breaks = setOf(
        "p", "div", "section", "article", "header", "footer", "aside",
        "blockquote", "pre", "h1", "h2", "h3", "h4", "h5", "h6",
        "li", "ul", "ol", "dl", "dt", "dd", "table", "tr"
    )

    private val whitespace = Regex("[\\t\\r\\n ]+")
    private val aroundBreak = Regex(" *\\n *")
    private val manyBreaks = Regex("\\n{3,}")

    // Los últimos capítulos preparados del libro abierto: volver atrás, cambiar
    // de letra o alternar el diseño no repite la lectura ni el análisis.
    private const val REMEMBERED_CHAPTERS = 6
    private var rememberedFor = java.lang.ref.WeakReference<Publication>(null)
    private val remembered = object : LinkedHashMap<String, Chapter>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Chapter>?) =
            size > REMEMBERED_CHAPTERS
    }

    private fun recall(publication: Publication, href: String): Chapter? = synchronized(remembered) {
        if (rememberedFor.get() !== publication) null else remembered[href]
    }

    private fun remember(publication: Publication, chapter: Chapter) = synchronized(remembered) {
        if (rememberedFor.get() !== publication) {
            remembered.clear()
            rememberedFor = java.lang.ref.WeakReference(publication)
        }
        remembered[chapter.href] = chapter
    }

    suspend fun load(publication: Publication, link: Link): Chapter =
        recall(publication, link.url().toString()) ?: withContext(Dispatchers.IO) {
            val resource = publication.get(link.url())
                ?: throw IOException("No se encontró este capítulo en el EPUB.")
            val bytes = try {
                resource.read().getOrElse {
                    throw IOException("No se pudo leer el capítulo de la publicación.")
                }
            } finally {
                resource.close()
            }
            require(bytes.size <= MAX_SOURCE_BYTES) {
                "El capítulo es demasiado grande para la selección nativa."
            }
            val document = Jsoup.parse(bytes.inputStream(), null, "")
            document.select("script,style,iframe,object,embed,svg,form").remove()
            val body = document.body()
            val title = link.title?.takeIf(String::isNotBlank)
                ?: document.title().takeIf(String::isNotBlank)
                ?: "Capítulo"
            val parsed = parse(body)
            val text = parsed.text
            require(text.isNotBlank()) {
                "Este capítulo no tiene texto seleccionable. Usa «Diseño original»."
            }
            Chapter(link.url().toString(), title, text, parsed.headings, parsed.anchors).also { remember(publication, it) }
        }

    /** Deterministic normalization: offsets remain stable after reopening. */
    internal fun readableText(root: Element): String = readable(root).first

    private fun normalized(raw: String) = raw.replace(aroundBreak, "\n").replace(manyBreaks, "\n\n")

    /**
     * The same single traversal as always, which now also notes where each h1..h6 started
     * and ended. The text is built and normalized exactly as before; the titles are then
     * located in it (a whole line, at or before where the traversal saw them), so a title
     * that cannot be placed with certainty is simply left unstyled.
     */
    internal fun readable(root: Element): Pair<String, List<Heading>> =
        parse(root).let { it.text to it.headings }

    internal fun parse(root: Element): Parsed {
        val ids = LinkedHashMap<String, Int>()
        val result = StringBuilder()
        // level, start and end in the raw builder
        val seen = ArrayList<IntArray>()
        val open = ArrayDeque<IntArray>()
        NodeTraversor.traverse(object : NodeVisitor {
            override fun head(node: Node, depth: Int) {
                if (result.length > MAX_TEXT_CHARS) return
                when (node) {
                    is TextNode -> {
                        val value = node.text().replace(whitespace, " ")
                        if (value.isNotEmpty()) {
                            if (result.isNotEmpty() && !result.last().isWhitespace() &&
                                !value.first().isWhitespace()) result.append(' ')
                            result.append(value)
                        }
                    }
                    is Element -> {
                      val id = node.id().ifEmpty { if (node.normalName() == "a") node.attr("name") else "" }
                      if (id.isNotEmpty() && ids.size < MAX_ANCHORS) ids.putIfAbsent(id, result.length)
                      when (node.normalName()) {
                        "br" -> result.append('\n')
                        "hr" -> result.append("\n\n")
                        "li" -> result.append("\n• ")
                        else -> {
                            if (node.normalName() in breaks && result.isNotEmpty() &&
                                result.last() != '\n') result.append("\n\n")
                            headingLevel(node)?.let { open.addLast(intArrayOf(it, result.length, -1)) }
                        }
                      }
                    }
                }
            }
            override fun tail(node: Node, depth: Int) {
                if (node is Element && headingLevel(node) != null && open.isNotEmpty()) {
                    val heading = open.removeLast()
                    heading[2] = result.length
                    if (heading[2] > heading[1] && seen.size < MAX_HEADINGS) seen += heading
                }
                if (node is Element && node.normalName() in breaks &&
                    result.isNotEmpty() && result.last() != '\n') result.append("\n\n")
            }
        }, root)
        require(result.length <= MAX_TEXT_CHARS) { "El capítulo supera el límite de texto nativo." }
        val raw = result.toString()
        val text = normalized(raw).trim()
        return Parsed(text, locateHeadings(raw, text, seen), locateAnchors(raw, text, ids))
    }

    private const val MAX_HEADINGS = 200
    private const val MAX_ANCHORS = 20_000

    /**
     * Normalization only touches white space, so the n-th visible character is the same in
     * [raw] and in [text]: one pass over both turns every raw position into a text offset.
     */
    private fun locateAnchors(raw: String, text: String, ids: Map<String, Int>): Map<String, Int> {
        if (ids.isEmpty()) return emptyMap()
        val located = HashMap<String, Int>(ids.size * 2)
        var rawAt = 0
        var at = 0
        // The traversal records them in document order, so their positions only grow.
        for ((id, position) in ids) {
            while (rawAt < position && rawAt < raw.length) {
                if (!raw[rawAt].isWhitespace()) {
                    while (at < text.length && text[at].isWhitespace()) at++
                    at++
                }
                rawAt++
            }
            var start = at.coerceAtMost(text.length)
            while (start < text.length && text[start].isWhitespace()) start++
            located[id] = start.coerceAtMost(text.length)
        }
        return located
    }

    private fun headingLevel(node: Element): Int? = node.normalName().let { name ->
        if (name.length == 2 && name[0] == 'h' && name[1] in '1'..'6') name[1] - '0' else null
    }

    private fun locateHeadings(raw: String, text: String, seen: List<IntArray>): List<Heading> {
        val found = ArrayList<Heading>()
        var cursor = 0
        for ((level, rawStart, rawEnd) in seen.sortedBy { it[1] }) {
            val title = normalized(raw.substring(rawStart, rawEnd)).trim()
            if (title.isEmpty() || title.length > 400) continue
            // Normalization only ever removes characters, so the title cannot sit later
            // than the traversal saw it; take the closest whole-line match before that.
            var at = text.lastIndexOf(title, rawStart.coerceAtMost(text.length))
            while (at >= cursor) {
                val end = at + title.length
                val wholeLine = (at == 0 || text[at - 1] == '\n') && (end == text.length || text[end] == '\n')
                if (wholeLine) break
                at = if (at == 0) -1 else text.lastIndexOf(title, at - 1)
            }
            if (at < cursor) continue
            found += Heading(at, at + title.length, level)
            cursor = at + title.length
        }
        return found
    }
}
