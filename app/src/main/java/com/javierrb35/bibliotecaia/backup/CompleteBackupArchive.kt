package com.javierrb35.bibliotecaia.backup

import com.javierrb35.bibliotecaia.data.BookEntity
import com.javierrb35.bibliotecaia.data.ReadingActivityEntity
import org.json.JSONObject
import kotlinx.coroutines.ensureActive
import com.javierrb35.bibliotecaia.sync.VerifiedHistoryIndex
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Portable offline backup ZIP: full JSON snapshot and every original EPUB/PDF/MOBI.
 * Streaming and bounded. No account or Drive API.
 */
object CompleteBackupArchive {
    private const val METADATA = "biblioteca.json"
    private const val LAYOUT_KEY = "originalLayout"
    private const val PORTABLE_LAYOUT = "named-books-v1"
    private const val MAX_JSON_BYTES = 16 * 1024 * 1024
    private const val MAX_BOOK_BYTES = 512L * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 4L * 1024 * 1024 * 1024
    private const val MAX_BOOKS = 10_000
    // Derived thumbnails shipped by the Windows migrator (issue #155). Bound
    // above the 512 KiB target so oversized inbound art is still stageable;
    // Android re-encodes before publishing.
    private const val MAX_COVER_BYTES = 2 * 1024 * 1024
    private const val MAX_COVER_TOTAL = 512L * 1024 * 1024
    private val HASH = Regex("[a-f0-9]{64}")
    private val SEGMENT = Regex("[A-Za-z0-9_-]{1,128}")
    private val COVER_ENTRY = Regex("covers/([a-f0-9]{64})\\.(jpg|jpeg|png|gif|webp)")

    data class Contents(val json: String, val staged: Map<String, File>, val bytes: Long,
                        val missingHashes: Set<String> = emptySet(),
                        val coverFiles: Map<String, File> = emptyMap(),
                        val readingActivity: List<ReadingActivityEntity> = emptyList(),
                        val stagedHistory: List<StagedHistoryBlock> = emptyList()) {
        val bookCount: Int get() = staged.size
    }

    // Missing originals are explicit, not silently tolerated ZIP corruption.
    fun withMissingOriginals(json: String, missingHashes: Set<String>): String {
        val root = JSONObject(json)
        root.getJSONObject("manifest").put("missingOriginals", org.json.JSONArray(missingHashes.sorted()))
        return root.toString()
    }

    private fun missingOriginals(json: String, books: List<BookEntity>): Set<String> {
        val manifest = JSONObject(json).getJSONObject("manifest")
        if (!manifest.has("missingOriginals")) return emptySet()
        val array = manifest.getJSONArray("missingOriginals")
        require(array.length() <= books.size)
        val hashes = (0 until array.length()).map { array.getString(it) }
        require(hashes.distinct().size == hashes.size && books.map { it.contentHash }.containsAll(hashes)) {
            "La lista de originales ausentes no coincide con el catálogo."
        }
        return hashes.toSet()
    }

    /** Only descriptors remain in memory; block payloads are staged on disk.
     * The caller owns the private directory and removes it on every exit. */
    data class StagedHistoryBlock internal constructor(val name: String, val count: Int, val file: File) {
        internal fun verifiedRows(): List<ReadingActivityEntity> {
            require(file.isFile && file.length() in 1L..ReadingHistoryBlocks.MAX_BYTES.toLong()) {
                "Bloque temporal de historial ausente o sobredimensionado."
            }
            return ReadingHistoryBlocks.decode(name, file.readBytes()).also {
                require(it.size == count) { "Recuento de historial incorrecto." }
            }
        }
    }

    /** Recheck bytes at point of use; callers execute all pages in the SAME
     * Room transaction, so a late collision or staging failure rolls back. */
    internal suspend fun Contents.replayHistoryBlocks(
        record: suspend (List<ReadingActivityEntity>) -> Unit
    ) {
        for (block in stagedHistory) {
            kotlin.coroutines.coroutineContext.ensureActive()
            for (page in block.verifiedRows().chunked(256)) {
                kotlin.coroutines.coroutineContext.ensureActive()
                record(page)
            }
        }
    }

