package com.javierrb35.bibliotecaia.backup

import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Bounded wire format for the large shared catalogue (#193).
 *
 * NOT activated in SharedLibrary yet. Transport integrity is not semantic Room
 * validation or proof that Drive has uploaded an original. The caller must stage
 * every page, validate identities/relations, and replay inside ONE DB transaction.
 * Legacy states and originals must remain available until migration is verified.
 */
internal object CataloguePages {
    const val MAX_ROWS = 256
    const val MAX_PAGE_BYTES = 1024 * 1024
    const val MAX_MANIFEST_BYTES = 2 * 1024 * 1024
    const val MAX_PAGES = 8192
    const val MAX_TOTAL_BYTES = 2L * 1024 * 1024 * 1024
    private val hashPattern = Regex("[a-f0-9]{64}")
    private val namePattern = Regex("bia-catalog-page-v1-([a-f0-9]{64})\\.json")
    // CatalogueRows keys begin with 'k' then UTF-8 hex. Four hex digits cover
    // two source ASCII characters (256 prefixes for SHA-256/UUID identities).
    // An insertion cannot shift the page boundaries of unrelated prefixes.
    private const val PREFIX_LENGTH = 5

    // Definition order is part of the wire contract, not arbitrary enum sorting.
    enum class Section(val wire: String) {
        CATEGORIES("categories"), TAGS("tags"), COLLECTIONS("collections"),
        DELETED_BOOKS("deletedBooks"), BOOKS("books"),
        BOOK_CATEGORIES("bookCategories"), BOOK_TAGS("bookTags"),
        COLLECTION_BOOKS("collectionBooks"), ANNOTATIONS("annotations"),
        VERSIONS("annotationVersions"), POSITIONS("readingPositions"),
        SYNOPSES("bookSynopses"), CLASSIFICATIONS("bookClassifications"),
        ANALYTICS_EDITS("analyticsEdits"), ORIGINALS("originals");

        companion object {
            fun parse(value: String): Section = requireNotNull(entries.find { it.wire == value }) {
                "Sección de catálogo desconocida."
            }
        }
    }

    data class Row(val key: String, val value: JSONObject)
    data class Reference(val section: Section, val hash: String, val bytes: Int,
                         val count: Int, val first: String, val last: String) {
        val name: String get() = "bia-catalog-page-v1-$hash.json"
    }
    data class Page(val reference: Reference, val bytes: ByteArray)
    data class Manifest(val references: List<Reference>, val version: Int = 3)
    fun isName(name: String): Boolean = namePattern.matches(name)
    fun hash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

    private fun validKey(key: String) = key.isNotEmpty() && key.length <= 1024 &&
        key.none { it.code < 32 || it in '\uD800'..'\uDFFF' }

    /** Stable object property ordering. Verification always hashes original bytes. */
    private fun canonical(value: Any?, depth: Int = 0): String {
        require(depth <= 32) { "Metadatos demasiado anidados." }
        return when (value) {
            null, JSONObject.NULL -> "null"
            is JSONObject -> value.keys().asSequence().toList().sorted().joinToString(",", "{", "}") {
                JSONObject.quote(it) + ":" + canonical(value.get(it), depth + 1)
            }
            is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") {
                canonical(value.get(it), depth + 1)
            }
            is String -> JSONObject.quote(value)
            is Boolean -> value.toString()
            is Number -> JSONObject.numberToString(value)
            else -> throw IllegalArgumentException("Valor JSON no admitido.")
        }
    }

    /**
     * Input must come from an ordered cursor/keyset query. At most one page plus
     * one pending row is retained; never sort/toList the complete source here.
     * Duplicate keys are errors, never silently dropped. A failed producer may
     * leave immutable orphan pages, but must never publish a manifest for them.
     */
    fun partition(section: Section, rows: Sequence<Row>): Sequence<Page> = sequence {
        val encoder = Encoder(section)
        rows.forEach { row -> encoder.add(row)?.let { yield(it) } }
        encoder.finish()?.let { yield(it) }
    }

    /** Same bounded encoder for a suspend Room producer, without blocking bridges. */
    class Encoder(private val section: Section) {
        private val prefix = "{\"version\":1,\"section\":" + JSONObject.quote(section.wire) + ",\"rows\":["
        private val suffix = "]}"
        private val overhead = (prefix + suffix).toByteArray(Charsets.UTF_8).size
        private val pending = ArrayList<String>(MAX_ROWS)
        private var byteCount = overhead
        private var first = ""
        private var last = ""
        private var previous: String? = null
        private var finished = false
        private fun page(): Page {
            val bytes = (prefix + pending.joinToString(",") + suffix).toByteArray(Charsets.UTF_8)
            check(bytes.size == byteCount && bytes.size <= MAX_PAGE_BYTES)
            return Page(Reference(section, hash(bytes), bytes.size, pending.size, first, last), bytes)
        }
        fun add(row: Row): Page? {
            check(!finished)
            require(validKey(row.key) && (previous == null || row.key > previous!!)) {
                "Claves de catálogo duplicadas o desordenadas."
            }
            val json = "{\"key\":" + JSONObject.quote(row.key) + ",\"value\":" + canonical(row.value) + "}"
            val size = json.toByteArray(Charsets.UTF_8).size
            require(size + overhead <= MAX_PAGE_BYTES) { "Registro de catálogo demasiado grande." }
            val ready = if (pending.isNotEmpty() && (pending.size == MAX_ROWS ||
                    byteCount + 1 + size > MAX_PAGE_BYTES ||
                    row.key.take(PREFIX_LENGTH) != first.take(PREFIX_LENGTH))) {
                val complete = page()
                pending.clear()
                byteCount = overhead
                complete
            } else null
            if (pending.isEmpty()) first = row.key else byteCount++
            pending.add(json)
            byteCount += size
            last = row.key
            previous = row.key
            return ready
        }
        fun finish(): Page? {
            check(!finished)
            finished = true
            return if (pending.isEmpty()) null else page().also { pending.clear() }
        }
    }

    private fun validate(references: List<Reference>) {
        require(references.size <= MAX_PAGES) { "Demasiadas páginas de catálogo." }
        var previous: Reference? = null
        var total = 0L
        val hashes = HashSet<String>()
        for (ref in references) {
            require(hashPattern.matches(ref.hash) && hashes.add(ref.hash))
            require(ref.bytes in 1..MAX_PAGE_BYTES && ref.count in 1..MAX_ROWS)
            require(validKey(ref.first) && validKey(ref.last) &&
                if (ref.count == 1) ref.first == ref.last else ref.first < ref.last)
            previous?.let { before ->
                require(ref.section.ordinal > before.section.ordinal ||
                    (ref.section == before.section && ref.first > before.last)) {
                    "Páginas de catálogo solapadas o desordenadas."
                }
            }
            total += ref.bytes
            require(total <= MAX_TOTAL_BYTES) { "Catálogo superior al espacio de preparación admitido." }
            previous = ref
        }
    }

    fun encodeManifest(references: List<Reference>): ByteArray {
        validate(references)
        val pages = JSONArray()
        references.forEach { r -> pages.put(JSONObject().put("section", r.section.wire)
            .put("hash", r.hash).put("bytes", r.bytes).put("count", r.count)
            .put("first", r.first).put("last", r.last)) }
        val counts = JSONObject()
        Section.entries.forEach { section -> counts.put(section.wire,
            references.filter { it.section == section }.sumOf { it.count.toLong() }) }
        return canonical(JSONObject().put("app", "biblioteca-ia").put("version", 3)
            .put("pages", pages).put("counts", counts)).toByteArray(Charsets.UTF_8).also {
                require(it.size <= MAX_MANIFEST_BYTES)
            }
    }

    /** V4 encodes ranges losslessly, without relaxing any existing byte, page,
     * key, count or digest limits. Keep V3 decoding for existing candidates. */
    private val wireKeyPattern = Regex("k(?:[0-9a-f]{2})*(?:/(?:[0-9a-f]{2})*)*")
    private val base64Pattern = Regex("[A-Za-z0-9_-]*")
    private fun hexBytes(hex: String): ByteArray = ByteArray(hex.length / 2) { i ->
        ((hex[i * 2].digitToInt(16) shl 4) or hex[i * 2 + 1].digitToInt(16)).toByte()
    }
    private fun b64(bytes: ByteArray): String =
        java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    private fun unb64(value: String): ByteArray {
        require(base64Pattern.matches(value))
        return java.util.Base64.getUrlDecoder().decode(value).also { require(b64(it) == value) }
    }
    private fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        val digits = "0123456789abcdef"
        for (byte in bytes) {
            val n = byte.toInt() and 255
            append(digits[n ushr 4]); append(digits[n and 15])
        }
    }
    private fun packKey(key: String): String =
        if (wireKeyPattern.matches(key)) "h" + key.drop(1).split('/').joinToString(".") { b64(hexBytes(it)) }
        else "r" + key
    private fun unpackKey(value: String): String {
        require(value.isNotEmpty() && value.length <= 1025)
        val decoded = when (value.first()) {
            'r' -> value.drop(1)
            'h' -> "k" + value.drop(1).split('.').joinToString("/") { hex(unb64(it)) }
            else -> throw IllegalArgumentException("Codificación de clave desconocida.")
        }
        require(validKey(decoded) && packKey(decoded) == value)
        return decoded
    }
    fun encodeCompactManifest(references: List<Reference>): ByteArray {
        validate(references)
        val pages = JSONArray()
        references.forEach { r ->
            pages.put(JSONArray().put(r.section.wire).put(b64(hexBytes(r.hash)))
                .put(r.bytes).put(r.count).put(packKey(r.first)).put(packKey(r.last)))
        }
        val counts = JSONObject()
        Section.entries.forEach { section -> counts.put(section.wire,
            references.filter { it.section == section }.sumOf { it.count.toLong() }) }
        return canonical(JSONObject().put("app", "biblioteca-ia").put("version", 4)
            .put("pages", pages).put("counts", counts)).toByteArray(Charsets.UTF_8).also {
                require(it.size <= MAX_MANIFEST_BYTES) { "Manifiesto compacto demasiado grande." }
            }
    }

    private fun json(bytes: ByteArray): JSONObject {
        val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val text = decoder.decode(ByteBuffer.wrap(bytes)).toString()
        // Check nesting before org.json recurses (a byte budget alone is not a
        // stack-depth budget). Brackets inside strings do not count.
        var depth = 0
        var quoted = false
        var escaped = false
        text.forEach { c ->
            if (quoted) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') quoted = false
            } else when (c) {
                '"' -> quoted = true
                '{', '[' -> { depth++; require(depth <= 36) }
                '}', ']' -> { depth--; require(depth >= 0) }
            }
        }
        require(depth == 0 && !quoted)
        val tokens = JSONTokener(text)
        return JSONObject(tokens).also { require(tokens.nextClean() == '\u0000') }
    }

    private fun JSONObject.fields(vararg names: String) {
        require(keys().asSequence().toSet() == names.toSet()) { "Estructura de catálogo desconocida." }
    }

    private fun JSONObject.integer(name: String): Long {
        val value = get(name)
        require(value is Int || value is Long) { "Recuento no entero." }
        return (value as Number).toLong()
    }

    private fun JSONObject.boundedInt(name: String, maximum: Int): Int = integer(name).also {
        require(it in 1L..maximum.toLong())
    }.toInt()

    fun decodeManifest(bytes: ByteArray, expectedHash: String): Manifest {
        require(bytes.size in 1..MAX_MANIFEST_BYTES && hash(bytes) == expectedHash)
        val root = json(bytes)
        root.fields("app", "version", "pages", "counts")
        val version = root.integer("version")
        require(root.getString("app") == "biblioteca-ia" && version in 3L..4L)
        val pages = root.getJSONArray("pages")
        require(pages.length() <= MAX_PAGES)
        fun arrayInt(row: JSONArray, index: Int, maximum: Int): Int {
            val value = row.get(index)
            require(value is Int || value is Long)
            val n = (value as Number).toLong()
            require(n in 1L..maximum.toLong())
            return n.toInt()
        }
        fun arrayString(row: JSONArray, index: Int): String =
            (row.get(index) as? String) ?: throw IllegalArgumentException("Campo compacto no textual.")
        val refs = (0 until pages.length()).map { i ->
            if (version == 3L) {
                val row = pages.getJSONObject(i)
                row.fields("section", "hash", "bytes", "count", "first", "last")
                Reference(Section.parse(row.getString("section")), row.getString("hash"),
                    row.boundedInt("bytes", MAX_PAGE_BYTES), row.boundedInt("count", MAX_ROWS),
                    row.getString("first"), row.getString("last"))
            } else {
                val row = pages.getJSONArray(i)
                require(row.length() == 6)
                val digest = unb64(arrayString(row, 1))
                require(digest.size == 32)
                Reference(Section.parse(arrayString(row, 0)), hex(digest),
                    arrayInt(row, 2, MAX_PAGE_BYTES), arrayInt(row, 3, MAX_ROWS),
                    unpackKey(arrayString(row, 4)), unpackKey(arrayString(row, 5)))
            }
        }
        validate(refs)
        val counts = root.getJSONObject("counts")
        require(counts.length() == Section.entries.size)
        Section.entries.forEach { s -> require(counts.integer(s.wire) == refs
            .filter { it.section == s }.sumOf { it.count.toLong() }) { "Catálogo incompleto." } }
        return Manifest(refs, version.toInt())
    }

    fun decodePage(ref: Reference, bytes: ByteArray): List<Row> {
        validate(listOf(ref))
        require(bytes.size == ref.bytes && hash(bytes) == ref.hash) { "Página de catálogo no verificada." }
        val root = json(bytes)
        root.fields("version", "section", "rows")
        require(root.integer("version") == 1L && root.getString("section") == ref.section.wire)
        val array = root.getJSONArray("rows")
        require(array.length() == ref.count)
        var previous: String? = null
        return (0 until array.length()).map { i ->
            val row = array.getJSONObject(i)
            row.fields("key", "value")
            val key = row.getString("key")
            require(validKey(key) && (previous == null || key > previous!!))
            previous = key
            Row(key, row.getJSONObject("value"))
        }.also { require(it.first().key == ref.first && it.last().key == ref.last) }
    }

    private fun read(input: InputStream, expectedBytes: Int): ByteArray = input.use {
        val bytes = ByteArray(expectedBytes)
        var offset = 0
        while (offset < bytes.size) {
            val size = it.read(bytes, offset, bytes.size - offset)
            require(size >= 0) { "Página truncada." }
            if (size == 0) {
                val next = it.read()
                require(next >= 0) { "Página truncada." }
                bytes[offset++] = next.toByte()
            } else offset += size
        }
        require(it.read() == -1) { "Página mayor que su declaración." }
        bytes
    }

    /** Fully verified private staging. It owns only the temporary directory it created. */
    class Staged internal constructor(private val directory: File, val manifest: Manifest) : Closeable {
        private var closed = false
        private fun page(ref: Reference): List<Row> {
            check(!closed)
            return decodePage(ref, read(File(directory, ref.name).inputStream(), ref.bytes))
        }
        fun forEachPage(consume: (Section, List<Row>) -> Unit) {
            check(!closed)
            for (ref in manifest.references) {
                // Recheck local bytes immediately before use; caller rolls back
                // the whole DB transaction if staging was damaged meanwhile.
                consume(ref.section, page(ref))
            }
        }
        suspend fun replay(sections: Set<Section>, consume: suspend (Section, List<Row>) -> Unit) {
            check(!closed)
            for (ref in manifest.references) if (ref.section in sections) consume(ref.section, page(ref))
        }
        override fun close() {
            if (closed) return
            closed = true
            manifest.references.forEach { File(directory, it.name).delete() }
            directory.delete()
        }
    }

    fun stage(manifestBytes: ByteArray, expectedHash: String, privateParent: File,
              open: (Reference) -> InputStream): Staged =
        stage(manifestBytes, expectedHash, privateParent, null, open)

    fun stage(manifestBytes: ByteArray, expectedHash: String, privateParent: File,
              expectedVersion: Int?, open: (Reference) -> InputStream): Staged {
        val manifest = decodeManifest(manifestBytes, expectedHash)
        require(expectedVersion == null || manifest.version == expectedVersion) {
            "Versión del manifiesto distinta de su nombre."
        }
        val directory = Files.createTempDirectory(privateParent.toPath(), "bia-catalog-").toFile()
        val staged = Staged(directory, manifest)
        try {
            for (ref in manifest.references) {
                val bytes = read(open(ref), ref.bytes)
                decodePage(ref, bytes)
                File(directory, ref.name).outputStream().use { out -> out.write(bytes); out.fd.sync() }
            }
            return staged
        } catch (failure: Throwable) {
            staged.close()
            throw failure
        }
    }
}
