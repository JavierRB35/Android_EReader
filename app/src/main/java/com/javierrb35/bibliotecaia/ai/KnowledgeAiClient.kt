package com.javierrb35.bibliotecaia.ai

import android.content.Context
import com.javierrb35.bibliotecaia.ui.KnowledgeAiRequest

/** Uses exactly the existing BYOK provider and fallback consent; no storage or new service. */
internal object KnowledgeAiClient {
    fun ask(context: Context, request: KnowledgeAiRequest.Request): AiClients.Answer =
        AiFallbackRouter.ask(
            geminiConfigured = !AiKeyStore.getKey(context, AiClients.GEMINI).isNullOrBlank(),
            groqConfigured = !AiKeyStore.getKey(context, AiClients.GROQ).isNullOrBlank(),
            fallbackAllowed = { AiFallbackConsent.enabled(context) }
        ) { provider ->
            val key = AiKeyStore.getKey(context, provider)?.takeIf { it.isNotBlank() }
                ?: throw AiClients.AiException(AiClients.AiErrorKind.INVALID_KEY, "Configura la clave en Ajustes.")
            AiClients.ask(provider, key, request.action.question, request.fragments, emptyList(),
                geminiModel = AiModelSettings.current(context), systemInstruction = KnowledgeAiRequest.SYSTEM)
        }
}
