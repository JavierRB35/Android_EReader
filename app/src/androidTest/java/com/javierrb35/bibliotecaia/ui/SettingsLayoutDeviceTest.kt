package com.javierrb35.bibliotecaia.ui

import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isChecked
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.isNotChecked
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.switchmaterial.SwitchMaterial
import com.javierrb35.bibliotecaia.R
import org.hamcrest.Matchers.allOf
import org.hamcrest.Matchers.instanceOf
import org.hamcrest.Matchers.not
import org.junit.Test
import org.junit.runner.RunWith

/** Revisión UX 1.0 (tanda 4b): Ajustes shows states, and keeps rarely needed tools folded. */
@RunWith(AndroidJUnit4::class)
class SettingsLayoutDeviceTest {
    @Test fun updateNoticesAreASwitchWithItsStateAndDiagnosticsStayUnderAdvanced() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val scenario = ActivityScenario.launch<SettingsActivity>(Intent(app, SettingsActivity::class.java))
        try {
            val allowed = NotificationManagerCompat.from(app).areNotificationsEnabled()
            onView(allOf(withText(R.string.settings_updates_notifications), instanceOf(SwitchMaterial::class.java)))
                .perform(scrollTo())
                .check(matches(allOf(isDisplayed(), if (allowed) isChecked() else isNotChecked())))
            onView(withText(if (allowed) "Activados: recibirás un aviso cuando haya una versión nueva."
                else "Desactivados: verás las versiones nuevas al abrir la app o con «Comprobar ahora»."))
                .perform(scrollTo()).check(matches(isDisplayed()))
            onView(withText("Diagnóstico del catálogo")).check(matches(not(isDisplayed())))
            onView(withText("Ver tiempos medidos")).check(matches(not(isDisplayed())))
            onView(withText(R.string.settings_advanced_show)).perform(scrollTo(), click())
            onView(withText("Diagnóstico del catálogo")).perform(scrollTo()).check(matches(isDisplayed()))
            // The options that leave Ajustes say so beforehand.
            onView(withText("Se abre en la biblioteca, donde verás el resultado."))
                .perform(scrollTo()).check(matches(isDisplayed()))
            onView(withText("Se abre en la biblioteca, que te pedirá confirmación antes de empezar."))
                .perform(scrollTo()).check(matches(isDisplayed()))
        } finally { scenario.close() }
    }
}
