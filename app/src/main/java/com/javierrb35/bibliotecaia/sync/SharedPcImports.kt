package com.javierrb35.bibliotecaia.sync

import com.javierrb35.bibliotecaia.backup.BackupCodec
import com.javierrb35.bibliotecaia.backup.CompleteBackupArchive
import com.javierrb35.bibliotecaia.data.BookFormat
import com.javierrb35.bibliotecaia.data.ReadingStatus
import java.io.File
import java.security.MessageDigest
import org.json.JSONObject

/**
 * Windows transfers normal originals first. The small immutable ZIP contains
 * only their metadata and derived covers (not originals or reading state).
 * Its SHA-256 is in its name. Android remains the only catalogue publisher.
 */
internal object SharedPcImports {
    const val MAX_BYTES = 32L * 1024 * 1024
    const val MAX_BOOKS = 32
    private val pattern = Regex("bia-pc-import-v1-([a-f0-9]{64})\\.zip")
    fun hash(name: String): String? = pattern.matchEntire(name)?.groupValues?.get(1)

    fun validAdvertisedSize(size: Long): Boolean = size == -1L || size in 1..MAX_BYTES

    /**
     * #193: Windows hashes each original, copies it to the library root and
     * re-reads the installed file before writing its handoff. Android accepts
     * the exact declared document when its listed size is known and identical,
     * without downloading it: a 160k import must not stream 151 GiB through a
     * phone. The book stays "listed, not verified" (catalogue_hashes, not
     * hashes); SharedStore.extract verifies SHA-256 and size on every download.
     * An unknown provider size (-1) still requires reading the bytes.
     */
    fun trustedListing(item: SharedDocumentStore.Item, fileName: String, sizeBytes: Long): Boolean =
        !item.directory && item.name == fileName && sizeBytes > 0 && item.size == sizeBytes &&
            SharedNamedOriginals.validName(item.name)

    fun matchesVerifiedSize(advertised: Long, actual: Long): Boolean =
        validAdvertisedSize(advertised) && actual in 1..MAX_BYTES &&
            (advertised == -1L || advertised == actual)

