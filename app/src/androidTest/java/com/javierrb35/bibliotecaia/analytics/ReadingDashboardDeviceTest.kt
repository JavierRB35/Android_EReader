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
        }
    }
}
