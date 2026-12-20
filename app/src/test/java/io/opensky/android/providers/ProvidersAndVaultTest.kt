package io.opensky.android.providers

import io.opensky.android.controls.ReviewMode
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.KeyGenerator

class ProvidersAndVaultTest {
    private class InMemorySecretStorage : SecretStorage {
        private val map = mutableMapOf<String, String>()
        override fun getString(key: String): String? = map[key]
        override fun putString(key: String, value: String) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
    }

    private class InMemoryConfigPersistence : ConfigPersistence {
        private var raw: String? = null
        override fun loadRaw(): String? = raw
        override fun saveRaw(json: String) { raw = json }
    }

    private fun testCrypto(): KeyCrypto {
        val gen = KeyGenerator.getInstance("AES").apply { init(256) }
        val key = gen.generateKey()
        return AesGcmCrypto { key }
    }

    @Test
    fun gatewayUrlValidatorEnforcesAndroidHttpsPolicyAllowsLoopbackAndAzure() {
        assertEquals("https://api.example.com/v1", GatewayUrlValidator.normalizeBaseUrl("https://api.example.com/v1/chat/completions"))
        assertEquals("http://127.0.0.1:11434/v1", GatewayUrlValidator.normalizeBaseUrl("http://127.0.0.1:11434/v1/"))
        assertEquals("http://localhost:8080/v1", GatewayUrlValidator.normalizeBaseUrl("http://localhost:8080/v1"))
        assertEquals("https://192.168.1.42:1234/v1", GatewayUrlValidator.normalizeBaseUrl("https://192.168.1.42:1234/v1"))
        assertFalse(GatewayUrlValidator.isOpenLanHttp("http://127.0.0.1:11434/v1"))
        assertEquals("/openai/v1/chat/completions", GatewayUrlValidator.chatCompletionsPath("https://myres.openai.azure.com"))

        // Rejects API keys pasted into the URL field with a friendly message
        var keyErr = ""
        try {
            GatewayUrlValidator.normalizeBaseUrl("AIzaSyFakeTestKey123456789")
        } catch (e: IllegalArgumentException) {
            keyErr = e.message.orEmpty()
        }
        assertTrue("Expected friendly API key guidance, got: $keyErr", keyErr.contains("API key", ignoreCase = true))

        // Rejects cleartext HTTP outside loopback (aligned with network_security_config.xml), credentials, queries, fragments
        val bad = listOf(
            "http://example.com/v1",
            "http://192.168.1.42:1234/v1",
            "https://user:pass@example.com/v1",
            "https://example.com/v1?key=abc",
            "https://example.com/v1#frag",
            "https://example.com/v1/chat/completions/chat/completions"
        )
        for (url in bad) {
            var threw = false
            try { GatewayUrlValidator.normalizeBaseUrl(url) } catch (_: IllegalArgumentException) { threw = true }
            assertTrue("Should reject $url", threw)
        }
    }

