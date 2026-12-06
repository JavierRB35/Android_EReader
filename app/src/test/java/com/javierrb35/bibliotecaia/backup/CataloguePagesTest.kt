package com.javierrb35.bibliotecaia.backup

import com.javierrb35.bibliotecaia.backup.CataloguePages.Section
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CataloguePagesTest {
    private fun row(index: Int, text: String = "Título con ñ") = CataloguePages.Row(
        index.toString().padStart(64, '0'), JSONObject().put("id", "book-$index").put("title", text))
    private fun page() = CataloguePages.partition(Section.BOOKS, sequenceOf(row(1), row(2))).single()
    private fun encoded(page: CataloguePages.Page) = CataloguePages.encodeManifest(listOf(page.reference))

    @Test fun lazyProducerAndStagedReaderRetainAll200000RowsWithoutWholeCatalogueList() {
        val source = Files.createTempDirectory("catalogue-source-").toFile()
        val staging = Files.createTempDirectory("catalogue-stage-").toFile()
        try {
            var supplied = 0
            val pages = CataloguePages.partition(Section.BOOKS, sequence {
                repeat(200000) { i -> supplied++; yield(row(i)) }
            }).iterator()
            assertEquals(0, supplied)
            val refs = ArrayList<CataloguePages.Reference>()
            var publishedRows = 0
            while (pages.hasNext()) {
                val next = pages.next()
                publishedRows += next.reference.count
                assertTrue("Only one pending row may be read ahead", supplied <= publishedRows + 1)
                assertTrue(next.bytes.size <= CataloguePages.MAX_PAGE_BYTES)
                assertTrue(next.reference.count <= CataloguePages.MAX_ROWS)
                File(source, next.reference.name).writeBytes(next.bytes)
                refs.add(next.reference)
            }
            assertEquals(200000, publishedRows)
            assertEquals(782, refs.size)
            val root = CataloguePages.encodeManifest(refs)
            assertTrue(root.size < CataloguePages.MAX_MANIFEST_BYTES)
            var opened = 0
            CataloguePages.stage(root, CataloguePages.hash(root), staging) {
                opened++; File(source, it.name).inputStream()
            }.use { verified ->
                assertEquals(782, opened)
                var consumed = 0
                verified.forEachPage { section, rows ->
                    assertEquals(Section.BOOKS, section)
                    assertTrue(rows.size <= CataloguePages.MAX_ROWS)
                    rows.forEach { row ->
                        assertEquals(consumed.toString().padStart(64, '0'), row.key)
                        assertEquals("book-$consumed", row.value.getString("id"))
                        consumed++
                    }
                }
                assertEquals(200000, consumed)
            }
            assertEquals(0, staging.listFiles()!!.size)
        } finally { source.deleteRecursively(); staging.deleteRecursively() }
    }

    @Test fun byteBudgetSplitsPagesAndOversizedRowFailsInsteadOfTruncating() {
        val largeText = "ñ".repeat(180000)
        val pages = CataloguePages.partition(Section.ANNOTATIONS,
            (0..5).asSequence().map { row(it, largeText) }).toList()
        assertEquals(3, pages.size)
        assertEquals(6, pages.sumOf { it.reference.count })
        pages.forEach { p -> CataloguePages.decodePage(p.reference, p.bytes).forEach {
            assertEquals(largeText, it.value.getString("title"))
        } }
        assertThrows(IllegalArgumentException::class.java) {
            CataloguePages.partition(Section.ANNOTATIONS,
                sequenceOf(row(0, "x".repeat(CataloguePages.MAX_PAGE_BYTES)))).toList()
        }
    }

    @Test fun objectPropertyOrderDoesNotChangePageIdentityAndDefinitionsPrecedeBooks() {
        val a = CataloguePages.Row("key", JSONObject().put("b", 2).put("a", JSONObject().put("y", 1).put("x", 0)))
        val b = CataloguePages.Row("key", JSONObject().put("a", JSONObject().put("x", 0).put("y", 1)).put("b", 2))
        assertArrayEquals(CataloguePages.partition(Section.BOOKS, sequenceOf(a)).single().bytes,
            CataloguePages.partition(Section.BOOKS, sequenceOf(b)).single().bytes)
        val categories = CataloguePages.partition(Section.CATEGORIES, sequenceOf(row(1))).single()
        val book = page()
        val root = CataloguePages.encodeManifest(listOf(categories.reference, book.reference))
        assertEquals(2, CataloguePages.decodeManifest(root, CataloguePages.hash(root)).references.size)
        assertThrows(IllegalArgumentException::class.java) {
            CataloguePages.encodeManifest(listOf(book.reference, categories.reference))
        }
    }

    @Test fun duplicateKeysOverlappingRangesFalseCountsAndChangedBytesAreRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            CataloguePages.partition(Section.BOOKS, sequenceOf(row(1), row(1))).toList()
        }
        val page = page()
        val duplicateRange = page.reference.copy(hash = "f".repeat(64))
        assertThrows(IllegalArgumentException::class.java) {
            CataloguePages.encodeManifest(listOf(page.reference, duplicateRange))
        }
        val wrongCount = JSONObject(String(encoded(page), Charsets.UTF_8)).apply {
            getJSONObject("counts").put("books", 1)
        }.toString().toByteArray()
        assertThrows(IllegalArgumentException::class.java) {
            CataloguePages.decodeManifest(wrongCount, CataloguePages.hash(wrongCount))
        }
        val corrupt = page.bytes.copyOf().apply { this[lastIndex] = 0 }
        assertThrows(IllegalArgumentException::class.java) { CataloguePages.decodePage(page.reference, corrupt) }
        assertThrows(IllegalArgumentException::class.java) {
            CataloguePages.decodePage(page.reference.copy(count = 1, last = page.reference.first), page.bytes)
        }
    }

    @Test fun missingTruncatedAndOversizedPagesNeverYieldAPartialStagedCatalogue() {
        val parent = Files.createTempDirectory("catalogue-errors-").toFile()
        val unrelated = File(parent, "keep.txt").apply { writeText("preserve") }
        try {
            val pages = CataloguePages.partition(Section.BOOKS,
                (0..CataloguePages.MAX_ROWS).asSequence().map { row(it) }).toList()
            val root = CataloguePages.encodeManifest(pages.map { it.reference })
            for (mode in 0..2) {
                var calls = 0
                assertThrows(Exception::class.java) {
                    CataloguePages.stage(root, CataloguePages.hash(root), parent) {
                        val bytes = pages[calls++].bytes
                        if (calls == 1) bytes.inputStream() else when (mode) {
                            0 -> throw java.io.FileNotFoundException("not yet visible")
                            1 -> bytes.copyOf(bytes.size - 1).inputStream()
                            else -> (bytes + byteArrayOf(0)).inputStream()
                        }
                    }.close()
                }
                assertEquals(listOf(unrelated), parent.listFiles()!!.toList())
                assertEquals("preserve", unrelated.readText())
            }
        } finally { parent.deleteRecursively() }
    }

    @Test fun alteredLocalStagingIsRecheckedBeforeReplayAndClosedStageCannotBeReused() {
        val parent = Files.createTempDirectory("catalogue-replay-").toFile()
        try {
            val page = page()
            val root = encoded(page)
            val staged = CataloguePages.stage(root, CataloguePages.hash(root), parent) { page.bytes.inputStream() }
            val file = File(parent.listFiles()!!.single(), page.reference.name)
            file.writeBytes(page.bytes.copyOf().apply { this[lastIndex] = 0 })
            var called = false
            assertThrows(IllegalArgumentException::class.java) {
                staged.forEachPage { _, _ -> called = true }
            }
            assertFalse(called)
            staged.close()
            assertEquals(0, parent.listFiles()!!.size)
            assertThrows(IllegalStateException::class.java) { staged.forEachPage { _, _ -> } }
        } finally { parent.deleteRecursively() }
    }

    @Test fun compactManifestRetainsExactRangesWithMoreHeadroomAndSameBounds() {
        // Descriptor-only boundary test; page bytes are tested by the staged
        // round trips. Model long book and receipt keys, not shortened IDs.
        fun ref(section: Section, i: Int, components: List<String>) =
            CataloguePages.Reference(section, i.toString(16).padStart(64, '0'),
                4096, 1, CatalogueRows.key(components), CatalogueRows.key(components))
        val refs = (0 until 6000).map { i ->
            ref(Section.BOOKS, i, listOf(i.toString(16).padStart(64, '0')))
        } + (6000 until 7000).map { i ->
            ref(Section.ORIGINALS, i, listOf(i.toString(16).padStart(64, '0'), "f".repeat(64)))
        }
        assertThrows(IllegalArgumentException::class.java) { CataloguePages.encodeManifest(refs) }
        val compact = CataloguePages.encodeCompactManifest(refs)
        assertTrue(compact.size <= CataloguePages.MAX_MANIFEST_BYTES)
        val decoded = CataloguePages.decodeManifest(compact, CataloguePages.hash(compact))
        assertEquals(4, decoded.version)
        assertEquals(refs, decoded.references)
        assertThrows(IllegalArgumentException::class.java) {
            CataloguePages.encodeCompactManifest(refs + refs.last())
        }
        val legacy = CataloguePages.encodeManifest(refs.take(3))
        val old = CataloguePages.decodeManifest(legacy, CataloguePages.hash(legacy))
        assertEquals(3, old.version)
        assertEquals(refs.take(3), old.references)
    }

    @Test fun compactManifestRejectsCoercedNumbersUnknownEncodingsAndWrongVersion() {
        val page = page()
        val valid = CataloguePages.encodeCompactManifest(listOf(page.reference))
        val decoded = CataloguePages.decodeManifest(valid, CataloguePages.hash(valid))
        assertEquals(listOf(page.reference), decoded.references)
        for ((index, replacement) in listOf(
            1 to "invalid=", 2 to "4096", 3 to 2.5, 4 to "xinvalid",
            5 to "hAB", 5 to "r" + "k00"
        )) {
            val root = JSONObject(String(valid, Charsets.UTF_8))
            root.getJSONArray("pages").getJSONArray(0).put(index, replacement)
            val bad = root.toString().toByteArray(Charsets.UTF_8)
            assertThrows(IllegalArgumentException::class.java) {
                CataloguePages.decodeManifest(bad, CataloguePages.hash(bad))
            }
        }
        val parent = Files.createTempDirectory("catalogue-version-").toFile()
        try {
            var opened = false
            assertThrows(IllegalArgumentException::class.java) {
                CataloguePages.stage(valid, CataloguePages.hash(valid), parent, 3) {
                    opened = true
                    page.bytes.inputStream()
                }.close()
            }
            assertFalse(opened)
            assertEquals(0, parent.listFiles()!!.size)
        } finally { parent.deleteRecursively() }
    }

    @Test fun streamReturningZeroDoesNotHangOrLoseBytes() {
        val parent = Files.createTempDirectory("catalogue-zero-").toFile()
        try {
            val page = page()
            val root = encoded(page)
            CataloguePages.stage(root, CataloguePages.hash(root), parent) {
                object : ByteArrayInputStream(page.bytes) {
                    override fun read(b: ByteArray, off: Int, len: Int): Int = 0
                }
            }.use { staged ->
                var count = 0
                staged.forEachPage { _, rows -> count += rows.size }
                assertEquals(2, count)
            }
        } finally { parent.deleteRecursively() }
    }

    @Test fun malformedWireCountsUnknownFieldsAndDeepJsonAreRejected() {
        val page = page()
        for (invalidCount in listOf<Any>(2.5, "2", 4294967298L)) {
            val root = JSONObject(String(encoded(page), Charsets.UTF_8)).apply {
                getJSONArray("pages").getJSONObject(0).put("count", invalidCount)
            }.toString().toByteArray()
            assertThrows(IllegalArgumentException::class.java) {
                CataloguePages.decodeManifest(root, CataloguePages.hash(root))
            }
        }
        for (invalid in listOf(
            JSONObject(String(encoded(page), Charsets.UTF_8)).put("futureRequiredField", true).toString(),
            String(encoded(page), Charsets.UTF_8) + "{}",
            "{\"x\":" + "[".repeat(200) + "0" + "]".repeat(200) + "}"
        )) {
            val bytes = invalid.toByteArray()
            assertThrows(IllegalArgumentException::class.java) {
                CataloguePages.decodeManifest(bytes, CataloguePages.hash(bytes))
            }
        }
    }

    @Test fun insertingOneRecordDoesNotRepublishUnrelatedPrefixes() {
        val source = (0..3).flatMap { prefix -> (0 until 300).map { index ->
            CataloguePages.Row("k" + prefix.toString().padStart(4, '0') + index.toString().padStart(5, '0'),
                JSONObject().put("id", "$prefix-$index"))
        } }
        val before = CataloguePages.partition(Section.BOOKS, source.asSequence()).toList()
        assertEquals(8, before.size)
        val addition = CataloguePages.Row("k0000000050", JSONObject().put("id", "new"))
        val after = CataloguePages.partition(Section.BOOKS,
            (source + addition).sortedBy { it.key }.asSequence()).toList()
        assertEquals(1201, after.sumOf { it.reference.count })
        val unaffectedBefore = before.filterNot { it.reference.first.startsWith("k0000") }.map { it.reference.hash }
        val unaffectedAfter = after.filterNot { it.reference.first.startsWith("k0000") }.map { it.reference.hash }
        assertEquals(6, unaffectedBefore.size)
        assertEquals(unaffectedBefore, unaffectedAfter)
        after.forEach { page ->
            assertEquals(page.reference.first.take(5), page.reference.last.take(5))
        }
    }
}
