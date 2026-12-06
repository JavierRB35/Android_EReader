package com.javierrb35.bibliotecaia.importer

import org.w3c.dom.Document
import org.w3c.dom.Element
import java.util.Locale

/** Source years only: an OPF publication date is not automatically the original edition. */
internal object EpubPublicationYears {
    data class Years(val original: Int?, val edition: Int?)
    private val datePattern = Regex("""^(\d{4})(?:$|[-/T ].*)""")
    private fun year(value: String?): Int? = value?.trim()?.let { datePattern.matchEntire(it) }
        ?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..9999 }
    private val originalNames = setOf("original-publication", "original-publication-date",
        "original_pubdate", "original_publication_date", "calibre:original_pubdate",
        "calibre:original_publication_date", "originalpublicationdate", "schema:datepublishedoriginal")
    private val editionEvents = setOf("", "publication", "published", "issued")
    fun read(doc: Document): Years {
        var original: Int? = null
        var edition: Int? = null
        val nodes = doc.getElementsByTagName("*")
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as? Element ?: continue
            if (el.localName == "date" && el.namespaceURI?.startsWith("http://purl.org/dc/") == true) {
                val event = el.getAttributeNS("http://www.idpf.org/2007/opf", "event")
                    .ifBlank { el.getAttribute("event") }.trim().lowercase(Locale.ROOT)
                val value = year(el.textContent)
                if (event in originalNames && original == null) original = value
                if (event in editionEvents && edition == null) edition = value
            } else if (el.localName == "meta") {
                val key = el.getAttribute("property").ifBlank { el.getAttribute("name") }
                    .trim().lowercase(Locale.ROOT)
                val value = year(el.getAttribute("content").ifBlank { el.textContent })
                if (key in originalNames && original == null) original = value
                if (key in setOf("dcterms:issued", "schema:datepublished") && edition == null) edition = value
            }
        }
        return Years(original, edition)
    }
}
