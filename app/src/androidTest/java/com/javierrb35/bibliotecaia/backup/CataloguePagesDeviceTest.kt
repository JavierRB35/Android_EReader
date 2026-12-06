package com.javierrb35.bibliotecaia.backup

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Android's org.json and app-private staging differ from the JVM implementation. */
@RunWith(AndroidJUnit4::class)
class CataloguePagesDeviceTest {
    @Test fun androidParserAndPrivateStagingPreserveRowsAndRejectAnIncompleteGeneration() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val parent = Files.createTempDirectory(context.cacheDir.toPath(), "catalogue-device-").toFile()
        try {
            val pages = CataloguePages.partition(CataloguePages.Section.ANNOTATIONS,
                (0..1000).asSequence().map { index ->
                    CataloguePages.Row(index.toString().padStart(6, '0'), JSONObject()
                        .put("body", "Reflexión íntegra: ñ, 日本語, 📚 $index")
                        .put("updated_at", 1796550000000L + index)
                        .put("deleted_at", JSONObject.NULL))
                }).toList()
            val bytes = CataloguePages.encodeManifest(pages.map { it.reference })
            val byName = pages.associateBy { it.reference.name }
            CataloguePages.stage(bytes, CataloguePages.hash(bytes), parent) {
                byName.getValue(it.name).bytes.inputStream()
            }.use { verified ->
                var count = 0
                verified.forEachPage { _, rows -> rows.forEach { row ->
                    assertEquals("Reflexión íntegra: ñ, 日本語, 📚 $count", row.value.getString("body"))
                    assertEquals(1796550000000L + count, row.value.getLong("updated_at"))
                    assertTrue(row.value.isNull("deleted_at"))
                    count++
                } }
                assertEquals(1001, count)
            }
            assertEquals(0, parent.listFiles()!!.size)
            var requests = 0
            try {
                CataloguePages.stage(bytes, CataloguePages.hash(bytes), parent) {
                    requests++
                    val content = byName.getValue(it.name).bytes
                    (if (requests == pages.size) content.copyOf(content.size - 1) else content).inputStream()
                }.use { fail("Incomplete remote generation must not become replayable") }
                fail("Missing failure")
            } catch (_: IllegalArgumentException) { }
            assertEquals(pages.size, requests)
            assertEquals(0, parent.listFiles()!!.size)

            // Android getInt coerces fractional/string numbers: the format must not.
            val invalid = JSONObject(String(bytes, Charsets.UTF_8)).apply {
                getJSONArray("pages").getJSONObject(0).put("count", 256.75)
            }.toString().toByteArray()
            try {
                CataloguePages.decodeManifest(invalid, CataloguePages.hash(invalid))
                fail("Fractional count accepted")
            } catch (_: IllegalArgumentException) { }
        } finally { parent.deleteRecursively() }
    }
}
