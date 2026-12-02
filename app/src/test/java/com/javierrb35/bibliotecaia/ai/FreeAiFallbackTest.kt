package com.javierrb35.bibliotecaia.ai

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class FreeAiFallbackTest {
    private val providers = listOf(AiClients.GEMINI, AiClients.GROQ, AiClients.OPENROUTER, AiClients.CLOUDFLARE)
    private fun answer(provider: String) = AiClients.Answer("synthetic response", provider, "model")
    private fun failure(kind: AiClients.AiErrorKind) = AiClients.AiException(kind, kind.name)

    @Test fun traversesFourProvidersOnlyAfterRecoverableFailures() {
        val calls = mutableListOf<String>()
        val result = AiFallbackRouter.askOrdered(providers, { true }) {
            calls += it
            when (it) {
                AiClients.GEMINI -> throw failure(AiClients.AiErrorKind.QUOTA)
                AiClients.GROQ -> throw failure(AiClients.AiErrorKind.SERVER)
                AiClients.OPENROUTER -> throw failure(AiClients.AiErrorKind.TIMEOUT)
                else -> answer(it)
            }
        }
        assertEquals(providers, calls)
        assertEquals(AiClients.CLOUDFLARE, result.provider)
    }

    @Test fun skipsUnavailableAndRevokedBackupsAndStopsAtFirstSuccess() {
        val calls = mutableListOf<String>()
        var routerAllowed = true
        val result = AiFallbackRouter.askOrdered(providers, {
            it != AiClients.GROQ && (it != AiClients.OPENROUTER || routerAllowed)
        }) {
            calls += it
            if (it == AiClients.GEMINI) {
                routerAllowed = false
                throw failure(AiClients.AiErrorKind.QUOTA)
            }
            answer(it)
        }
        assertEquals(listOf(AiClients.GEMINI, AiClients.CLOUDFLARE), calls)
        assertEquals(AiClients.CLOUDFLARE, result.provider)
        assertEquals(AiClients.OPENROUTER, AiFallbackRouter.askOrdered(providers,
            { it == AiClients.OPENROUTER }, ::answer).provider)
    }

    @Test fun permissionFailureOrCancellationStopsChain() {
        for (error in listOf(failure(AiClients.AiErrorKind.PERMISSION),
                failure(AiClients.AiErrorKind.PARSE), CancellationException("cancelled"))) {
            val calls = mutableListOf<String>()
            try {
                AiFallbackRouter.askOrdered(providers, { true }) {
                    calls += it
                    if (it == AiClients.GEMINI) throw failure(AiClients.AiErrorKind.SERVER)
                    throw error
                }
                fail("must stop")
            } catch (e: Exception) {
                assertEquals(listOf(AiClients.GEMINI, AiClients.GROQ), calls)
                if (error is CancellationException) assertSame(error, e)
                else assertSame(error, e.cause)
            }
        }
    }

    @Test fun exhaustedChainIsBoundedAndReportsAttempts() {
        val calls = mutableListOf<String>()
        try {
            AiFallbackRouter.askOrdered(providers + providers, { true }) {
                calls += it
                throw failure(AiClients.AiErrorKind.QUOTA)
            }
            fail("must report failure")
        } catch (e: AiFallbackRouter.BothUnavailableException) {
            assertEquals(providers, calls)
            assertEquals(3, e.suppressed.size)
            assertTrue(e.message!!.contains("Cloudflare"))
        }
    }

    @Test fun extraBodiesPreserveContextAndEnforceFreeRouterPrivacyAndPrice() {
        val history = listOf("user" to "earlier", "assistant" to "answer")
        val router = AiClients.openRouterBody("question", listOf("fragment"), history, "instruction")
        val cf = AiClients.cloudflareBody("question", listOf("fragment"), history, "instruction")
        assertEquals("openrouter/free", router.getString("model"))
        val policy = router.getJSONObject("provider")
        assertEquals("deny", policy.getString("data_collection"))
        assertTrue(policy.getBoolean("zdr"))
        for (field in listOf("prompt", "completion", "request"))
            assertEquals(0, policy.getJSONObject("max_price").getInt(field))
        assertEquals(AiClients.CLOUDFLARE_MODEL, cf.getString("model"))
        assertFalse(cf.has("provider"))
        assertEquals(router.getJSONArray("messages").toString(), cf.getJSONArray("messages").toString())
        assertTrue(cf.getJSONArray("messages").getJSONObject(3).getString("content").contains("[1] fragment"))
        assertEquals("answer", AiClients.parseGroq("""{"choices":[{"message":{"content":"answer"}}]}"""))
    }

    @Test fun cloudflareAccountCannotInjectUrlAndMalformedCredentialFailsBeforeNetwork() {
        val account = "0123456789abcdef0123456789abcdef"
        assertTrue(AiClients.validCloudflareAccount(account))
        assertFalse(AiClients.validCloudflareAccount("../other"))
        assertFalse(AiClients.validCloudflareAccount(account + "/x"))
        assertEquals("$account:token", AiClients.cloudflareCredential(account, "token"))
        try {
            AiClients.ask(AiClients.CLOUDFLARE, "invalid", "test", emptyList(), emptyList())
            fail("must reject malformed credentials")
        } catch (e: AiClients.AiException) {
            assertEquals(AiClients.AiErrorKind.INVALID_KEY, e.kind)
        }
    }
}
