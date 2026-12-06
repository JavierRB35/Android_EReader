package com.javierrb35.bibliotecaia.sync

import com.javierrb35.bibliotecaia.backup.CatalogueExporter
import com.javierrb35.bibliotecaia.backup.CataloguePages
import com.javierrb35.bibliotecaia.backup.CatalogueRestorer
import com.javierrb35.bibliotecaia.backup.CatalogueReceiptCodec
import com.javierrb35.bibliotecaia.backup.CatalogueRows
import com.javierrb35.bibliotecaia.data.AppDatabase
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Explicit generation transport for #193. A manifest is a content-addressed
 * descriptor, NOT an active-generation pointer or a distributed writer lock.
 * It remains opt-in until migration and writer coordination are implemented.
 * No originals, historic states or pages are overwritten or retired here.
 */
internal object SharedPagedCatalogue {
    private val manifestPattern = Regex("bia-catalog-manifest-v([34])-([a-f0-9]{64})\\.json")
    fun isDocumentName(name: String): Boolean =
        CataloguePages.isName(name) || manifestPattern.matches(name) || SharedPagedHeads.isName(name)

    private fun listing(store: SharedStore): Map<String, List<SharedDocumentStore.Item>> {
        require(store.namedOriginals) { "El catálogo paginado requiere una carpeta compartida." }
        val items = store.catalogueDocuments()
        require(store.readErrors.isEmpty()) { "Listado del catálogo incompleto." }
        return items.filter { !it.directory && isDocumentName(it.name) }.groupBy { it.name }
    }

    private fun item(items: Map<String, List<SharedDocumentStore.Item>>, name: String,
                     bytes: Long? = null): SharedDocumentStore.Item? {
        val candidates = items[name].orEmpty()
        require(candidates.size <= 1) { "Documento de catálogo ambiguo: $name" }
        return candidates.singleOrNull()?.also {
            require(bytes == null || it.size < 0 || it.size == bytes) {
                "Tamaño de documento de catálogo incorrecto."
            }
        }
    }

