package com.javierrb35.bibliotecaia.backup

import com.javierrb35.bibliotecaia.data.ReadingActivityEntity
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry

class ReadingHistoryZipTest {
    @get:Rule val dir = TemporaryFolder()
    private fun snapshot() = LibrarySnapshot(books = emptyList(), categories = emptyList(),
        tags = emptyList(), collections = emptyList(), bookCategories = emptyList(), bookTags = emptyList(),
        collectionBooks = emptyList(), annotations = emptyList(), versions = emptyList(), positions = emptyList())
    private fun event(id: String, ms: Long) = ReadingActivityEntity(id, "s", "a".repeat(64), "d", ms, ms+1000, "UTC", "MANUAL")
    private fun archive(rows: List<ReadingActivityEntity>) = ByteArrayOutputStream().apply {
        CompleteBackupArchive.write(this, BackupCodec.toJson(snapshot(), "test", 0), emptyList(), rows)
    }.toByteArray()
    private fun rewrite(bytes: ByteArray, change: (String, ByteArray) -> ByteArray?): ByteArray {
        val target = ByteArrayOutputStream()
        ZipInputStream(bytes.inputStream()).use { input ->
            ZipOutputStream(target).use { output ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    val payload = change(entry.name, input.readBytes()) ?: continue
                    output.putNextEntry(ZipEntry(entry.name)); output.write(payload); output.closeEntry()
                }
            }
        }
        return target.toByteArray()
    }
    @Test fun multipleBlocksRoundTripWithoutEmbeddingHistoryInCatalogue() {
        val rows = listOf(event("a", 1000), event("b", 40L * 24 * 60 * 60 * 1000).copy(
            modality = "VISUAL_ESTIMATED", advance = com.javierrb35.bibliotecaia.data.ReadingAdvanceEvidence("b".repeat(64), 20, 120).encode()))
        val bytes = archive(rows)
        val read = CompleteBackupArchive.read(bytes.inputStream(), dir.newFolder())
        assertTrue(BackupCodec.fromJson(read.json).readingActivity.isEmpty())
        assertEquals(rows.toSet(), read.readingActivity.toSet())
    }
    @Test fun missingOrCorruptDeclaredBlockRejectsArchive() {
        val bytes = archive(listOf(event("a", 1000)))
        val missing = rewrite(bytes) { name, payload -> if (name.startsWith("history/")) null else payload }
        val corrupt = rewrite(bytes) { name, payload ->
            if (name.startsWith("history/")) payload.copyOf().apply { this[lastIndex] = 0 } else payload
        }
        assertThrows(IllegalArgumentException::class.java) { CompleteBackupArchive.read(missing.inputStream(), dir.newFolder()) }
        assertThrows(IllegalArgumentException::class.java) { CompleteBackupArchive.read(corrupt.inputStream(), dir.newFolder()) }
    }
}