    internal suspend fun stageHistory(directory: File,
        pageAfter: suspend (String, Int) -> List<ReadingActivityEntity>): List<StagedHistoryBlock> {
        require(directory.mkdirs() || directory.isDirectory)
        val blocks = mutableListOf<StagedHistoryBlock>()
        var after = ""
        while (true) {
            kotlin.coroutines.coroutineContext.ensureActive()
            val page = pageAfter(after, ReadingHistoryBlocks.MAX_ROWS)
            if (page.isEmpty()) break
            require(page.size <= ReadingHistoryBlocks.MAX_ROWS &&
                page.first().id > after && page.zipWithNext().all { (a, b) -> a.id < b.id }) {
                "Página de historial inválida."
            }
            after = page.last().id
            for (block in ReadingHistoryBlocks.partition(page)) {
                kotlin.coroutines.coroutineContext.ensureActive()
                val target = File(directory, block.name)
                require(!target.exists()) { "Bloque de historial repetido." }
                target.writeBytes(block.bytes)
                blocks.add(StagedHistoryBlock(block.name, block.count, target))
            }
        }
        return blocks
    }

    fun write(output: OutputStream, json: String, books: List<BookEntity>,
              readingActivity: List<ReadingActivityEntity> = emptyList()): Long {
        // Compatibility entry point for bounded fixtures and legacy callers.
        val blocks = ReadingHistoryBlocks.partition(readingActivity).toList()
        return writePrepared(output, json, books, blocks.map { it.name to it.count }) { zip ->
            for (block in blocks) {
                zip.putNextEntry(ZipEntry("history/" + block.name))
                zip.write(block.bytes)
                zip.closeEntry()
            }
        }
    }