    private fun readManifest(store: SharedStore, item: SharedDocumentStore.Item): ByteArray =
        store.open(item).use { input ->
            require(item.size <= CataloguePages.MAX_MANIFEST_BYTES)
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                if (n == 0) {
                    val one = input.read()
                    if (one < 0) break
                    require(out.size() < CataloguePages.MAX_MANIFEST_BYTES)
                    out.write(one)
                } else {
                    require(out.size() <= CataloguePages.MAX_MANIFEST_BYTES - n)
                    out.write(buffer, 0, n)
                }
            }
            out.toByteArray().also { bytes ->
                require(item.size < 0 || item.size == bytes.size.toLong())
            }
        }

    private fun openPage(store: SharedStore, items: Map<String, List<SharedDocumentStore.Item>>,
                         ref: CataloguePages.Reference): InputStream =
        store.open(requireNotNull(item(items, ref.name, ref.bytes.toLong())) {
            "Página de catálogo aún no disponible: " + ref.name
        })

    /** Upload immutable pages, verify a fresh remote listing and EVERY referenced
     * page, then publish the manifest last. Interrupted pages are harmless
     * unreferenced objects and are not deleted by this routine. */
    suspend fun publish(store: SharedStore, prepared: CatalogueExporter.PreparedMetadata,
                        privateParent: File): String = withContext(Dispatchers.IO) {
        val context = currentCoroutineContext()
        val manifest = CataloguePages.encodeCompactManifest(prepared.references)
        val hash = CataloguePages.hash(manifest)
        val name = "bia-catalog-manifest-v4-$hash.json"
        val before = listing(store)
        for (ref in prepared.references) {
            context.ensureActive()
            if (item(before, ref.name, ref.bytes.toLong()) == null) {
                val created = prepared.open(ref).use {
                    store.create(ref.name, "application/json", it, ref.hash, ref.bytes.toLong())
                }
                require(created.name == ref.name && !created.directory &&
                    (created.size < 0 || created.size == ref.bytes.toLong()))
            }
        }
        // Never announce a generation that cannot be read back in full.
        val after = listing(store)
        CataloguePages.stage(manifest, hash, privateParent, 4) { ref ->
            context.ensureActive()
            openPage(store, after, ref)
        }.use { /* full byte/structure validation already performed by stage */ }
        context.ensureActive()
        val existing = item(after, name, manifest.size.toLong())
        if (existing == null) {
            val created = manifest.inputStream().use {
                store.create(name, "application/json", it, hash, manifest.size.toLong())
            }
            require(created.name == name && !created.directory)
        }
        store.commit()
        val published = requireNotNull(item(listing(store), name, manifest.size.toLong()))
        require(readManifest(store, published).contentEquals(manifest)) {
            "Manifiesto remoto no verificado."
        }
        name
    }

    /** Explicit manifest selection; never guess which generation is authoritative. */
    suspend fun stage(store: SharedStore, manifestName: String,
                      privateParent: File): CataloguePages.Staged = withContext(Dispatchers.IO) {
        val context = currentCoroutineContext()
        val match = requireNotNull(manifestPattern.matchEntire(manifestName))
        val version = match.groupValues[1].toInt()
        val hash = match.groupValues[2]
        val items = listing(store)
        val manifest = readManifest(store, requireNotNull(item(items, manifestName)))
        CataloguePages.stage(manifest, hash, privateParent, version) { ref ->
            context.ensureActive()
            openPage(store, items, ref)
        }
    }

    /**
     * Bounded, read-only lookup in one explicitly selected manifest. The
     * manifest digest and every intersecting receipt page are checked; other
     * sections need not be opened. No proof of availability, accepted
     * generation, or actual original integrity is inferred from this result.
     * Callers must use the existing verified-copy path for original bytes.
     * The cursor is the wire key of the last returned receipt, not an offset.
     */
    suspend fun receiptClaims(store: SharedStore, manifestName: String, hash: String,
                              expectedBytes: Long, after: String = "",
                              limit: Int = 64): List<SharedLibrary.Receipt> = withContext(Dispatchers.IO) {
        require(hash.matches(Regex("[a-f0-9]{64}")) && expectedBytes > 0)
        require(limit in 1..CataloguePages.MAX_ROWS)
        val prefix = CatalogueRows.key(listOf(hash)) + "/"
        require(after.isEmpty() || (after.startsWith(prefix) &&
            after.removePrefix(prefix).matches(Regex("[a-f0-9]{128}"))))
        val upper = prefix + "~"
        val match = requireNotNull(manifestPattern.matchEntire(manifestName))
        val items = listing(store)
        val manifest = CataloguePages.decodeManifest(
            readManifest(store, requireNotNull(item(items, manifestName))), match.groupValues[2])
        require(manifest.version == match.groupValues[1].toInt()) {
            "Versión del manifiesto distinta de su nombre."
        }
        val result = ArrayList<SharedLibrary.Receipt>(limit)
        val context = currentCoroutineContext()
        for (ref in manifest.references) {
            if (ref.section != CataloguePages.Section.ORIGINALS ||
                ref.last < prefix || ref.first >= upper || ref.last <= after) continue
            context.ensureActive()
            // Read only the bounded declared page, rejecting truncation/overrun.
            val bytes = openPage(store, items, ref).use { input ->
                val data = ByteArray(ref.bytes)
                var offset = 0
                while (offset < data.size) {
                    val n = input.read(data, offset, data.size - offset)
                    require(n >= 0) { "Página de recibos truncada." }
                    if (n == 0) {
                        val one = input.read()
                        require(one >= 0)
                        data[offset++] = one.toByte()
                    } else offset += n
                }
                require(input.read() == -1) { "Página de recibos mayor que su declaración." }
                data
            }
            val decoded = CataloguePages.decodePage(ref, bytes).map(CatalogueReceiptCodec::decode)
            for (receipt in decoded) {
                if (receipt.hash != hash) continue
                require(receipt.bytes == expectedBytes) { "Recibo incompatible con el tamaño del libro." }
                if (CatalogueReceiptCodec.key(receipt) > after && result.size < limit) result.add(receipt)
            }
            if (result.size == limit) break
        }
        result
    }

    /** Same staged receiver and single Room transaction used by the local
     * stress tests. Does not mark any receipt as a verified/downloaded original. */
    suspend fun restore(store: SharedStore, manifestName: String, db: AppDatabase,
                        appVersion: String, privateParent: File,
                        filesDir: File? = null): CatalogueRestorer.Result =
        stage(store, manifestName, privateParent).use {
            CatalogueRestorer(db, appVersion, filesDir).restoreCatalogue(it, privateParent)
        }
}
