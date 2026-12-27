package com.javierrb35.bibliotecaia

import android.content.Intent
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.longClick
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.espresso.matcher.ViewMatchers.withHint
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.ReadingRepository
import com.javierrb35.bibliotecaia.ui.AnnotationEditor
import com.javierrb35.bibliotecaia.ui.KnowledgeActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Exercises actual AnnotationEditor, SQLite and notebook UI, not only a DAO. */
@RunWith(AndroidJUnit4::class)
class AnnotationEditorDeviceTest {
    private val inputHint = "Tu nota (opcional al subrayar)"

    @Test fun newNotebookNoteSavesAndCanBeEdited() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val activity = instrumentation.startActivitySync(
            Intent(context, KnowledgeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        ) as KnowledgeActivity
        val original = "Nota desde Android real: " + UUID.randomUUID()
        val revised = "Nota editada desde Android: " + UUID.randomUUID()
        var id: String? = null
        try {
            onView(withText("Nueva nota")).perform(click())
            onView(withHint(inputHint)).perform(replaceText(original), closeSoftKeyboard())
            onView(withText("Guardar")).perform(click())
            id = awaitSaved(original)
            assertNotNull("The dialog did not persist the standalone note", id)
            onView(withText(org.hamcrest.Matchers.containsString(original))).perform(longClick())
            onView(withText("1 seleccionadas")).check(matches(isDisplayed()))
            onView(withText("Exportar")).perform(click())
            onView(withText("Markdown (.md)")).check(matches(isDisplayed()))
            onView(withText("Texto (.txt)")).check(matches(isDisplayed()))
            onView(withText("Cancelar")).perform(click())
            onView(withText("Cancelar")).perform(click())
            onView(withText(org.hamcrest.Matchers.containsString(original))).perform(click())
            onView(withText("Tu nota")).check(matches(isDisplayed()))
            onView(withText("Sin libro asociado")).check(matches(isDisplayed()))
            onView(withText("Editar")).perform(click())
            onView(withHint(inputHint)).perform(replaceText(revised), closeSoftKeyboard())
            onView(withText("Guardar")).perform(click())
            runBlocking {
                val dao = AppDatabase.get(context).readingDao()
                var note = dao.annotation(requireNotNull(id))
                for (attempt in 0..60) {
                    if (note?.body == revised) break
                    delay(100)
                    note = dao.annotation(requireNotNull(id))
                }
                assertEquals("Saved annotation edits are missing", revised, note?.body)
                assertEquals(1, dao.versions(requireNotNull(id)).size)
            }
        } finally {
            id?.let { saved -> runBlocking { ReadingRepository(context).setDeleted(saved, true) } }
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @Test fun selectedQuoteCanSaveWithoutOptionalReflection() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val activity = instrumentation.startActivitySync(
            Intent(context, KnowledgeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        ) as KnowledgeActivity
        val phrase = "Cita verificada " + UUID.randomUUID()
        var id: String? = null
        try {
            instrumentation.runOnMainSync {
                AnnotationEditor.show(activity, null, null, phrase, "HIGHLIGHT")
            }
            // Without the window, Espresso may look for the button in the screen under the dialog.
            onView(withText("Guardar")).inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog()).perform(click())
            id = runBlocking {
                val dao = AppDatabase.get(context).readingDao()
                var found = dao.allNotes().firstOrNull { it.quote == phrase }
                for (attempt in 0..60) {
                    if (found != null) break
                    delay(100)
                    found = dao.allNotes().firstOrNull { it.quote == phrase }
                }
                found?.id
            }
            assertNotNull("The annotation was not stored without optional body", id)
        } finally {
            id?.let { saved -> runBlocking { ReadingRepository(context).setDeleted(saved, true) } }
            instrumentation.runOnMainSync { activity.finish() }
        }
    }


    @Test fun notebookRelationsReuseCanonicalModelAndAnchorTheSelectedNote() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val db = AppDatabase.get(context)
        val suffix = UUID.randomUUID().toString()
        val first = com.javierrb35.bibliotecaia.data.AnnotationEntity(
            "relation-first-$suffix", null, null, "", "Primera relación $suffix", "NOTE", 0, 1L, 1L)
        val second = first.copy(id = "relation-second-$suffix", body = "Segunda relación $suffix")
        runBlocking {
            db.readingDao().insertAnnotation(first)
            db.readingDao().insertAnnotation(second)
        }
        val relation = com.javierrb35.bibliotecaia.data.AnnotationRelation.between(first.id, second.id, "Motivo de prueba")
        val activity = instrumentation.startActivitySync(
            Intent(context, KnowledgeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        ) as KnowledgeActivity
        try {
            onView(withHint("Buscar en mi conocimiento")).perform(replaceText(first.body), closeSoftKeyboard())
            onView(org.hamcrest.Matchers.allOf(
                withText(org.hamcrest.Matchers.containsString(first.body)),
                androidx.test.espresso.matcher.ViewMatchers.isDescendantOfA(
                    androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom(
                        androidx.recyclerview.widget.RecyclerView::class.java))
            )).perform(click())
            onView(withText("Más opciones")).perform(click())
            onView(withText("Relaciones")).perform(click())
            onView(withText("Añadir relación")).perform(click())
            // The first note is already anchored; only the second is requested.
            onView(withText("Segunda anotación")).check(matches(isDisplayed()))
            onView(withHint("Buscar texto de anotación")).perform(replaceText(second.body), closeSoftKeyboard())
            onView(withText("Buscar")).perform(click())
            onView(withText(second.body)).perform(click())
            onView(withHint("Motivo del vínculo")).perform(replaceText(relation.reason), closeSoftKeyboard())
            onView(withText("Guardar")).perform(click())
            runBlocking {
                var saved = db.readingAnalyticsEditDao().find(relation.id)
                for (attempt in 0..60) {
                    if (saved != null) break
                    delay(100)
                    saved = db.readingAnalyticsEditDao().find(relation.id)
                }
                assertNotNull(saved)
                assertEquals("ANNOTATION_RELATION", saved!!.kind)
                assertEquals(relation, com.javierrb35.bibliotecaia.data.AnnotationRelation.decode(saved.payload))
                assertEquals(first.body, db.readingDao().annotation(first.id)!!.body)
                assertEquals(second.body, db.readingDao().annotation(second.id)!!.body)
            }
            onView(withText("Cerrar")).perform(click())
            onView(withContentDescription("Opciones de conocimiento")).perform(click())
            onView(withText("Relaciones entre anotaciones")).perform(click())
            onView(withText(org.hamcrest.Matchers.containsString(relation.reason))).check(matches(isDisplayed()))
            onView(withText("Cerrar")).perform(click())
        } finally {
            runBlocking {
                ReadingRepository(context).setDeleted(first.id, true)
                ReadingRepository(context).setDeleted(second.id, true)
                val old = db.readingAnalyticsEditDao().find(relation.id)
                if (old != null) db.readingAnalyticsEditDao().change(relation.id, old.kind,
                    relation.copy(deleted = true).encode(), old.writer, old)
            }
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    private fun awaitSaved(body: String): String? = runBlocking {
        val dao = AppDatabase.get(InstrumentationRegistry.getInstrumentation().targetContext)
            .readingDao()
        var saved = dao.allNotes().firstOrNull { it.body == body }
        for (attempt in 0..60) {
            if (saved != null) break
            delay(100)
            saved = dao.allNotes().firstOrNull { it.body == body }
        }
        saved?.id
    }
}
