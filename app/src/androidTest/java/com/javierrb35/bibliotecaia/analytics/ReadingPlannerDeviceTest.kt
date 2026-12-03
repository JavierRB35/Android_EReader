package com.javierrb35.bibliotecaia.analytics

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.*
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.*
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.data.*
import com.javierrb35.bibliotecaia.ui.MainActivity
import kotlinx.coroutines.runBlocking
import org.hamcrest.Matchers.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

@RunWith(AndroidJUnit4::class)
class ReadingPlannerDeviceTest {
    @Test fun optionalGoalUsesOnlyConfirmedWeeksAndPersistsAcrossReopening() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val prefs = context.getSharedPreferences("reading_planner", Context.MODE_PRIVATE)
        val before = prefs.all.toMap()
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val confirmed = (1L..5L).map { monday.minusWeeks(it) }
        val hash = "a".repeat(64)
        fun event(id: String, date: LocalDate, minutes: Long): ReadingActivityEntity {
            val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
            return ReadingActivityEntity(id, id, hash, "planner-test", start,
                start + minutes * 60_000L, zone.id, "MANUAL")
        }
        // Oldest to newest: 20, 40, 60, 80, 100 minutes. Unconfirmed
        // earlier activity must not influence the scenario or backtest.
        val events = confirmed.mapIndexed { i, day -> event("week-$i", day, (100 - i * 20).toLong()) } +
            listOf(event("unconfirmed", monday.minusWeeks(6), 500), event("today", today, 30))
        fun tap(label: String) = onView(withText(label)).inRoot(isDialog())
            .check(matches(isCompletelyDisplayed())).perform(click())
        fun await(label: String) {
            for (attempt in 0 until 100) {
                if (runCatching { onView(withText(label)).inRoot(isDialog()).check(matches(isDisplayed())) }.isSuccess) return
                android.os.SystemClock.sleep(50)
            }
            onView(withText(label)).inRoot(isDialog()).check(matches(isDisplayed()))
        }
        fun field(label: String, old: String, next: String) {
            val input = onView(allOf(isAssignableFrom(android.widget.EditText::class.java),
                withTagValue(equalTo<Any>("reading-planner:" + label))))
                .inRoot(isDialog())
            input.perform(scrollTo()).check(matches(withText(old)))
            input.perform(replaceText(next), closeSoftKeyboard())
            input.check(matches(withText(next)))
        }
        fun record() = runBlocking { requireNotNull(db.readingAnalyticsEditDao().find("goal")) }
        fun settings() = ReadingGoalSettings.decode(record().payload)
        fun checkPlan(vararg expected: String) {
            await("Plan de lectura")
            val message = onView(allOf(isAssignableFrom(android.widget.TextView::class.java),
                withText(containsString("Minutos registrados:")))).inRoot(isDialog())
            expected.forEach { message.check(matches(withText(containsString(it)))) }
        }
        fun weekLabel(day: LocalDate) = "Semana ${day} – ${day.plusDays(6)}: registro completo"
        try {
            prefs.edit().clear().commit()
            runBlocking { db.readingActivityDao().record(events) }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                fun open() {
                    scenario.onActivity { ReadingPlannerDialog.show(it, db) }
                    await("Objetivos y simulador")
                }
                open()
                // Opening and canceling must not create an objective.
                tap("Cancelar")
                assertNull(runBlocking { db.readingAnalyticsEditDao().find("goal") })
                open()
                field("Objetivo total (minutos)", "300", "180")
                field("Fecha límite (AAAA-MM-DD)", today.plusDays(6).toString(), today.plusDays(4).toString())
                field("Simulación: minutos por semana", "150", "75")
                tap("Calcular")
                checkPlan("Minutos registrados: 30 / 180", "Restantes según registros: 150",
                    "Días disponibles: 5", "Ritmo necesario: 30 min/día",
                    "Escenario manual (75 min/semana): 2 semanas",
                    "faltan al menos 4 semanas completas confirmadas")
                assertEquals(ReadingGoalSettings(180, today, today.plusDays(4), 75, emptySet()), settings())
                tap("Cerrar")
                open()
                for (day in confirmed) {
                    onView(withText(weekLabel(day))).inRoot(isDialog())
                        .perform(scrollTo()).check(matches(isNotChecked())).perform(click())
                }
                tap("Calcular")
                checkPlan("Previsión empírica, 5 semanas confirmadas:",
                    "Lento: 40 min/semana · 4 semanas",
                    "Central: 60 min/semana · 3 semanas",
                    "Rápido: 80 min/semana · 2 semanas",
                    "No es un intervalo de confianza ni una garantía.",
                    "Error absoluto medio retrospectivo:", "(1 predicciones)")
                assertEquals(confirmed.toSet(), settings().confirmed)
                val saved = record()
                tap("Cerrar")
                open()
                onView(withTagValue(equalTo<Any>("reading-planner:Objetivo total (minutos)")))
                    .inRoot(isDialog()).perform(scrollTo()).check(matches(withText("180")))
                for (day in confirmed) {
                    onView(withText(weekLabel(day))).inRoot(isDialog()).perform(scrollTo()).check(matches(isChecked()))
                }
                tap("Cancelar")
                assertEquals(saved, record())
                open()
                onView(withText("Borrar objetivo")).inRoot(isDialog()).perform(scrollTo())
                    .check(matches(isCompletelyDisplayed())).perform(click())
                tap("Borrar")
                repeat(100) {
                    if (settings().deleted) return@repeat
                    android.os.SystemClock.sleep(50)
                }
                assertTrue(settings().deleted)
                assertEquals(confirmed.toSet(), settings().confirmed)
                assertEquals(events.toSet(), runBlocking { db.readingActivityDao().all().toSet() })
                open()
                for (day in confirmed.take(1)) {
                    onView(withText(weekLabel(day))).inRoot(isDialog()).perform(scrollTo()).check(matches(isNotChecked()))
                }
                tap("Cancelar")
                assertTrue(settings().deleted)
            }
        } finally {
            db.close()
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
}
