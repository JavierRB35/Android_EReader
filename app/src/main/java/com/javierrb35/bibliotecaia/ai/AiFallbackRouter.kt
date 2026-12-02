package com.javierrb35.bibliotecaia.ai

import android.content.Context
import java.io.IOException
import java.util.concurrent.CancellationException

/** One bounded request per authorized provider; no retries on permissions, bad
 * keys, model/parse errors or cancellation. All callers share the same router. */
internal object AiFallbackRouter {
    class BothUnavailableException(cause: Throwable, attempted: List<String> = listOf(AiClients.GEMINI, AiClients.GROQ)) :
        IOException("No han respondido los proveedores: " +
            attempted.joinToString(" → ") { AiClients.providerName(it) } +
            ". Comprueba las cuotas y las claves en Ajustes.", cause)

    fun eligible(error: AiClients.AiException): Boolean = when (error.kind) {
        AiClients.AiErrorKind.QUOTA, AiClients.AiErrorKind.SERVER, AiClients.AiErrorKind.TIMEOUT -> true
        else -> false
    }

    /** Pure routing policy; checks availability/authorization immediately before each call. */
    fun askOrdered(providers: List<String>, permitted: (String) -> Boolean,
                   generate: (String) -> AiClients.Answer): AiClients.Answer {
        val failures = mutableListOf<Exception>()
        val attempted = mutableListOf<String>()
        for (provider in providers.distinct()) {
            if (!permitted(provider)) continue
            attempted += provider
            try {
                return generate(provider)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failures += error
                if (error !is AiClients.AiException || !eligible(error)) break
            }
        }
        val last = failures.lastOrNull() ?: throw AiClients.AiException(
            AiClients.AiErrorKind.INVALID_KEY, "Configura y autoriza un proveedor de IA en Ajustes.")
        if (failures.size == 1) throw last
        val combined = BothUnavailableException(last, attempted)
        failures.dropLast(1).forEach { combined.addSuppressed(it) }
        throw combined
    }

    /** Legacy contract kept for callers/tests: Groq-only remains a direct provider. */
    fun ask(geminiConfigured: Boolean, groqConfigured: Boolean, fallbackAllowed: () -> Boolean,
            generate: (String) -> AiClients.Answer): AiClients.Answer =
        askOrdered(listOf(AiClients.GEMINI, AiClients.GROQ), { provider ->
            if (provider == AiClients.GEMINI) geminiConfigured
            else groqConfigured && (!geminiConfigured || fallbackAllowed())
        }, generate)

    private fun permitted(context: Context, provider: String, geminiConfigured: Boolean): Boolean {
        if (AiKeyStore.getKey(context, provider).isNullOrBlank()) return false
        return when (provider) {
            AiClients.GEMINI -> true
            AiClients.GROQ -> !geminiConfigured || AiFallbackConsent.enabled(context)
            else -> AiFallbackConsent.extraEnabled(context, provider)
        }
    }

    fun hasConfigured(context: Context): Boolean {
        val geminiConfigured = !AiKeyStore.getKey(context, AiClients.GEMINI).isNullOrBlank()
        return AiKeyStore.providers().any { permitted(context, it, geminiConfigured) }
    }

    fun askConfigured(context: Context, question: String, fragments: List<String>,
                      history: List<Pair<String, String>>,
                      systemInstruction: String = AiClients.SYSTEM_INSTRUCTION): AiClients.Answer {
        // A disappearing Gemini key must not turn a previously revoked Groq backup into a direct provider.
        val geminiConfigured = !AiKeyStore.getKey(context, AiClients.GEMINI).isNullOrBlank()
        return askOrdered(AiKeyStore.providers(), { permitted(context, it, geminiConfigured) }) { provider ->
            val key = AiKeyStore.getKey(context, provider) ?: throw AiClients.AiException(
                AiClients.AiErrorKind.INVALID_KEY, "La clave del proveedor ya no está disponible.")
            AiClients.ask(provider, key, question, fragments, history,
                geminiModel = AiModelSettings.current(context), systemInstruction = systemInstruction)
        }
    }
}