    internal fun writeStaged(output: OutputStream, json: String, books: List<BookEntity>,
                             blocks: List<StagedHistoryBlock>): Long =
        writePrepared(output, json, books, blocks.map { it.name to it.count }) { zip ->
            for (block in blocks) {
                require(block.file.isFile && block.file.length() in 1L..ReadingHistoryBlocks.MAX_BYTES.toLong())
                val bytes = block.file.readBytes()
                require(ReadingHistoryBlocks.decode(block.name, bytes).size == block.count) {
                    "Bloque temporal de historial dañado."
                }
                zip.putNextEntry(ZipEntry("history/" + block.name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }

    private fun writePrepared(output: OutputStream, json: String, books: List<BookEntity>,
                              blocks: List<Pair<String, Int>>,
                              writeHistory: (ZipOutputStream) -> Unit): Long {
        validateCompleteMetadata(json)
        val snapshot = BackupCodec.fromJson(json)
        val missing = missingOriginals(json, snapshot.books)
        val included = snapshot.books.filter { it.contentHash !in missing }
        require(included.map { it.id to it.contentHash }.toSet() ==
            books.map { it.id to it.contentHash }.toSet() && included.size == books.size) {
            "La biblioteca cambió durante la preparación de la copia."
        }
        require(books.size <= MAX_BOOKS) { "Demasiados libros para una sola copia." }
        val entries = portableEntries(included)
        require(blocks.map { it.first }.distinct().size == blocks.size &&
            blocks.all { (name, count) -> ReadingHistoryBlocks.isName(name) &&
                count in 1..ReadingHistoryBlocks.MAX_ROWS })
        val metadata = JSONObject(json).apply {
            val manifest = getJSONObject("manifest")
            require(!manifest.has("readingHistoryBlocks")) { "Manifiesto de historial ya existente." }
            manifest.put(LAYOUT_KEY, PORTABLE_LAYOUT)
            if (blocks.isNotEmpty()) manifest.put("readingHistoryBlocks", org.json.JSONArray().apply {
                blocks.forEach { (name, count) -> put(JSONObject().put("name", name).put("count", count)) }
            })
        }.toString().toByteArray(Charsets.UTF_8)
        require(metadata.size in 1..MAX_JSON_BYTES) { "Los metadatos superan el límite de seguridad." }
        var total = 0L
        ZipOutputStream(output.buffered()).use { zip ->
            zip.putNextEntry(ZipEntry(METADATA))
            zip.write(metadata)
            zip.closeEntry()
            writeHistory(zip)
            val buffer = ByteArray(64 * 1024)
            for (book in books.sortedBy { it.id }) {
                validateBook(book)
                val source = File(book.localPath)
                require(source.isFile && source.length() == book.sizeBytes) {
                    "Falta el original o cambió su tamaño: " + book.title.take(80) + ". La copia se cancela."
                }
                zip.putNextEntry(ZipEntry(entries.getValue(book.id)))
                val digest = MessageDigest.getInstance("SHA-256")
                var count = 0L
                source.inputStream().use { input ->
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (n == 0) continue
                        count += n
                        total += n
                        require(count <= MAX_BOOK_BYTES && total <= MAX_TOTAL_BYTES) {
                            "Los libros superan el tamaño máximo admitido para una copia."
                        }
                        digest.update(buffer, 0, n)
                        zip.write(buffer, 0, n)
                    }
                }
                require(count == book.sizeBytes && hex(digest.digest()) == book.contentHash) {
                    "El archivo de " + book.title.take(80) + " no coincide con el importado."
                }
                zip.closeEntry()
            }
            zip.finish()
        }
        return total
    }

    /** Compatibility entry point for bounded fixtures and legacy callers. */
    fun read(input: InputStream, stageDir: File, wantedHashes: Set<String>? = null): Contents =
        readInternal(input, stageDir, wantedHashes, null, null)

    /** Production ZIP path: verify every block and cross-block identity with
     * a disposable disk index, never collect the partitioned history in heap.
     * Legacy inline history remains supported under its existing codec limits.
     * The caller owns stageDir and must remove it in finally. */
    internal fun readStaged(input: InputStream, stageDir: File, wantedHashes: Set<String>? = null): Contents {
        require(stageDir.isDirectory) { "No existe el espacio temporal de restauración." }
        val directory = File(stageDir, "history-import")
        require(directory.mkdir()) { "No se puede preparar el historial temporal." }
        return VerifiedHistoryIndex(directory).use { index ->
            readInternal(input, stageDir, wantedHashes, directory, index)
        }
    }

    private fun readInternal(input: InputStream, stageDir: File, wantedHashes: Set<String>?,
                             historyDir: File?, historyIndex: VerifiedHistoryIndex?): Contents {
        require(stageDir.isDirectory) { "No existe el espacio temporal de restauración." }
        var json: String? = null
        var expected: Map<String, BookEntity>? = null
        var missing: Set<String> = emptySet()
        val staged = linkedMapOf<String, File>()
        val covers = linkedMapOf<String, File>()
        val coverEntries = hashSetOf<String>()
        val historyEntries = hashSetOf<String>()
        val history = mutableListOf<ReadingActivityEntity>()
        val stagedHistory = mutableListOf<StagedHistoryBlock>()
        var legacyHistory = emptyMap<String, ReadingActivityEntity>()
        var expectedHistory = emptyMap<String, Int>()
        var declaredHashes: Set<String> = emptySet()
        var coverBytes = 0L
        var total = 0L
        val buffer = ByteArray(64 * 1024)
        val seen = hashSetOf<String>()
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                require(seen.add(entry.name) && !entry.isDirectory) {
                    "La copia contiene entradas duplicadas o inválidas."
                }
                if (json == null) {
                    require(entry.name != "bia-owner.txt") {
                        "Has seleccionado un archivo de biblioteca compartida, no una copia de seguridad. Usa Biblioteca compartida en Ajustes."
                    }
                    require(entry.name == METADATA) {
                        "Este ZIP no es una copia de seguridad válida de BibliotecaAI. El archivo no se modificará."
                    }
                    val data = java.io.ByteArrayOutputStream()
                    while (true) {
                        val n = zip.read(buffer)
                        if (n < 0) break
                        if (n == 0) continue
                        require(data.size() <= MAX_JSON_BYTES - n) {
                            "El manifiesto supera el límite de seguridad."
                        }
                        data.write(buffer, 0, n)
                    }
                    json = data.toString(Charsets.UTF_8.name())
                    validateCompleteMetadata(json)
                    val snapshot = BackupCodec.fromJson(json)
                    val books = snapshot.books
                    if (historyIndex != null) legacyHistory = snapshot.readingActivity.associateBy { it.id }
                    require(books.size <= MAX_BOOKS) { "La copia contiene demasiados libros." }
                    books.forEach(::validateBook)
                    require(books.map { it.id }.distinct().size == books.size) { "La copia repite identificadores de libros." }
                    missing = missingOriginals(json, books)
                    val included = books.filter { it.contentHash !in missing }
                    val manifest = JSONObject(json).getJSONObject("manifest")
                    if (manifest.has("readingHistoryBlocks")) {
                        val declared = manifest.getJSONArray("readingHistoryBlocks")
                        expectedHistory = buildMap {
                            for (i in 0 until declared.length()) {
                                val block = declared.getJSONObject(i)
                                val name = block.getString("name")
                                val count = block.getInt("count")
                                require(ReadingHistoryBlocks.isName(name) && count in 1..ReadingHistoryBlocks.MAX_ROWS)
                                require(put("history/" + name, count) == null) { "Bloque de historial repetido." }
                            }
                        }
                        require(expectedHistory.isNotEmpty())
                    }
                    expected = when (manifest.optString(LAYOUT_KEY, "")) {
                        "" -> included.associateBy { entryName(it.id) }
                        PORTABLE_LAYOUT -> {
                            val entries = portableEntries(included)
                            included.associateBy { entries.getValue(it.id) }
                        }
                        else -> throw IllegalArgumentException("Formato de originales ZIP no compatible.")
                    }
                    declaredHashes = books.map { it.contentHash }.toSet()
                } else {
                    // Migrator thumbnails (issue #155): derived art for a declared
                    // book, staged for publication without reopening any original.
                    val coverMatch = COVER_ENTRY.matchEntire(entry.name)
                    if (entry.name in expectedHistory) {
                        val bytes = java.io.ByteArrayOutputStream()
                        while (true) {
                            val n = zip.read(buffer)
                            if (n < 0) break
                            require(bytes.size() <= ReadingHistoryBlocks.MAX_BYTES - n)
                            bytes.write(buffer, 0, n)
                        }
                        val name = entry.name.removePrefix("history/")
                        val payload = bytes.toByteArray()
                        val rows = ReadingHistoryBlocks.decode(name, payload)
                        require(rows.size == expectedHistory.getValue(entry.name)) { "Recuento de historial incorrecto." }
                        if (historyIndex != null) {
                            require(historyIndex.missing(rows).size == rows.size) {
                                "Eventos repetidos entre bloques de historial."
                            }
                            require(rows.all { row -> legacyHistory[row.id]?.let { it == row } != false }) {
                                "Conflicto de identidad del historial lector."
                            }
                            historyIndex.add(rows)
                            val target = File(requireNotNull(historyDir), name)
                            require(!target.exists()) { "Bloque de historial repetido." }
                            target.writeBytes(payload)
                            stagedHistory.add(StagedHistoryBlock(name, rows.size, target))
                        } else history.addAll(rows)
                        historyEntries.add(entry.name)
                    } else if (coverMatch != null) {
                        val bookHash = coverMatch.groupValues[1]
                        require(bookHash in declaredHashes) {
                            "La copia contiene una portada de un libro no declarado."
                        }
                        require(bookHash !in covers.keys) { "La copia repite la portada de un libro." }
                        val target = File(stageDir, "cover-$bookHash.bin").canonicalFile
                        require(target.parentFile == stageDir.canonicalFile && !target.exists()) {
                            "Ruta no permitida en la copia."
                        }
                        var size = 0L
                        target.outputStream().use { sink ->
                            while (true) {
                                val n = zip.read(buffer)
                                if (n < 0) break
                                if (n == 0) continue
                                size += n
                                coverBytes += n
                                require(size <= MAX_COVER_BYTES && coverBytes <= MAX_COVER_TOTAL) {
                                    "La copia contiene una portada sobredimensionada."
                                }
                                sink.write(buffer, 0, n)
                            }
                        }
                        require(size > 0) { "La copia contiene una portada vacía." }
                        covers[bookHash] = target
                        coverEntries.add(entry.name)
                    } else {
                        val book = expected?.get(entry.name)
                            ?: throw IllegalArgumentException("La copia contiene archivos inesperados.")
                        require(entryName(book.id) !in staged.keys) { "Libro duplicado en copia." }
                        val target = File(stageDir, book.id + ".bin").canonicalFile
                        require(target.parentFile == stageDir.canonicalFile && !target.exists()) {
                            "Ruta no permitida en la copia."
                        }
                        val digest = MessageDigest.getInstance("SHA-256")
                        var size = 0L
                        val keep = wantedHashes == null || book.contentHash in wantedHashes
                        val output = if (keep) target.outputStream() else null
                        output.use { sink ->
                            while (true) {
                                val n = zip.read(buffer)
                                if (n < 0) break
                                if (n == 0) continue
                                size += n
                                total += n
                                require(size <= MAX_BOOK_BYTES && total <= MAX_TOTAL_BYTES &&
                                    size <= book.sizeBytes) { "La copia contiene un archivo sobredimensionado." }
                                digest.update(buffer, 0, n)
                                sink?.write(buffer, 0, n)
                            }
                        }
                        require(size == book.sizeBytes && hex(digest.digest()) == book.contentHash) {
                            "La copia contiene un libro incompleto o modificado."
                        }
                        // Stable internal key for restore, regardless of ZIP layout.
                        if (keep) staged[entryName(book.id)] = target
                    }
                }
                zip.closeEntry()
            }
        }
        val metadata = json ?: throw IllegalArgumentException("No es una copia completa de Biblioteca IA.")
        require(expectedHistory.keys == historyEntries) { "Faltan bloques de historial lector." }
        require(expected!!.keys == seen - METADATA - coverEntries - historyEntries) {
            "Faltan originales: el archivo no es una copia completa."
        }
        if (historyIndex != null) {
            return Contents(metadata, staged, total, missing, covers, stagedHistory = stagedHistory)
        }
        val verifiedHistory = ReadingHistoryCodec.union(history)
        require(verifiedHistory.size == history.size) { "Eventos repetidos entre bloques de historial." }
        // Validate legacy/partitioned identity conflicts before any database mutation.
        ReadingHistoryCodec.union(BackupCodec.fromJson(metadata).readingActivity, verifiedHistory)
        return Contents(metadata, staged, total, missing, covers, verifiedHistory)
    }

