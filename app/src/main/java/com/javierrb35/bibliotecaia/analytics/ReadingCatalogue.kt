package com.javierrb35.bibliotecaia.analytics

import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.CatalogSearchDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Books «Mi lectura» works with: the reader's own books plus any book named by a
 * reading record (historical reading, review, relation, correction). Never the
 * whole library catalogue: with 152.604 books that was every row and synopsis in
 * memory each time the panel, a report or one of its dialogs opened.
 * Catalogue books never downloaded, opened, classified or read are not part of it.
 */
internal object ReadingCatalogue {
    private val hash = Regex("[a-f0-9]{64}")
    private const val CHUNK = 500

    /** Hashes named in the payloads that [known] does not already hold. */
    internal fun referenced(payloads: List<String>, known: Set<String>): Set<String> {
        val out = LinkedHashSet<String>()
        for (payload in payloads) for (match in hash.findAll(payload))
            if (match.value !in known) out += match.value
        return out
    }

    suspend fun load(db: AppDatabase): List<CatalogSearchDocument> = withContext(Dispatchers.IO) {
        val started = PerfLog.now()
        val dao = db.bookDao()
        val own = dao.readingDocuments()
        val extra = referenced(dao.readingEditPayloads(), own.mapTo(HashSet()) { it.book.contentHash })
        val all = if (extra.isEmpty()) own
            else own + extra.chunked(CHUNK).flatMap { dao.readingDocumentsByHash(it) }
        PerfLog.slow("Mi lectura: ${all.size} fichas leídas", started)
        all
    }
}
