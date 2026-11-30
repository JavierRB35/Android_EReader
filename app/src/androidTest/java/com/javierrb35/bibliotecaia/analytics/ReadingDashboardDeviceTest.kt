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
}
