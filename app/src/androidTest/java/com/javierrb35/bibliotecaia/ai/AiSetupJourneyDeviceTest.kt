package com.javierrb35.bibliotecaia.ai

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isChecked
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.ui.SettingsActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AiSetupJourneyDeviceTest {
    @Test fun settingsOpensIndependentKeysAndDefaultBackup() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = app.getSharedPreferences("bibliotecaia_ai_fallback_consent", Context.MODE_PRIVATE)
        fun clean() {
            AiKeyStore.deleteKey(app, AiClients.GEMINI)
            AiKeyStore.deleteKey(app, AiClients.GROQ)
            prefs.edit().clear().commit()
        }
        clean()
        val scenario = ActivityScenario.launch<SettingsActivity>(Intent(app, SettingsActivity::class.java))
        try {
            onView(withText("Configurar inteligencia artificial")).perform(scrollTo(), click())
            onView(withContentDescription("Clave API de Gemini")).perform(scrollTo(), replaceText("synthetic-gemini"), closeSoftKeyboard())
            // Revisión UX 1.0: Gemini alone; the other providers are folded until asked for.
            onView(withContentDescription("Clave API de Groq")).check(matches(org.hamcrest.Matchers.not(isDisplayed())))
            onView(withText("Más proveedores")).perform(scrollTo(), click())
            onView(withContentDescription("Clave API de Groq")).perform(scrollTo()).check(matches(withText("")))
            onView(withContentDescription("Clave API de Groq")).perform(replaceText("synthetic-groq"), closeSoftKeyboard())
            onView(withText("Guardar clave Gemini")).perform(scrollTo(), click())
            assertEquals("synthetic-gemini", AiKeyStore.getKey(app, AiClients.GEMINI))
            assertNull(AiKeyStore.getKey(app, AiClients.GROQ))
            onView(withContentDescription("Clave API de Gemini")).perform(scrollTo()).check(matches(withText("")))
            onView(withContentDescription("Clave API de Groq")).perform(scrollTo()).check(matches(withText("synthetic-groq")))
            onView(withText("Guardar clave Groq")).perform(scrollTo(), click())
            assertEquals("synthetic-groq", AiKeyStore.getKey(app, AiClients.GROQ))
            assertEquals("synthetic-gemini", AiKeyStore.getKey(app, AiClients.GEMINI))
            onView(withContentDescription("Respaldo automático con Groq")).perform(scrollTo()).check(matches(isChecked()))
            assertTrue(AiFallbackConsent.enabled(app))
            onView(withContentDescription("Respaldo automático con Groq")).perform(click())
            assertFalse(AiFallbackConsent.enabled(app))
            onView(withText("Eliminar clave Groq")).perform(scrollTo(), click())
            onView(withText("Eliminar")).perform(click())
            assertNull(AiKeyStore.getKey(app, AiClients.GROQ))
            assertEquals("synthetic-gemini", AiKeyStore.getKey(app, AiClients.GEMINI))
            pressBack()
            onView(withText("Configurar inteligencia artificial")).perform(scrollTo()).check(matches(isDisplayed()))
        } finally {
            scenario.close()
            clean()
        }
    }

    @Test fun additionalProvidersRequireIndependentConsentAndRevokeOnReplacement() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val providers = listOf(AiClients.OPENROUTER, AiClients.CLOUDFLARE)
        fun clean() {
            providers.forEach {
                AiKeyStore.deleteKey(app, it)
                AiFallbackConsent.setExtraEnabled(app, it, false)
            }
        }
        clean()
        val account = "0123456789abcdef0123456789abcdef"
        val scenario = ActivityScenario.launch<AiSetupActivity>(Intent(app, AiSetupActivity::class.java))
        try {
            onView(withText("Más proveedores")).perform(scrollTo(), click())
            onView(withContentDescription("Clave API de OpenRouter"))
                .perform(scrollTo(), replaceText("synthetic-router"), closeSoftKeyboard())
            onView(withText("Guardar clave OpenRouter")).perform(scrollTo(), click())
            assertEquals("synthetic-router", AiKeyStore.getKey(app, AiClients.OPENROUTER))
            assertFalse(AiFallbackConsent.extraEnabled(app, AiClients.OPENROUTER))
            onView(withContentDescription("Respaldo automático con OpenRouter"))
                .perform(scrollTo(), click())
            assertTrue(AiFallbackConsent.extraEnabled(app, AiClients.OPENROUTER))
            onView(withContentDescription("Identificador de cuenta Cloudflare"))
                .perform(scrollTo(), replaceText(account), closeSoftKeyboard())
            onView(withContentDescription("Clave API de Cloudflare"))
                .perform(scrollTo(), replaceText("synthetic-cf"), closeSoftKeyboard())
            onView(withText("Guardar clave Cloudflare")).perform(scrollTo(), click())
            assertEquals(AiClients.cloudflareCredential(account, "synthetic-cf"),
                AiKeyStore.getKey(app, AiClients.CLOUDFLARE))
            assertFalse(AiFallbackConsent.extraEnabled(app, AiClients.CLOUDFLARE))
            onView(withContentDescription("Respaldo automático con Cloudflare"))
                .perform(scrollTo(), click())
            assertTrue(AiFallbackConsent.extraEnabled(app, AiClients.CLOUDFLARE))
            onView(withContentDescription("Clave API de OpenRouter"))
                .perform(scrollTo(), replaceText("replacement-router"), closeSoftKeyboard())
            onView(withText("Guardar clave OpenRouter")).perform(scrollTo(), click())
            assertFalse(AiFallbackConsent.extraEnabled(app, AiClients.OPENROUTER))
            assertTrue(AiFallbackConsent.extraEnabled(app, AiClients.CLOUDFLARE))
            scenario.recreate()
            onView(withContentDescription("Clave API de Cloudflare")).perform(scrollTo()).check(matches(withText("")))
            onView(withText("Eliminar clave Cloudflare")).perform(scrollTo(), click())
            onView(withText("Eliminar")).perform(click())
            assertNull(AiKeyStore.getKey(app, AiClients.CLOUDFLARE))
            assertFalse(AiFallbackConsent.extraEnabled(app, AiClients.CLOUDFLARE))
            assertEquals("replacement-router", AiKeyStore.getKey(app, AiClients.OPENROUTER))
        } finally {
            scenario.close()
            clean()
        }
    }

    @Test fun legacyDisabledAndNewExplicitOptOutAreNotOverridden() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = app.getSharedPreferences("bibliotecaia_ai_fallback_consent", Context.MODE_PRIVATE)
        AiKeyStore.deleteKey(app, AiClients.GROQ)
        prefs.edit().clear().commit()
        try {
            assertTrue(AiFallbackConsent.preferred(app))
            assertFalse(AiFallbackConsent.enabled(app))
            assertTrue(AiKeyStore.saveKey(app, AiClients.GROQ, "synthetic-groq"))
            prefs.edit().putBoolean("groq_fallback_authorized", false).commit()
            assertFalse(AiFallbackConsent.enabled(app))
            AiFallbackConsent.setEnabled(app, true)
            assertTrue(AiFallbackConsent.enabled(app))
            AiFallbackConsent.setEnabled(app, false)
            assertTrue(AiKeyStore.saveKey(app, AiClients.GROQ, "replacement-synthetic"))
            assertFalse(AiFallbackConsent.enabled(app))
        } finally {
            AiKeyStore.deleteKey(app, AiClients.GROQ)
            prefs.edit().clear().commit()
        }
    }
}
