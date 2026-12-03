package com.javierrb35.bibliotecaia.analytics

import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.*
import androidx.test.espresso.assertion.ViewAssertions.*
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.*
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.data.*
import com.javierrb35.bibliotecaia.ui.MainActivity
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ReadingCartographyDeviceTest {
    @Test fun bibliographicFieldsAndBookRelationAreEditableWithoutChangingOriginals() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val a = BookEntity("c09-a", "Obra A", "Autor A", BookFormat.EPUB, "a.epub", "",
            "a".repeat(64), 1, 1)
        val b = a.copy(id = "c09-b", title = "Obra B", authors = "Autor B",
            fileName = "b.epub", contentHash = "b".repeat(64))
        val choices = listOf(a.contentHash to a.title, b.contentHash to b.title)
        val profile = ReadingBibliographicProfile(a.contentHash, "Español", "Siglo XIX")
        val relation = ReadingBookRelation.between(a.contentHash, b.contentHash, "Contexto compartido")
        fun dialog(value: String) = onView(withText(value)).inRoot(isDialog())
        fun await(value: String) {
            for (attempt in 0 until 100) {
                if (runCatching { dialog(value).check(matches(isDisplayed())) }.isSuccess) return
                android.os.SystemClock.sleep(50)
            }
            dialog(value).check(matches(isDisplayed()))
        }
        fun tap(value: String) { await(value); dialog(value).perform(click()) }
        fun field(hint: String, value: String) = onView(withHint(hint)).inRoot(isDialog())
            .perform(replaceText(value), closeSoftKeyboard())
        fun edit(id: String) = runBlocking { requireNotNull(db.readingAnalyticsEditDao().find(id)) }
        try {
            runBlocking { db.bookDao().insert(a); db.bookDao().insert(b) }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val done = CountDownLatch(1)
                scenario.onActivity { ReadingBibliographyDialog.show(it, db, choices, a.contentHash) { done.countDown() } }
                await(a.title)
                field("Idioma", "Español")
                field("Época", "Siglo XIX")
                tap("Guardar")
                assertTrue(done.await(10, TimeUnit.SECONDS))
                assertEquals(profile, ReadingBibliographicProfile.decode(edit(profile.id).payload))
                val summary = runBlocking {
                    val day = LocalDate.now()
                    ReadingSummary.load(context, db, db.bookDao().searchDocuments().first(),
                        ReadingDashboardView.Scope(ReadingDashboardFacts.Window(day, day.plusDays(1)),
                            null, ReadingDashboardView.Mode.READING), ZoneId.systemDefault(), null)
                }
                assertEquals(1, summary.insights.languages.single { it.label == "Español" }.books)
                assertEquals(1, summary.insights.eras.single { it.label == "Siglo XIX" }.books)
                assertNull(summary.insights.languages.single { it.label == "Español" }.observedMs)
                scenario.onActivity { ReadingRelationsDialog.show(it, db, choices, a.contentHash) }
                tap("Añadir relación")
                tap(b.title)
                field("Motivo de la relación", relation.note)
                tap("Guardar")
                val label = "${a.title} ↔ ${b.title}\n${relation.note}"
                tap(label)
                assertEquals(relation, ReadingBookRelation.decode(edit(relation.id).payload))
                tap("Editar")
                field("Motivo de la relación", "Motivo revisado")
                tap("Guardar")
                val revised = "${a.title} ↔ ${b.title}\nMotivo revisado"
                tap(revised)
                assertEquals("Motivo revisado", ReadingBookRelation.decode(edit(relation.id).payload).note)
                tap("Eliminar")
                tap("Eliminar")
                await("Añadir relación")
                dialog(revised).check(doesNotExist())
                assertTrue(ReadingBookRelation.decode(edit(relation.id).payload).deleted)
                tap("Cerrar")
                assertEquals(a, runBlocking { db.bookDao().findById(a.id) })
                assertEquals(b, runBlocking { db.bookDao().findById(b.id) })
            }
        } finally { db.close() }
    }
}
