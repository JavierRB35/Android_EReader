package com.javierrb35.bibliotecaia.backup

import com.javierrb35.bibliotecaia.data.ReadingActivityEntity
import java.security.MessageDigest
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneOffset
import org.json.JSONObject

/**
 * Content-addressed immutable history blocks. A block is independently bounded and
 * verified; no event is discarded when the overall history exceeds a single snapshot.
 * Transport and retention must use verified content, never infer completeness from names.
 */
internal object ReadingHistoryBlocks {
    const val MAX_ROWS = 4096
    const val MAX_BYTES = 4 * 1024 * 1024
    private val pattern = Regex("bia-history-([a-f0-9]{64})\\.json")
    data class Block(val name: String, val bytes: ByteArray, val count: Int)
    fun isName(name: String): Boolean = pattern.matches(name)

    private fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun month(row: ReadingActivityEntity): String =
        YearMonth.from(Instant.ofEpochMilli(row.startMs).atZone(ZoneOffset.UTC)).toString()

    fun partition(events: List<ReadingActivityEntity>, rowsPerBlock: Int = MAX_ROWS): Sequence<Block> {
        require(rowsPerBlock in 1..MAX_ROWS)
        val unique = ReadingHistoryCodec.union(events)
        val groups = unique.groupBy { month(it) }.toSortedMap()
        return groups.asSequence().flatMap { (month, rows) ->
            rows.sortedWith(compareBy({ it.startMs }, { it.id })).asSequence().chunked(rowsPerBlock).map { chunk ->
                val bytes = JSONObject().put("version", 1).put("monthUtc", month)
                    .put("count", chunk.size).put("history", ReadingHistoryCodec.encode(chunk))
                    .toString().toByteArray(Charsets.UTF_8)
                require(bytes.size in 1..MAX_BYTES)
                Block("bia-history-" + digest(bytes) + ".json", bytes, chunk.size)
            }
        }
    }

    fun decode(name: String, bytes: ByteArray): List<ReadingActivityEntity> {
        val expected = requireNotNull(pattern.matchEntire(name)).groupValues[1]
        require(bytes.size in 1..MAX_BYTES && digest(bytes) == expected) { "Bloque de historial no verificado." }
        val root = JSONObject(String(bytes, Charsets.UTF_8))
        require(root.getInt("version") == 1)
        val count = root.getInt("count")
        require(count in 1..MAX_ROWS)
        val declaredMonth = root.getString("monthUtc")
        return ReadingHistoryCodec.decode(root.getJSONObject("history"), count).also { rows ->
            require(rows.all { month(it) == declaredMonth }) { "Bloque con período incorrecto." }
        }
    }
}