    @Test
    fun modelCatalogFetcherSupportsOpenRouterLiveAudioFiltering() = runTest {
        assertTrue(ProviderId.OPENROUTER_LIVE in ModelCatalogFetcher.BROWSABLE_PROVIDERS)
        val server = MockWebServer()
        server.start()
        try {
            val catalogJson = """
                {
                  "data": [
                    {"id":"google/gemini-2.5-flash","architecture":{"input_modalities":["text","image","audio"]},"supported_parameters":["tools"]},
                    {"id":"openai/gpt-4.1-mini","architecture":{"input_modalities":["text","image"]},"supported_parameters":["tools"]},
                    {"id":"meta/text-only","architecture":{"input_modalities":["text"]},"supported_parameters":["tools"]}
                  ]
                }
            """.trimIndent()
            server.enqueue(MockResponse().setResponseCode(200).setBody(catalogJson))
            server.enqueue(MockResponse().setResponseCode(200).setBody(catalogJson))
            val fetcher = ModelCatalogFetcher()

            val allVision = fetcher.fetchModels(ProviderId.OPENROUTER, overrideUrl = server.url("/models").toString())
            assertEquals(2, allVision.size)
            assertEquals("google/gemini-2.5-flash", allVision[0].id)
            assertTrue(allVision[0].supportsAudio)

            val liveAudioOnly = fetcher.fetchModels(ProviderId.OPENROUTER_LIVE, overrideUrl = server.url("/models").toString())
            assertEquals(1, liveAudioOnly.size)
            assertEquals("google/gemini-2.5-flash", liveAudioOnly[0].id)
            assertTrue(liveAudioOnly[0].supportsAudio)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun providerCatalogRecognizesKeysAndBlocksCrossProviderMismatch() {
        assertEquals(
            KeyRecognition.Matched("Google", ProviderId.GOOGLE),
            ProviderCatalog.recognizeApiKey("AIzaSyFakeTestKey123456789")
        )
        assertEquals(
            KeyRecognition.Matched("Google", ProviderId.GOOGLE),
            ProviderCatalog.recognizeApiKey("\u200BAIzaSyFakeTestKey123456789\uFEFF")
        )
        assertEquals(
            KeyRecognition.Matched("OpenRouter", ProviderId.OPENROUTER),
            ProviderCatalog.recognizeApiKey("sk-or-v1-1234567890")
        )
        assertEquals(
            KeyRecognition.Matched("Vercel AI Gateway", ProviderId.VERCEL),
            ProviderCatalog.recognizeApiKey("vck_1234567890")
        )
        assertEquals(
            KeyRecognition.Matched("TrustedRouter", ProviderId.TRUSTEDROUTER),
            ProviderCatalog.recognizeApiKey("sk-tr-v1-1234567890")
        )
        assertTrue(ProviderCatalog.recognizeApiKey("sk-1234567890") is KeyRecognition.Ambiguous)

        // Cross-provider mismatch rejected
        var threw = false
        try {
            ProviderCatalog.validateKeyForProvider(ProviderId.GOOGLE_LIVE, "sk-proj-abc1234567")
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun secureKeyVaultEncryptsAndBindsCustomServerKeysAndConfigEnforcesAi6() {
        val storage = InMemorySecretStorage()
        val vault = SecureKeyVault(storage, testCrypto())
        val configStore = ConfigStore(InMemoryConfigPersistence(), vault)

        vault.saveKey(ProviderId.GOOGLE_LIVE, "AIzaSySecretGoogleKey999")
        val rawStored = storage.getString(ProviderId.GOOGLE_LIVE.keySlot!!)!!
        assertFalse("Key must not be stored in plaintext", rawStored.contains("AIzaSy"))
        assertEquals("AIzaSySecretGoogleKey999", vault.readKey(ProviderId.GOOGLE_LIVE))

        // Custom server key bound to its base URL
        vault.saveKey(ProviderId.CUSTOM, "my-server-secret", "http://127.0.0.1:11434/v1")
        assertEquals("my-server-secret", vault.readKey(ProviderId.CUSTOM, "http://127.0.0.1:11434/v1"))
        assertEquals("", vault.readKey(ProviderId.CUSTOM, "http://127.0.0.1:8080/v1"))

        // AI-6: Switching provider resets shareControls, autoListen, and NEVER -> MATTERS
        configStore.switchProvider(ProviderId.GOOGLE_LIVE, ProviderId.GOOGLE_LIVE.defaultModel)
        configStore.updateSettings {
            it.copy(shareControls = true, reviewMode = ReviewMode.NEVER, autoListen = true)
        }
        assertEquals(ReviewMode.NEVER, configStore.get().reviewMode)
        assertTrue(configStore.get().shareControls)

        configStore.switchProvider(ProviderId.LOCAL_ONLY, ProviderId.LOCAL_ONLY.defaultModel)
        assertEquals(ReviewMode.MATTERS, configStore.get().reviewMode)
        assertFalse(configStore.get().shareControls)
        assertFalse(configStore.get().autoListen)
    }

    @Test
    fun connectionTesterChecksKeysAndProbesCustomVisionServer() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val tester = ConnectionTester()

            // 1. Key check succeeds on HTTP 200
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"name":"models/gemini-2.5-flash"}"""))
            tester.checkKey(
                ProviderId.GOOGLE_LIVE,
                "gemini-2.5-flash",
                "AIzaSyValidTestKey12345",
                overrideEndpoint = server.url("/v1beta/models/gemini-2.5-flash").toString()
            )
            val req = server.takeRequest()
            assertEquals("AIzaSyValidTestKey12345", req.getHeader("x-goog-api-key"))

            // 2. Key check refuses HTTP 401 cleanly with status + redacted error detail
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"bad key sk-proj-badkey12345"}}"""))
            var refusedMsg = ""
            try {
                tester.checkKey(
                    ProviderId.OPENAI,
                    "gpt-4.1-mini",
                    "sk-proj-badkey12345",
                    overrideEndpoint = server.url("/v1/models/gpt-4.1-mini").toString()
                )
            } catch (e: ConnectionRefusedException) {
                refusedMsg = e.message.orEmpty()
            }
            assertTrue("Expected HTTP 401 detail, got: $refusedMsg", refusedMsg.contains("HTTP 401") && refusedMsg.contains("rejected"))
            assertFalse("Error message must redact API keys!", refusedMsg.contains("badkey12345"))

            // 2b. HTTP 404 points users toward Gemini 2.5 Flash
            server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"message":"models/bad-model is not found"}}"""))
            var notFoundMsg = ""
            try {
                tester.checkKey(
                    ProviderId.GOOGLE_LIVE,
                    "bad-model",
                    "AIzaSyValidTestKey12345",
                    overrideEndpoint = server.url("/v1beta/models/bad-model").toString()
                )
            } catch (e: ConnectionRefusedException) {
                notFoundMsg = e.message.orEmpty()
            }
            assertTrue("Expected HTTP 404 model hint, got: $notFoundMsg", notFoundMsg.contains("HTTP 404") && notFoundMsg.contains("Gemini 2.5 Flash"))

            // 3. inspectServer lists /models and probes vision with red/blue test picture
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody("""{"data":[{"id":"qwen3-vl:2b"},{"id":"text-embed-3"}]}""")
            )
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody("""{"choices":[{"index":0,"finish_reason":"stop","message":{"role":"assistant","content":"Red blue"}}]}""")
            )
            val inspected = tester.inspectServer(server.url("/v1").toString())
            assertEquals(1, inspected.models.size) // embed model filtered out
            assertEquals("qwen3-vl:2b", inspected.models[0].id)
            assertEquals(true, inspected.models[0].sees)
        } finally {
            server.shutdown()
        }
    }
}
