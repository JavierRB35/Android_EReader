package com.javierrb35.bibliotecaia.ai

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Adaptadores BYOK: Gemini, Groq, OpenRouter y Cloudflare Workers AI.
 * Los cuerpos de petición se construyen con funciones puras (testeables) y las
 * llamadas usan HTTPS con timeouts acotados. Errores diferenciados para diagnóstico:
 * red, clave inválida, cuota, permisos, modelo y servidor.
 */
object AiClients {

    const val GEMINI = "gemini"
    const val GROQ = "groq"
    const val OPENROUTER = "openrouter"
    const val CLOUDFLARE = "cloudflare"

    const val GEMINI_MODEL = "gemini-3.6-flash"
    const val GROQ_MODEL = "openai/gpt-oss-20b"
    const val OPENROUTER_MODEL = "openrouter/free"
    const val CLOUDFLARE_MODEL = "@cf/meta/llama-3.1-8b-instruct-fp8"
    const val OPENROUTER_KEYS_URL = "https://openrouter.ai/settings/keys"
    const val CLOUDFLARE_KEYS_URL = "https://dash.cloudflare.com/profile/api-tokens"

    fun providerName(provider: String): String = when (provider) {
        GEMINI -> "Gemini"
        GROQ -> "Groq"
        OPENROUTER -> "OpenRouter"
        CLOUDFLARE -> "Cloudflare"
        else -> provider
    }

    fun validCloudflareAccount(account: String): Boolean = account.matches(Regex("[a-fA-F0-9]{32}"))

    // Keep the account and token together in a single encrypted KeyStore entry.
    fun cloudflareCredential(account: String, token: String): String {
        require(validCloudflareAccount(account) && token.isNotBlank() && !token.contains(':'))
        return "$account:$token"
    }

    const val GEMINI_KEYS_URL = "https://aistudio.google.com/apikey"
    const val GROQ_KEYS_URL = "https://console.groq.com/keys"
    const val GEMINI_DOCS_URL = "https://ai.google.dev/gemini-api/docs"
    const val GROQ_DOCS_URL = "https://console.groq.com/docs"

    private const val TIMEOUT_MS = 30_000

    enum class AiErrorKind { NETWORK, TIMEOUT, INVALID_KEY, QUOTA, PERMISSION, MODEL, REQUEST, SERVER, PARSE }

    class AiException(val kind: AiErrorKind, message: String) : IOException(message)

    data class Answer(val text: String, val provider: String, val model: String)

    // ---------- cuerpos de petición (puros, testeables) ----------

    const val SYSTEM_INSTRUCTION =
        "Eres el asistente de lectura de Biblioteca IA. Responde SOLO con información " +
        "contenida en los FRAGMENTOS del libro que se te entregan, citando el fragmento " +
        "usado como [1], [2]… según su numeración. Si la respuesta no está en los " +
        "fragmentos, responde primero exactamente «No aparece en el libro.» y después, " +
        "si puedes aportar contexto externo, añádelo en un párrafo que comience por " +
        "«Externo:». Sé conciso."

