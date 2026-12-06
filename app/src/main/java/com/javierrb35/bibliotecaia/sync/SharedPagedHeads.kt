package com.javierrb35.bibliotecaia.sync

import com.javierrb35.bibliotecaia.backup.CatalogueExporter
import com.javierrb35.bibliotecaia.backup.CataloguePages
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Immutable per-writer announcements of complete paged generations.
 * NOT locks, an active-library pointer, or proof that all devices upgraded.
 * Readers must reconcile every writer, including legacy states, before
 * publishing. No historical document is retired here.
 */
internal object SharedPagedHeads {
    private const val PREFIX = "bia-catalog-head-"
    private const val MAX_BYTES = 512
    private val ownerPattern = Regex("[a-f0-9]{32}")
    private val namePattern = Regex("bia-catalog-head-v1-([a-f0-9]{32})-([1-9][0-9]{0,18})-([a-f0-9]{64})\\.json")
    private val manifestPattern = Regex("bia-catalog-manifest-v[34]-[a-f0-9]{64}\\.json")
    private val payloadPattern = Regex("""\{"version":1,"owner":"([a-f0-9]{32})","sequence":([1-9][0-9]{0,18}),"manifest":"(bia-catalog-manifest-v[34]-[a-f0-9]{64}\.json)"\}""")

    // Reserve the entire prefix: unknown versions must not disappear silently.
    fun isName(name: String): Boolean = name.startsWith(PREFIX)

    data class Head(val owner: String, val sequence: Long, val manifest: String)
    private data class Named(val owner: String, val sequence: Long, val digest: String,
                             val item: SharedDocumentStore.Item)

    private fun encode(head: Head): ByteArray {
        require(ownerPattern.matches(head.owner) && head.sequence > 0 && manifestPattern.matches(head.manifest))
        return """{"version":1,"owner":"${head.owner}","sequence":${head.sequence},"manifest":"${head.manifest}"}"""
            .toByteArray(Charsets.UTF_8)
    }

    private fun decode(store: SharedStore, named: Named): Head {
        val item = named.item
        require(!item.directory && (item.size == -1L || item.size in 1L..MAX_BYTES.toLong())) {
            "Anuncio de catálogo no válido."
        }
        val bytes = store.open(item).use { input ->
            val out = ByteArrayOutputStream()
            while (true) {
                val next = input.read()
                if (next < 0) break
                require(out.size() < MAX_BYTES) { "Anuncio de catálogo demasiado grande." }
                out.write(next)
            }
            out.toByteArray()
        }
        require(item.size < 0 || item.size == bytes.size.toLong()) { "Anuncio truncado." }
        require(CataloguePages.hash(bytes) == named.digest) { "SHA del anuncio incorrecto." }
        val match = requireNotNull(payloadPattern.matchEntire(String(bytes, Charsets.UTF_8))) {
            "Contenido de anuncio no válido."
        }
        val head = Head(match.groupValues[1], requireNotNull(match.groupValues[2].toLongOrNull()), match.groupValues[3])
        require(head.owner == named.owner && head.sequence == named.sequence && encode(head).contentEquals(bytes)) {
            "El anuncio no coincide con su identidad."
        }
        return head
    }

    /** Latest visible announcement for EACH writer, never one global winner.
     * Reject equal-sequence collisions, corrupt latest announcements and absent
     * manifests. Results are claims: stage each manifest before reconciliation.
     */
    suspend fun read(store: SharedStore): List<Head> = withContext(Dispatchers.IO) {
        require(store.namedOriginals)
        val items = store.catalogueDocuments()
        require(store.readErrors.isEmpty()) { "Listado de catálogo incompleto." }
        val latest = linkedMapOf<String, Named>()
        val sequences = hashSetOf<Pair<String, Long>>()
        for (item in items) {
            currentCoroutineContext().ensureActive()
            if (!isName(item.name)) continue
            val match = requireNotNull(namePattern.matchEntire(item.name)) { "Versión o nombre de anuncio desconocidos." }
            val named = Named(match.groupValues[1], requireNotNull(match.groupValues[2].toLongOrNull()),
                match.groupValues[3], item)
            require(sequences.add(named.owner to named.sequence)) { "Secuencia de escritor ambigua." }
            val previous = latest[named.owner]
            if (previous == null || named.sequence > previous.sequence) latest[named.owner] = named
        }
        val manifests = items.filter { manifestPattern.matches(it.name) }.groupBy { it.name }
        latest.values.sortedBy { it.owner }.map { named ->
            currentCoroutineContext().ensureActive()
            decode(store, named).also { head ->
                val manifest = manifests[head.manifest].orEmpty()
                require(manifest.size == 1 && !manifest.single().directory) {
                    "Generación anunciada aún no disponible o ambigua."
                }
            }
        }
    }

    /** Explicit candidate publisher. Prepared data must already contain the
     * reconciled peer/legacy metadata. SAF cannot prove atomic reservation;
     * visible same-writer races fail closed and both generations survive.
     */
    suspend fun publish(store: SharedStore, owner: String, prepared: CatalogueExporter.PreparedMetadata,
                        privateParent: File, reconciledHeads: List<Head>): Head = withContext(Dispatchers.IO) {
        require(ownerPattern.matches(owner))
        // The caller must pass the observation used BEFORE reconciliation and
        // preparation, not a fresh list obtained after preparing stale data.
        val expected = reconciledHeads.toList()
        require(read(store) == expected) { "El catálogo cambió; vuelve a reconciliar antes de publicar." }
        val before = expected.singleOrNull { it.owner == owner }
        val manifest = SharedPagedCatalogue.publish(store, prepared, privateParent)
        require(read(store) == expected) { "Otro catálogo cambió; vuelve a reconciliar antes de publicar." }
        if (before != null && before.manifest == manifest) return@withContext before
        val sequence = before?.sequence ?: 0L
        require(sequence < Long.MAX_VALUE) { "Secuencia de escritor agotada." }
        val head = Head(owner, sequence + 1, manifest)
        val bytes = encode(head)
        val hash = CataloguePages.hash(bytes)
        val name = "bia-catalog-head-v1-$owner-${head.sequence}-$hash.json"
        currentCoroutineContext().ensureActive()
        val created = bytes.inputStream().use {
            store.create(name, "application/json", it, hash, bytes.size.toLong())
        }
        require(created.name == name && !created.directory)
        store.commit()
        require(read(store) == (expected.filterNot { it.owner == owner } + head).sortedBy { it.owner }) {
            "No se pudo confirmar el anuncio; conserva las generaciones anteriores."
        }
        head
    }
}