    fun read(store: SharedStore, item: SharedDocumentStore.Item, stage: File): CompleteBackupArchive.Contents {
        val expected = requireNotNull(hash(item.name))
        require(!item.directory && validAdvertisedSize(item.size)) {
            "El envío de Windows está incompleto o excede el límite."
        }
        val zip = File(stage, "handoff.zip")
        // SAF may not expose COLUMN_SIZE for a cloud document (-1). Its
        // immutable name still authenticates the complete bounded stream.
        // Do not trust an unknown or stale size, and never accept partial bytes.
        val digest = MessageDigest.getInstance("SHA-256")
        var count = 0L
        store.open(item).use { input ->
            zip.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException("Envío cancelado.")
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (n == 0) continue
                    count += n
                    require(count <= MAX_BYTES && (item.size == -1L || count <= item.size)) {
                        "El envío de Windows supera el tamaño permitido."
                    }
                    digest.update(buffer, 0, n)
                    output.write(buffer, 0, n)
                }
            }
        }
        require(count > 0 && (item.size == -1L || count == item.size) &&
            digest.digest().joinToString("") { "%02x".format(it) } == expected) {
            "El envío de Windows no está íntegro; espera a que Drive termine de sincronizar."
        }
        val unpacked = File(stage, "metadata").apply { check(mkdir()) }
        val content = zip.inputStream().use { CompleteBackupArchive.readStaged(it, unpacked) }
        validate(content)
        return content
    }

    /**
     * Never delete the only durable cross-device request before the local
     * classification queue accepts it. The caller persists the queue marker
     * so a retry after a refused deletion doesn't enqueue again.
     */
    suspend fun finish(alreadyQueued: Boolean, enqueue: suspend () -> Unit,
                       markQueued: () -> Unit, retire: () -> Boolean): Boolean {
        if (!alreadyQueued) {
            enqueue()
            markQueued()
        }
        return retire()
    }

    /** An immutable recipient prevents competing PC automatic IA jobs. Legacy
     * experimental handoffs without a recipient still import, without IA. */
    fun catalogOwner(content: CompleteBackupArchive.Contents): String? {
        val manifest = JSONObject(content.json).getJSONObject("manifest")
        if (!manifest.has("pcCatalogOwner")) return null
        val owner = manifest.getString("pcCatalogOwner")
        require(owner.matches(Regex("[a-f0-9]{32}"))) { "Dispositivo de catalogación no válido." }
        return owner
    }

    fun shouldEnqueue(content: CompleteBackupArchive.Contents, deviceId: String): Boolean =
        catalogOwner(content) == deviceId

    /**
     * #193: books whose title, authors, synopsis and labels came from a
     * verified indice.csv row (same SHA-256 and size) on Windows. They are not
     * queued for automatic IA classification. Manual classification still works.
     */
    fun indexedHashes(content: CompleteBackupArchive.Contents): Set<String> {
        val manifest = JSONObject(content.json).getJSONObject("manifest")
        val list = manifest.optJSONArray("pcIndexedHashes") ?: return emptySet()
        require(list.length() <= MAX_BOOKS) { "Índice de metadatos no válido." }
        return (0 until list.length()).map { list.getString(it) }.toSet().also { hashes ->
            require(hashes.size == list.length() && hashes.all { it.matches(Regex("[a-f0-9]{64}")) }) {
                "Índice de metadatos no válido."
            }
        }
    }

    /** Incoming hashes the recipient queues for automatic IA classification. */
    fun classificationHashes(content: CompleteBackupArchive.Contents): Set<String> =
        BackupCodec.fromJson(content.json).books.map { it.contentHash }.toSet() - indexedHashes(content)

    fun mayRetire(content: CompleteBackupArchive.Contents, deviceId: String): Boolean =
        catalogOwner(content).let { it == null || it == deviceId }

    fun validate(content: CompleteBackupArchive.Contents) {
        catalogOwner(content)
        val snapshot = BackupCodec.fromJson(content.json)
        val books = snapshot.books
        require(indexedHashes(content).all { hash -> books.any { it.contentHash == hash } }) {
            "El índice de metadatos no corresponde a los libros del envío."
        }
        require(books.size in 1..MAX_BOOKS &&
            books.map { it.contentHash }.toSet().size == books.size &&
            books.map { it.id }.toSet().size == books.size)
        require(content.staged.isEmpty() && content.missingHashes == books.map { it.contentHash }.toSet()) {
            "Un envío de Windows no puede contener originales ni rutas de dispositivo."
        }
        require(books.all {
            it.format in setOf(BookFormat.EPUB, BookFormat.MOBI) &&
                SharedNamedOriginals.validName(it.fileName) &&
                it.fileName.endsWith("." + it.format.name.lowercase(), ignoreCase = true) &&
                it.readingStatus == ReadingStatus.PENDING && it.readingStatusUpdatedAt == 0L &&
                !it.favorite && it.progress == 0f && it.lastOpenedAt == null
        }) { "El envío contiene formatos o estados de lectura no admitidos." }
        require(snapshot.readingActivity.isEmpty() && snapshot.analyticsEdits.isEmpty() &&
            content.readingActivity.isEmpty() && content.stagedHistory.isEmpty()) {
            "El envío no puede incluir historial lector ni ediciones analíticas."
        }
        require(snapshot.annotations.isEmpty() && snapshot.versions.isEmpty() &&
            snapshot.positions.isEmpty() && snapshot.deletedBooks.isEmpty() &&
            snapshot.classifications.isEmpty() && snapshot.collections.isEmpty() &&
            snapshot.collectionBooks.isEmpty() && snapshot.categories.isEmpty() &&
            snapshot.bookCategories.isEmpty()) { "El envío no puede modificar datos de lectura." }
        val ids = books.map { it.id }.toSet()
        val tagIds = snapshot.tags.map { it.id }.toSet()
        require(snapshot.bookTags.all { it.bookId in ids && it.tagId in tagIds } &&
            snapshot.synopses.all { it.bookId in ids && it.provider == "calibre" }) {
            "El envío contiene metadatos ajenos a los originales."
        }
    }
}
