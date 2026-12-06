package com.javierrb35.bibliotecaia.analytics

import android.content.Context
import com.javierrb35.bibliotecaia.ai.AiClients
import com.javierrb35.bibliotecaia.ai.AiFallbackConsent
import com.javierrb35.bibliotecaia.ai.AiFallbackRouter
import com.javierrb35.bibliotecaia.ai.AiKeyStore
import com.javierrb35.bibliotecaia.ai.AiModelSettings

internal object ReadingAnalystClient {
    fun ask(context: Context, request: ReadingAnalystRequest.Request): AiClients.Answer =
        AiFallbackRouter.ask(
            geminiConfigured = !AiKeyStore.getKey(context, AiClients.GEMINI).isNullOrBlank(),
            groqConfigured = !AiKeyStore.getKey(context, AiClients.GROQ).isNullOrBlank(),
            fallbackAllowed = { AiFallbackConsent.enabled(context) }
        ) { provider ->
            val key = AiKeyStore.getKey(context, provider)?.takeIf { it.isNotBlank() }
                ?: throw AiClients.AiException(AiClients.AiErrorKind.INVALID_KEY, "Configura una clave en Ajustes.")
            AiClients.ask(provider, key,
                "Describe patrones observados, límites de datos y recomendaciones concretas de lectura del catálogo aportado.",
                request.fragments, emptyList(), AiModelSettings.current(context), ReadingAnalystRequest.SYSTEM)
        }
}
