package com.javierrb35.bibliotecaia.backup

import com.javierrb35.bibliotecaia.data.ReadingActivityEntity
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import org.json.JSONObject

/**
 * Optional immutable history in the existing v2 snapshot. Binary tuples avoid
 * repetitive JSON fields; gzip is deterministic for the canonical order.
 * No new Drive documents, no truncation. Bounds are intentionally below the
 * existing 16 MiB snapshot limits. Partitioning is required before long-term
 * unbounded history can be certified.
 */
internal object ReadingHistoryCodec {
    private const val FORMAT = "gzip-tuples-v1"
    private const val FORMAT_ADVANCE = "gzip-tuples-v2"
    private const val MAX_EVENTS = 500_000
    private const val MAX_PACKED_BYTES = 6 * 1024 * 1024

    fun union(vararg lists: List<ReadingActivityEntity>): List<ReadingActivityEntity> {
        val unique = LinkedHashMap<String, ReadingActivityEntity>()
        for (list in lists) for (event in list) {
            validate(event)
            val previous = unique.putIfAbsent(event.id, event)
            require(previous == null || previous == event) { "Conflicto de identidad del historial lector." }
        }
        return unique.values.sortedWith(compareBy({ it.sessionId }, { it.startMs }, { it.id }))
    }

    private fun validate(event: ReadingActivityEntity) {
        event.validate()
        require(listOf(event.id, event.sessionId, event.deviceKey, event.zoneId).all { it.length <= 128 })
    }

    fun encode(events: List<ReadingActivityEntity>): JSONObject {
        val rows = union(events)
        require(rows.size <= MAX_EVENTS) { "Historial lector supera el límite de una instantánea." }
        val withAdvance = rows.any { it.advance != null }
        val bytes = ByteArrayOutputStream()
        DataOutputStream(GZIPOutputStream(bytes)).use { out ->
            out.writeInt(rows.size)
            for (e in rows) {
                out.writeUTF(e.id)
                out.writeUTF(e.sessionId)
                out.writeUTF(e.bookHash)
                out.writeUTF(e.deviceKey)
                out.writeLong(e.startMs)
                out.writeLong(e.endMs)
                out.writeUTF(e.zoneId)
                out.writeUTF(e.modality)
                if (withAdvance) {
                    out.writeBoolean(e.advance != null)
                    e.advance?.let { out.writeUTF(it) }
                }
            }
        }
        require(bytes.size() <= MAX_PACKED_BYTES) { "Historial lector supera el límite de una instantánea." }
        return JSONObject().put("encoding", if (withAdvance) FORMAT_ADVANCE else FORMAT)
            .put("data", Base64.getEncoder().encodeToString(bytes.toByteArray()))
    }

    fun decode(section: JSONObject, declaredCount: Int): List<ReadingActivityEntity> {
        val format = section.optString("encoding")
        require(declaredCount in 0..MAX_EVENTS && format in setOf(FORMAT, FORMAT_ADVANCE)) {
            "Formato o recuento del historial lector no válido."
        }
        try {
            val data = section.getString("data")
            require(data.length <= (MAX_PACKED_BYTES + 2) / 3 * 4)
            val packed = Base64.getDecoder().decode(data)
            require(packed.size <= MAX_PACKED_BYTES)
            val result = ArrayList<ReadingActivityEntity>(minOf(declaredCount, 1024))
            val ids = HashSet<String>()
            DataInputStream(GZIPInputStream(ByteArrayInputStream(packed))).use { input ->
                require(input.readInt() == declaredCount)
                repeat(declaredCount) {
                    val event = ReadingActivityEntity(input.readUTF(), input.readUTF(),
                        input.readUTF(), input.readUTF(), input.readLong(), input.readLong(),
                        input.readUTF(), input.readUTF(),
                        if (format == FORMAT_ADVANCE && input.readBoolean()) input.readUTF() else null)
                    validate(event)
                    require(ids.add(event.id)) { "Identificador de actividad duplicado." }
                    result.add(event)
                }
                require(input.read() == -1) { "Datos de actividad adicionales." }
            }
            return result
        } catch (failure: Exception) {
            throw IllegalArgumentException("Historial lector incompleto o dañado.", failure)
        }
    }
}
