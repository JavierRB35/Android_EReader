package com.javierrb35.bibliotecaia.backup

import com.javierrb35.bibliotecaia.data.ReadingActivityEntity
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class ReadingHistoryBlocksTest {
    private fun event(id: String, ms: Long) = ReadingActivityEntity(id, "session", "a".repeat(64),
        "device", ms, ms + 1000, "UTC", "VISUAL_ESTIMATED")

    @Test fun deterministicBoundedBlocksRetainEveryEventAcrossMonths() {
        val january = Instant.parse("2026-01-31T23:59:59Z").toEpochMilli()
        val february = january + 1000
        val rows = listOf(event("a", january), event("b", february), event("c", february + 1000),
            event("d", february + 2000), event("e", february + 3000))
        val blocks = ReadingHistoryBlocks.partition(rows + rows.first(), 2).toList()
        assertEquals(3, blocks.size)
        assertTrue(blocks.all { it.count <= 2 && ReadingHistoryBlocks.isName(it.name) })
        assertEquals(blocks.map { it.name }, ReadingHistoryBlocks.partition(rows.reversed(), 2).map { it.name }.toList())
        val recovered = blocks.flatMap { ReadingHistoryBlocks.decode(it.name, it.bytes) }
        assertEquals(rows.toSet(), recovered.toSet())
        assertEquals(rows.size, recovered.size)
    }

    @Test fun alteredBytesAndConflictingIdsAreRejected() {
        val a = event("a", 1000)
        val block = ReadingHistoryBlocks.partition(listOf(a)).single()
        val modified = block.bytes.copyOf().apply { this[lastIndex] = 0 }
        assertThrows(IllegalArgumentException::class.java) { ReadingHistoryBlocks.decode(block.name, modified) }
        assertThrows(IllegalArgumentException::class.java) {
            ReadingHistoryBlocks.partition(listOf(a, a.copy(endMs = 3000))).toList()
        }
        assertEquals(listOf(a), ReadingHistoryCodec.union(ReadingHistoryBlocks.decode(block.name, block.bytes), listOf(a)))
    }

    @Test fun moreThanOneBlockDoesNotTruncate() {
        val rows = (0..ReadingHistoryBlocks.MAX_ROWS).map { event("id-" + it, 1000L + it * 2000L) }
        val blocks = ReadingHistoryBlocks.partition(rows).toList()
        assertEquals(2, blocks.size)
        assertEquals(rows.toSet(), blocks.flatMap { ReadingHistoryBlocks.decode(it.name, it.bytes) }.toSet())
    }
}
