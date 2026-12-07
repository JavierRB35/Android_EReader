package com.javierrb35.bibliotecaia.ui

import android.os.SystemClock
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.data.*
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #193: library home at scale. Synthetic Room only (no originals, SAF or Drive).
 * Volume via instrumentation argument `libraryVolume` (default 2.000). Writes
 * evidence to files/library-scale.json.
 */
@RunWith(AndroidJUnit4::class)
class LibraryScaleDeviceTest {
    private fun id(kind: String, i: Int) = UUID.nameUUIDFromBytes("$kind-$i".toByteArray()).toString()

    private suspend fun seed(db: AppDatabase, count: Int) = db.withTransaction {
        val dao = db.backupDao()
        dao.insertCategoriesIgnore((0 until 40).map { CategoryEntity("category-$it", "Categoría $it") })
        dao.insertTagsIgnore((0 until 300).map { TagEntity("tag-$it", "Etiqueta número $it") })
        for (start in 0 until count step 512) {
            val batch = (start until minOf(start + 512, count)).map { i ->
                BookEntity(id("book", i), "Título del libro $i ${if (i % 97 == 0) "García Márquez" else "Novela"}",
                    "Autora Apellido$i", BookFormat.EPUB, "Libro $i.epub", "",
                    CataloguePagesHash.of(i), 1_000_000L + i, i.toLong(), lastOpenedAt = null)
            }
            dao.insertBooksIgnore(batch)
            dao.insertBookCategoriesIgnore(batch.mapIndexed { k, b -> BookCategoryCrossRef(b.id, "category-${(start + k) % 40}") })
            dao.insertBookTagsIgnore(batch.mapIndexed { k, b -> BookTagCrossRef(b.id, "tag-${(start + k) % 300}") })
            db.synopsisDao().insertIgnore(batch.mapIndexed { k, b -> BookSynopsisEntity(b.id,
                "Argumento representativo del libro ${start + k}, con una sinopsis de longitud habitual. ".repeat(8),
                "calibre", 1, false) })
        }
    }

    @Test fun libraryHomeQueriesAtSelectedVolume() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val count = (InstrumentationRegistry.getArguments().getString("libraryVolume") ?: "2000").toInt()
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "library-scale-").toFile()
        val db = Room.databaseBuilder(context, AppDatabase::class.java, File(root, "scale.sqlite").absolutePath).build()
        val result = JSONObject().put("volume", count).put("heapLimit", Runtime.getRuntime().maxMemory())
        val evidence = File(context.filesDir, "library-scale.json")
        fun heap() = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
        try {
            val indexFirst = InstrumentationRegistry.getArguments().getString("indexFirst") == "true"
            if (indexFirst) LibraryIndex.ensure(db) // triggers active during the bulk insert
            result.put("indexFirst", indexFirst)
            var start = SystemClock.elapsedRealtime()
            seed(db, count)
            result.put("seedMs", SystemClock.elapsedRealtime() - start)
            System.gc()
            val large = heap()
            start = SystemClock.elapsedRealtime()
            LibraryIndex.ensure(db)
            result.put("indexBuildMs", SystemClock.elapsedRealtime() - start)
            for (pass in listOf("", "Warm")) for ((label0, query) in listOf("home" to "", "garcia" to "garcia", "common" to "novela")) {
                val label = label0 + pass
                val request = LibraryIndex.Request(query, "ALL", false, "", LibrarySearch.Filters())
                start = SystemClock.elapsedRealtime()
                val window = LibraryIndex.window(db, request, 0)
                result.put(label + "WindowMs", SystemClock.elapsedRealtime() - start)
                start = SystemClock.elapsedRealtime()
                val total = LibraryIndex.count(db, request)
                result.put(label + "CountMs", SystemClock.elapsedRealtime() - start).put(label + "Total", total)
                assertTrue(window.size <= LibraryIndex.WINDOW)
            }
            val deep = LibraryIndex.Request("", "ALL", false, "", LibrarySearch.Filters(sort = "title"))
            start = SystemClock.elapsedRealtime()
            LibraryIndex.window(db, deep, count / 2)
            result.put("titleSortMiddleWindowMs", SystemClock.elapsedRealtime() - start)
            result.put("largeModeHeapBytes", heap() - large)
            assertEquals((count + 96) / 97, LibraryIndex.count(db, LibraryIndex.Request("garcia marquez", "ALL", false, "", LibrarySearch.Filters())))
            evidence.writeText(result.toString(2))
            if (count > 20000) {
                // The legacy in-memory index is known to exhaust the heap here (OOM at 160k).
                android.util.Log.i("LibraryScale", result.toString())
                return@runBlocking
            }
            System.gc()
            val base = heap()
            start = SystemClock.elapsedRealtime()
            val docs = db.bookDao().searchDocuments().first()
            result.put("legacyLoadMs", SystemClock.elapsedRealtime() - start)
            start = SystemClock.elapsedRealtime()
            val entries = docs.map { LibrarySearch.index(it, false) }
            result.put("legacyIndexMs", SystemClock.elapsedRealtime() - start)
            result.put("legacyHeapBytes", heap() - base)
            start = SystemClock.elapsedRealtime()
            val legacy = LibrarySearch.search(entries, "garcia", "ALL", false, "", true,
                entries.map { it.book.contentHash }.toSet(), LibrarySearch.Filters())
            result.put("legacySearchMs", SystemClock.elapsedRealtime() - start)
            result.put("legacyMatches", legacy.books.size)
            assertEquals(count, docs.size)
            evidence.writeText(result.toString(2))
        } catch (e: Throwable) {
            result.put("failure", e.javaClass.simpleName + ": " + e.message)
            evidence.writeText(result.toString(2))
            throw e
        } finally { db.close(); root.deleteRecursively() }
        android.util.Log.i("LibraryScale", result.toString())
        Unit
    }
}

private object CataloguePagesHash {
    fun of(i: Int): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest("scale-$i".toByteArray()).joinToString("") { "%02x".format(it) }
}