    fun geminiBody(question: String, fragments: List<String>, history: List<Pair<String, String>>,
                   systemInstruction: String = SYSTEM_INSTRUCTION): JSONObject {
        val contents = JSONArray()
        history.forEach { (role, text) ->
            contents.put(JSONObject().put("role", if (role == "user") "user" else "model")
                .put("parts", JSONArray().put(JSONObject().put("text", text))))
        }
        contents.put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text",
            contextBlock(fragments) + "\n\nPregunta: " + question))))
        return JSONObject()
            .put("contents", contents)
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemInstruction))))
            .put("generationConfig", JSONObject().put("temperature", 0.2))
    }

    fun groqBody(question: String, fragments: List<String>, history: List<Pair<String, String>>,
                 systemInstruction: String = SYSTEM_INSTRUCTION): JSONObject {
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", systemInstruction))
        history.forEach { (role, text) ->
            messages.put(JSONObject().put("role", if (role == "user") "user" else "assistant").put("content", text))
        }
        messages.put(JSONObject().put("role", "user")
            .put("content", contextBlock(fragments) + "\n\nPregunta: " + question))
        return JSONObject()
            .put("model", GROQ_MODEL)
            .put("messages", messages)
            .put("temperature", 0.2)
    }

    fun openRouterBody(question: String, fragments: List<String>, history: List<Pair<String, String>>,
                       systemInstruction: String = SYSTEM_INSTRUCTION): JSONObject =
        groqBody(question, fragments, history, systemInstruction)
            .put("model", OPENROUTER_MODEL)
            .put("max_tokens", 2048)
            .put("provider", JSONObject()
                .put("data_collection", "deny")
                .put("zdr", true)
                .put("max_price", JSONObject().put("prompt", 0).put("completion", 0).put("request", 0)))

    fun cloudflareBody(question: String, fragments: List<String>, history: List<Pair<String, String>>,
                       systemInstruction: String = SYSTEM_INSTRUCTION): JSONObject =
        groqBody(question, fragments, history, systemInstruction)
            .put("model", CLOUDFLARE_MODEL)
            .put("max_tokens", 2048)

    fun contextBlock(fragments: List<String>): String = buildString {
        append("FRAGMENTOS DEL LIBRO:\n")
        fragments.forEachIndexed { i, fragment ->
            append("\n[${i + 1}] ").append(fragment)
        }
    }

    // ---------- parseo de respuestas (puro, testeable) ----------

    fun parseGemini(body: String): String {
        val root = JSONObject(body)
        val candidates = root.optJSONArray("candidates") ?: throw AiException(AiErrorKind.PARSE, "Respuesta sin candidatos")
        val first = candidates.optJSONObject(0) ?: throw AiException(AiErrorKind.PARSE, "Respuesta vacía")
        val content = first.optJSONObject("content") ?: throw AiException(AiErrorKind.PARSE, "Sin contenido")
        val parts = content.optJSONArray("parts") ?: throw AiException(AiErrorKind.PARSE, "Sin partes")
        val text = StringBuilder()
        for (i in 0 until parts.length()) {
            text.append(parts.optJSONObject(i)?.optString("text") ?: "")
        }
        return text.toString().ifBlank { throw AiException(AiErrorKind.PARSE, "Respuesta vacía") }
    }

    fun parseGroq(body: String): String {
        val root = JSONObject(body)
        val choices = root.optJSONArray("choices") ?: throw AiException(AiErrorKind.PARSE, "Respuesta sin opciones")
        val message = choices.optJSONObject(0)?.optJSONObject("message")
            ?: throw AiException(AiErrorKind.PARSE, "Respuesta vacía")
        return message.optString("content").ifBlank { throw AiException(AiErrorKind.PARSE, "Respuesta vacía") }
    }

    // ---------- llamada real ----------

    fun ask(provider: String, key: String, question: String, fragments: List<String>,
            history: List<Pair<String, String>>,
            geminiModel: String = GEMINI_MODEL,
            systemInstruction: String = SYSTEM_INSTRUCTION): Answer {
        val cloudflareParts = if (provider == CLOUDFLARE) key.split(':', limit = 2) else emptyList()
        if (provider == CLOUDFLARE &&
            (cloudflareParts.size != 2 || !validCloudflareAccount(cloudflareParts[0]) || cloudflareParts[1].isBlank())) {
            throw AiException(AiErrorKind.INVALID_KEY, "Configura el identificador de cuenta y el token Cloudflare.")
        }
        val route: Triple<String, JSONObject, (String) -> String> = when (provider) {
            GEMINI -> Triple(
                "https://generativelanguage.googleapis.com/v1beta/models/$geminiModel:generateContent",
                geminiBody(question, fragments, history, systemInstruction),
                ::parseGemini,
            )
            GROQ -> Triple(
                "https://api.groq.com/openai/v1/chat/completions",
                groqBody(question, fragments, history, systemInstruction),
                ::parseGroq,
            )
            OPENROUTER -> Triple(
                "https://openrouter.ai/api/v1/chat/completions",
                openRouterBody(question, fragments, history, systemInstruction), ::parseGroq)
            CLOUDFLARE -> Triple(
                "https://api.cloudflare.com/client/v4/accounts/${cloudflareParts[0]}/ai/v1/chat/completions",
                cloudflareBody(question, fragments, history, systemInstruction), ::parseGroq)
            else -> throw AiException(AiErrorKind.INVALID_KEY, "Proveedor desconocido: $provider")
        }
        val connection = URL(route.first).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = TIMEOUT_MS
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        if (provider == GEMINI) connection.setRequestProperty("x-goog-api-key", key)
        else connection.setRequestProperty("Authorization", "Bearer " + (if (provider == CLOUDFLARE) cloudflareParts[1] else key))
        try {
            connection.outputStream.use { it.write(route.second.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val payload = ((if (status in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: "")
            val isExtra = provider == OPENROUTER || provider == CLOUDFLARE
            if (status !in 200..299) {
                // Never expose arbitrary provider error text (it may echo credentials or prompts).
                if (provider == OPENROUTER && status == 404 &&
                    extractProviderMessage(payload).contains("No endpoints found", ignoreCase = true))
                    throw AiException(AiErrorKind.SERVER, "No hay un modelo gratuito compatible con la privacidad requerida.")
                throw classifyHttp(status, if (isExtra) "" else payload)
            }
            val model = when (provider) {
                GEMINI -> geminiModel
                GROQ -> GROQ_MODEL
                CLOUDFLARE -> CLOUDFLARE_MODEL
                else -> {
                    val root = JSONObject(payload)
                    root.optJSONObject("error")?.let {
                        throw classifyHttp(it.optInt("code", 400), "")
                    }
                    root.optString("model").ifBlank {
                        throw AiException(AiErrorKind.PARSE, "OpenRouter no identificó el modelo utilizado.")
                    }
                }
            }
            return Answer(route.third(payload), provider, model)
        } catch (e: AiException) {
            throw e
        } catch (_: org.json.JSONException) {
            throw AiException(AiErrorKind.PARSE, "Respuesta no válida del proveedor.")
        } catch (_: java.net.SocketTimeoutException) {
            throw AiException(AiErrorKind.TIMEOUT, "El proveedor ha agotado el tiempo de espera.")
        } catch (_: java.io.IOException) {
            throw AiException(AiErrorKind.NETWORK, "Sin conexión con el proveedor.")
        } finally {
            connection.disconnect()
        }
    }

    fun classifyHttp(status: Int, payload: String): AiException {
        val detail = extractProviderMessage(payload)
        return when {
            status == 401 || (status == 400 && detail.contains("API key", ignoreCase = true)) ->
                AiException(AiErrorKind.INVALID_KEY, "Clave inválida o mal formada.")
            status == 403 ->
                AiException(AiErrorKind.PERMISSION, "Clave sin permiso o restringida.")
            status == 429 ->
                AiException(AiErrorKind.QUOTA, "Cuota o límite de uso agotado; reintenta más tarde.")
            status == 404 ->
                AiException(AiErrorKind.MODEL, "El modelo solicitado no está disponible.")
            status in 500..599 ->
                AiException(AiErrorKind.SERVER, "El proveedor tiene un problema temporal.")
            else -> AiException(AiErrorKind.REQUEST, "El proveedor ha rechazado la petición (HTTP $status). $detail")
        }
    }

    private fun extractProviderMessage(payload: String): String = try {
        val root = JSONObject(payload)
        root.optJSONObject("error")?.optString("message")
            ?: root.optString("message")
    } catch (_: Exception) {
        payload.take(200)
    }
}
