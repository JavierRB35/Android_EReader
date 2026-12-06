package com.javierrb35.bibliotecaia.backup

import com.javierrb35.bibliotecaia.sync.SharedLibrary
import com.javierrb35.bibliotecaia.sync.SharedNamedOriginals
import org.json.JSONObject

/** A receipt is a claim about a named original, not proof of remote availability.
 * Its identity is bounded even for long, non-ASCII filenames; the full filename
 * is preserved in the value. The hash of the name is only an ordering key. */
internal object CatalogueReceiptCodec {
    private val hashPattern = Regex("[a-f0-9]{64}")
    private val legacy = Regex("bia-book-([a-f0-9]{64})-[a-f0-9-]{36}\\.bin")
    private const val MAX_ORIGINAL = 512L * 1024 * 1024

    fun key(receipt: SharedLibrary.Receipt): String {
        require(hashPattern.matches(receipt.hash))
        require(SharedNamedOriginals.validName(receipt.name) ||
            legacy.matchEntire(receipt.name)?.groupValues?.get(1) == receipt.hash)
        require(receipt.bytes in 1L..MAX_ORIGINAL)
        // Reject unpaired UTF-16 surrogates instead of silently replacing bytes.
        require(Charsets.UTF_8.newEncoder().canEncode(receipt.name))
        return CatalogueRows.key(listOf(receipt.hash,
            CataloguePages.hash(receipt.name.toByteArray(Charsets.UTF_8))))
    }

    fun row(receipt: SharedLibrary.Receipt): CataloguePages.Row =
        CataloguePages.Row(key(receipt), JSONObject().put("hash", receipt.hash)
            .put("name", receipt.name).put("bytes", receipt.bytes))

    fun decode(row: CataloguePages.Row): SharedLibrary.Receipt {
        val value = row.value
        require(value.keys().asSequence().toSet() == setOf("hash", "name", "bytes"))
        val hash = value.get("hash")
        val name = value.get("name")
        val bytes = value.get("bytes")
        require(hash is String && name is String && (bytes is Int || bytes is Long))
        val receipt = SharedLibrary.Receipt(hash, name, (bytes as Number).toLong())
        require(row.key == key(receipt)) { "Clave de recibo incorrecta." }
        return receipt
    }
}
