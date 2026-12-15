package com.javierrb35.bibliotecaia.ui

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.BookEntity
import com.javierrb35.bibliotecaia.data.BookFormat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Tab A9+ (14/12/2026): «Biblioteca IA no responde» while the catalogue of 152,604
 * books was imported. The library screen stopped and removed its Room observer on the
 * main thread, which waited 10 s for the connection held by the import transaction.
 */
@RunWith(AndroidJUnit4::class)
class RoomChangesDeviceTest {
    private fun book(i: Int) = BookEntity("b$i", "Libro $i", "Autor", BookFormat.EPUB,
        "Libro $i.epub", "", "%064x".format(i), 10L + i, i.toLong())

    @Test fun stoppingWhileTheCatalogueIsWrittenDoesNotBlockTheMainThread() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val db = Room.inMemoryDatabaseBuilder(instrumentation.targetContext, AppDatabase::class.java).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) // as lifecycleScope
        try {
            val first = CountDownLatch(1)
            val changed = CountDownLatch(2)
            scope.launch { RoomChanges.of(db, "books").collect { first.countDown(); changed.countDown() } }
            assertTrue("initial emission", first.await(10, TimeUnit.SECONDS))
            runBlocking { db.backupDao().insertBooksIgnore(listOf(book(1))) }
            assertTrue("a change to books is reported", changed.await(10, TimeUnit.SECONDS))

            // A long write transaction on another thread, like the catalogue import.
            val writing = CountDownLatch(1)
            val release = CountDownLatch(1)
            val writer = Thread {
                db.runInTransaction {
                    runBlocking { db.backupDao().insertBooksIgnore(listOf(book(2))) }
                    writing.countDown()
                    release.await(20, TimeUnit.SECONDS)
                }
            }.apply { start() }
            assertTrue(writing.await(10, TimeUnit.SECONDS))
            // Cancel as the screen stops, then check the main thread still answers quickly.
            val start = android.os.SystemClock.uptimeMillis()
            val answered = CountDownLatch(1)
            android.os.Handler(android.os.Looper.getMainLooper()).post { scope.cancel() }
            android.os.Handler(android.os.Looper.getMainLooper()).post { answered.countDown() }
            answered.await(15, TimeUnit.SECONDS)
            val blockedMs = android.os.SystemClock.uptimeMillis() - start
            release.countDown()
            writer.join(20_000)
            assertTrue("main thread blocked ${blockedMs} ms by the observer removal", blockedMs < 1_000)
        } finally {
            scope.cancel()
            db.close()
        }
    }
}
