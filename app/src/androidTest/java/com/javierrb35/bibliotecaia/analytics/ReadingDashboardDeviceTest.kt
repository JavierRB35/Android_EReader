package com.javierrb35.bibliotecaia.analytics

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.*
import com.javierrb35.bibliotecaia.ui.MainActivity
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReadingDashboardDeviceTest {
    @Test fun dashboardOpensFromHomeAndPeriodSurvivesRecreation() {
        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withContentDescription("Análisis de lectura")).perform(click())
            onView(withText("Análisis de lectura")).check(matches(isDisplayed()))
            onView(withContentDescription("Período")).perform(click())
            onView(withText("Hoy")).perform(click())
            onView(withText("Hoy")).check(matches(isDisplayed()))
            onView(withContentDescription("Volver")).perform(click())
        }
        ActivityScenario.launch(ReadingDashboardActivity::class.java).use { scenario ->
            onView(withText("Hoy")).check(matches(isDisplayed()))
            scenario.recreate()
            onView(withText("Hoy")).check(matches(isDisplayed()))
            onView(withText("Limpiar")).perform(click())
            onView(withText("7 días")).check(matches(isDisplayed()))
            onView(withText("Filtros avanzados")).perform(click())
            onView(withText("Solo favoritos: No")).perform(click())
            onView(withText("Vistas guardadas")).perform(click())
            onView(withText("Guardar vista actual")).perform(click())
            val name = "Vista prueba-" + java.util.UUID.randomUUID().toString().take(8)
            onView(isAssignableFrom(android.widget.EditText::class.java)).perform(
                androidx.test.espresso.action.ViewActions.replaceText(name),
                androidx.test.espresso.action.ViewActions.closeSoftKeyboard())
            onView(withText("Guardar")).perform(click())
            onView(withText("Limpiar")).perform(click())
            onView(withText("Vistas guardadas")).perform(click())
            onView(withText(name)).perform(click())
            onView(withText("Aplicar")).perform(click())
            scenario.recreate()
            onView(withText("Filtros avanzados")).perform(click())
            onView(withText("Solo favoritos: Sí")).check(matches(isDisplayed()))
            onView(withText("Cerrar")).perform(click())
            onView(withText("Vistas guardadas")).perform(click())
            onView(withText(name)).perform(click())
            onView(withText("Eliminar")).perform(click())
            onView(withText("Limpiar")).perform(click())
        }
    }

    @Test fun bookShortcutDoesNotOverrideSelectionAfterRecreation() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("reading_dashboard", android.content.Context.MODE_PRIVATE)
        val before = prefs.all.toMap()
        val hash = "f".repeat(64)
        try {
            prefs.edit().clear().commit()
            val intent = android.content.Intent(context, ReadingDashboardActivity::class.java)
                .putExtra("book_hash", hash)
            ActivityScenario.launch<ReadingDashboardActivity>(intent).use { scenario ->
                onView(withText("Libro seleccionado")).check(matches(isDisplayed()))
                onView(withText("Libro seleccionado")).perform(click())
                onView(withText("Todos los libros")).perform(click())
                onView(withText("Todos los libros")).check(matches(isDisplayed()))
                scenario.recreate()
                onView(withText("Todos los libros")).check(matches(isDisplayed()))
                org.junit.Assert.assertEquals("", prefs.getString("book", null))
            }
        } finally {
            // Only these tests' dashboard settings are touched; keep other tests' saved views.
            val editor = prefs.edit().clear()
            before.forEach { (key, value) ->
                when (value) {
                    is String -> editor.putString(key, value)
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Float -> editor.putFloat(key, value)
                    is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
                }
            }
            editor.commit()
        }
    }

    @Test fun bibliographicEditorSavesExplicitLanguageAndEra() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val db = com.javierrb35.bibliotecaia.data.AppDatabase.get(context)
        val hash = java.util.UUID.randomUUID().toString().replace("-", "") +
            java.util.UUID.randomUUID().toString().replace("-", "")
        val profile = com.javierrb35.bibliotecaia.data.ReadingBibliographicProfile(hash)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                var opening: kotlinx.coroutines.Job? = null
                scenario.onActivity { activity ->
                    opening = ReadingBibliographyDialog.show(activity, db, listOf(hash to "Obra de prueba"), hash) {}
                }
                kotlinx.coroutines.runBlocking { requireNotNull(opening).join() }
                onView(withHint("Idioma")).perform(androidx.test.espresso.action.ViewActions.replaceText("Español"),
                    androidx.test.espresso.action.ViewActions.closeSoftKeyboard())
                onView(withHint("Época")).perform(androidx.test.espresso.action.ViewActions.replaceText("Siglo XIX"),
                    androidx.test.espresso.action.ViewActions.closeSoftKeyboard())
                onView(withText("Guardar")).perform(click())
                var saved: com.javierrb35.bibliotecaia.data.ReadingAnalyticsEdit? = null
                kotlinx.coroutines.runBlocking {
                    repeat(50) {
                        if (saved == null) {
                            saved = db.readingAnalyticsEditDao().find(profile.id)
                            if (saved == null) kotlinx.coroutines.delay(100)
                        }
                    }
                }
                org.junit.Assert.assertNotNull("Profile must be committed", saved)
                val value = com.javierrb35.bibliotecaia.data.ReadingBibliographicProfile.decode(requireNotNull(saved).payload)
                org.junit.Assert.assertEquals("Español", value.language)
                org.junit.Assert.assertEquals("Siglo XIX", value.era)
            }
        } finally {
            kotlinx.coroutines.runBlocking {
                val old = db.readingAnalyticsEditDao().find(profile.id)
                if (old != null) db.readingAnalyticsEditDao().change(profile.id, "BOOK_PROFILE",
                    profile.copy(deleted = true).encode(), "test-cleanup", old)
            }
        }
    }

    @Test fun localHoursRemainSelectedAfterRecreation() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("reading_dashboard", android.content.Context.MODE_PRIVATE)
        val previous = prefs.getString("dimensions", null)
        prefs.edit().putString("dimensions", ReadingDimensions(hours = setOf(1)).encode()).commit()
        try {
            ActivityScenario.launch(ReadingDashboardActivity::class.java).use { scenario ->
                repeat(2) { round ->
                    if (round == 1) scenario.recreate()
                    onView(withText("Horas del día")).perform(click())
                    onView(withText("01:00–02:00")).check(matches(isChecked()))
                    onView(withText("00:00–01:00")).check(matches(org.hamcrest.Matchers.not(isChecked())))
                    onView(withText("Cancelar")).perform(click())
                }
            }
        } finally {
            if (previous == null) prefs.edit().remove("dimensions").commit()
            else prefs.edit().putString("dimensions", previous).commit()
        }
    }
}