    /** Legacy JSON import is allowed separately; a ZIP must preserve ALL sections. */
    private fun validateCompleteMetadata(json: String) {
        val root = JSONObject(json)
        val keys = listOf("books", "categories", "tags", "collections",
            "bookCategories", "bookTags", "collectionBooks", "annotations",
            "annotationVersions", "readingPositions")
        require(keys.all { root.optJSONArray(it) != null }) {
            "El ZIP no contiene todas las secciones de la biblioteca."
        }
        val counts = root.optJSONObject("manifest")?.optJSONObject("counts")
        require(counts != null &&
            counts.optInt("books", -1) == root.getJSONArray("books").length() &&
            counts.optInt("annotations", -1) == root.getJSONArray("annotations").length() &&
            counts.optInt("versions", -1) == root.getJSONArray("annotationVersions").length() &&
            counts.optInt("positions", -1) == root.getJSONArray("readingPositions").length()
        ) { "El manifiesto de la copia completa no coincide con sus datos." }
    }

    /** Legacy internal staging key. Actual portable names are title-based. */
    fun entryName(id: String) = "books/" + id + ".bin"

    /**
     * Flat directory readable by generic ZIP tools, Windows, Android and
     * other readers. Original bytes and the manifest's original filename
     * remain intact; only the ZIP entry name changes. Distinct books with
     * identical titles are disambiguated deterministically, case-insensitively.
     */
    internal fun portableEntries(books: List<BookEntity>): Map<String, String> {
        val used = hashSetOf<String>()
        val entries = linkedMapOf<String, String>()
        for (book in books.sortedBy { it.id }) {
            val extension = book.format.name.lowercase(Locale.ROOT)
            val originalStem = book.fileName.substringBeforeLast('.', book.fileName)
            val raw = book.title.ifBlank { originalStem }.ifBlank { "Libro" }
            val normalized = Normalizer.normalize(raw, Normalizer.Form.NFC)
            var stem = normalized.map { ch ->
                if (ch.isISOControl() || ch in charArrayOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')) '_' else ch
            }.joinToString("").trim().trim('.').trim()
            if (stem.isBlank()) stem = "Libro"
            val reserved = Regex("(?i)^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\\..*)?$")
            if (reserved.matches(stem)) stem = "_" + stem
            // Keep the full path component within common filesystem byte limits,
            // without splitting UTF-16 surrogate pairs.
            val bounded = StringBuilder()
            var bytes = 0
            var offset = 0
            while (offset < stem.length) {
                val cp = stem.codePointAt(offset)
                val part = String(Character.toChars(cp))
                val size = part.toByteArray(Charsets.UTF_8).size
                if (bytes + size > 200) break
                bounded.append(part)
                bytes += size
                offset += Character.charCount(cp)
            }
            val base = bounded.toString().trimEnd(' ', '.').ifBlank { "Libro" }
            var number = 1
            var candidate: String
            do {
                val suffix = if (number == 1) "" else " ($number)"
                candidate = "books/" + base + suffix + "." + extension
                number++
            } while (!used.add(candidate.lowercase(Locale.ROOT)))
            entries[book.id] = candidate
        }
        return entries
    }

    private fun validateBook(book: BookEntity) {
        require(SEGMENT.matches(book.id) &&
            book.fileName.isNotBlank() && book.fileName.length <= 255 &&
            book.fileName != "." && book.fileName != ".." &&
            book.fileName.none { it == '/' || it == '\\' || it.code < 32 } &&
            HASH.matches(book.contentHash) &&
            book.sizeBytes in 1..MAX_BOOK_BYTES) {
            "La copia contiene un libro con identificador, ruta, hash o tamaño inválido."
        }
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
}
