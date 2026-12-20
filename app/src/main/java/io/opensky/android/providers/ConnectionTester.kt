package io.opensky.android.providers

import io.opensky.android.core.DiagnosticsLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Exact port of opensky-main/app/connections.js:
 * - AI-2: Tests an API key before replacing a working connection using lightweight GET reads
 *   (no voice, screen, or user request sent; redirects disabled).
 * - Custom server inspection: fetches `/models` and tests up to 4 candidate vision models with
 *   a tiny 64x32 red-and-blue PNG (never the user's screen).
 */
class ConnectionRefusedException(message: String) : Exception(message)

data class InspectedModel(
    val id: String,
    val sees: Boolean?,
    val named: Boolean = false
)

data class ServerInspectionResult(
    val root: String,
    val openLanHttp: Boolean,
    val models: List<InspectedModel>
)

class ConnectionTester(
    private val client: OkHttpClient = SharedHttpPool.probeClient
) {
    companion object {
        // Red on the left, blue on the right (exact 64x32 test image from opensky-main/app/connections.js)
        const val TEST_PICTURE_DATA_URL =
            "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAEAAAAAgCAIAAAAt/+nTAAAAO0lEQVR42u3PMQ0AAAgDMKRMCv5VIAUNHHxNaqA1yav0vCoBAQEBAQEBAQEBAQEBAQEBAQEBAQEBgasFzfqAiJsnL68AAAAASUVORK5CYII="

        private val LIKELY_SIGHTED = Regex(
            "vl|vision|llava|gemma|pixtral|mini-?cpm|gpt-|claude|gemini|moondream|internvl|glm.*v|llama-?4|qwen3\\.5|omni",
            RegexOption.IGNORE_CASE
        )
        private val UNLIKELY_VISION = Regex(
            "embed|whisper|tts|rerank|moderation|dall-e|speech|guard",
            RegexOption.IGNORE_CASE
        )
        private val VALID_MODEL = Regex("^[^\\p{Cc}]{1,256}$")
        private val RED_BLUE = Regex("red\\b[\\s\\S]*\\bblue", RegexOption.IGNORE_CASE)
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        fun defaultHttpClient(): OkHttpClient = SharedHttpPool.probeClient
    }

    private fun checkUrlAndHeader(provider: ProviderId, model: String): Pair<String, String?> {
        val encModel = URLEncoder.encode(model, "UTF-8")
        return when (provider) {
            ProviderId.OPENAI, ProviderId.OPENAI_REALTIME ->
                "https://api.openai.com/v1/models/$encModel" to null
            ProviderId.GOOGLE_LIVE, ProviderId.GOOGLE ->
                "https://generativelanguage.googleapis.com/v1beta/models/$encModel" to "x-goog-api-key"
            ProviderId.OPENROUTER, ProviderId.OPENROUTER_LIVE ->
                "https://openrouter.ai/api/v1/key" to null
            ProviderId.VERCEL ->
                "https://ai-gateway.vercel.sh/v1/credits" to null
            ProviderId.DEEPSEEK ->
                "https://api.deepseek.com/models" to null
            ProviderId.TRUSTEDROUTER ->
                "https://api.trustedrouter.com/v1/chat/completions" to null
            else -> throw IllegalArgumentException("Provider does not require remote key check.")
        }
    }

    suspend fun checkKey(
        provider: ProviderId,
        model: String,
        key: String,
        overrideEndpoint: String? = null
    ) = withContext(Dispatchers.IO) {
        val cleanKey = ProviderCatalog.sanitizeKeyInput(key)
        ProviderCatalog.validateKeyForProvider(provider, cleanKey)
        val (defaultUrl, customHeader) = checkUrlAndHeader(provider, model)
        val url = overrideEndpoint ?: defaultUrl

        val builder = Request.Builder().url(url)
        if (customHeader != null) {
            builder.header(customHeader, cleanKey)
        } else {
            builder.header("Authorization", "Bearer $cleanKey")
        }

        if (provider == ProviderId.TRUSTEDROUTER) {
            val body = JSONObject()
                .put("model", model)
                .put("max_tokens", 1)
                .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "Hi")))
                .toString()
            builder.post(body.toRequestBody(JSON_MEDIA))
        } else {
            builder.get()
        }

        val response = try {
            client.newCall(builder.build()).execute()
        } catch (e: Exception) {
            val msg = "Couldn’t reach ${provider.serviceName}. Check your internet connection, then try again."
            DiagnosticsLog.record("CONNECT", "${provider.id} network error: ${e.javaClass.simpleName}")
            throw ConnectionRefusedException(msg)
        }

        response.use { res ->
            val code = res.code
            if (code in 200..299) return@use
            val rawErr = try {
                res.body?.let { SharedHttpPool.readBoundedUtf8(it, maxBytes = 64 * 1024) }
            } catch (_: Exception) { null }
            val detail = extractSafeErrorDetail(rawErr, cleanKey)
            val suffix = if (detail.isNotEmpty()) " ($detail)" else ""
            val modelHint = if (provider == ProviderId.GOOGLE_LIVE || provider == ProviderId.GOOGLE) {
                " Try Gemini 2.5 Flash or another model."
            } else {
                " Choose another model."
            }
            val message = when {
                code == 401 || code == 403 || (customHeader != null && code == 400) ->
                    "${provider.serviceName} rejected this key or permission [HTTP $code]$suffix."
                code == 400 ->
                    "${provider.serviceName} rejected the request [HTTP 400]$suffix."
                code == 404 ->
                    "This key can’t use model “$model” [HTTP 404]$suffix.$modelHint"
                code == 402 || code == 429 ->
                    "${provider.serviceName} accepted the key, but your account hit credit/rate limits [HTTP $code]$suffix."
                code >= 500 ->
                    "${provider.serviceName} isn’t answering right now [HTTP $code]. Try again soon."
                else ->
                    "${provider.serviceName} returned HTTP $code$suffix. Check key access or try another model."
            }
            DiagnosticsLog.record("CONNECT", "${provider.id} HTTP $code for $model$suffix")
            throw ConnectionRefusedException(message)
        }
    }

    private fun extractSafeErrorDetail(rawBody: String?, secretKey: String): String {
        if (rawBody.isNullOrBlank()) return ""
        val extracted = try {
            val root = JSONObject(rawBody)
            when (val err = root.optNonNull("error")) {
                is JSONObject -> err.optStringSafe("message").ifBlank { err.optStringSafe("status") }
                is String -> err
                else -> root.optStringSafe("message")
            }
        } catch (_: Exception) {
            ""
        }.replace(Regex("[\\r\\n\\t]+"), " ").trim()
        if (extracted.isEmpty()) return ""
        var safe = extracted
        if (secretKey.length >= 6) safe = safe.replace(secretKey, "[REDACTED]")
        safe = safe.replace(Regex("(AIza|AQ\\.|sk-|vck[_-])[A-Za-z0-9._-]+"), "[REDACTED]")
        return safe.take(160)
    }

    suspend fun inspectServer(
        address: String,
        key: String = "",
        explicitModelName: String = ""
    ): ServerInspectionResult = withContext(Dispatchers.IO) {
        val root = GatewayUrlValidator.normalizeBaseUrl(address)
        val openLan = GatewayUrlValidator.isOpenLanHttp(root)
        val cleanKey = ProviderCatalog.sanitizeKeyInput(key)

        if (explicitModelName.isNotBlank()) {
            val id = explicitModelName.trim()
            if (!VALID_MODEL.matches(id)) {
                throw ConnectionRefusedException("That model name can’t be used.")
            }
            val passed = try {
                probeVisionModel(root, id, cleanKey)
            } catch (e: ConnectionRefusedException) {
                throw e
            } catch (_: Exception) {
                throw ConnectionRefusedException("Couldn’t test model “$id” on this server. Check the URL and model name.")
            }
            return@withContext ServerInspectionResult(
                root = root,
                openLanHttp = openLan,
                models = listOf(InspectedModel(id = id, sees = if (passed) true else null, named = true))
            )
        }

        val modelsPath = GatewayUrlValidator.chatCompletionsPath(root).replace("/chat/completions", "/models")
        val listJson = try {
            serverRequest(root, modelsPath, cleanKey, null, 8_000L, allowMissingModels = true)
        } catch (e: ConnectionRefusedException) {
            throw e
        } catch (_: Exception) {
            throw ConnectionRefusedException("No answer from this address.")
        }

        val dataArr = listJson.optJSONArray("data")
        val ids = LinkedHashSet<String>()
        if (dataArr != null) {
            for (i in 0 until dataArr.length()) {
                val id = dataArr.optJSONObject(i)?.optStringSafe("id")?.trim().orEmpty()
                if (id.isNotEmpty() && VALID_MODEL.matches(id) && !UNLIKELY_VISION.containsMatchIn(id)) {
                    ids.add(id)
                }
            }
        }
        if (ids.isEmpty()) {
            throw ConnectionRefusedException("This server didn’t list any models. Load one, or type its name.")
        }

        val sortedIds = ids.sortedByDescending { if (LIKELY_SIGHTED.containsMatchIn(it)) 1 else 0 }
        val results = mutableListOf<InspectedModel>()
        for (id in sortedIds.take(4)) {
            val sees = try {
                probeVisionModel(root, id, cleanKey)
            } catch (e: ConnectionRefusedException) {
                throw e
            } catch (_: Exception) {
                false
            }
            results.add(InspectedModel(id = id, sees = sees))
        }
        for (id in sortedIds.drop(4).take(196)) {
            results.add(InspectedModel(id = id, sees = null))
        }

        results.sortWith(
            compareByDescending<InspectedModel> {
                when (it.sees) {
                    true -> 2
                    null -> 1
                    false -> 0
                }
            }.thenBy { it.id }
        )
        ServerInspectionResult(root = root, openLanHttp = openLan, models = results)
    }

    private fun serverRequest(
        root: String,
        path: String,
        key: String,
        body: JSONObject?,
        timeoutMs: Long,
        allowMissingModels: Boolean = false
    ): JSONObject {
        val callClient = client.newBuilder()
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs + 10_000L, TimeUnit.MILLISECONDS)
            .build()
        val req = Request.Builder().url(root + path).apply {
            if (key.isNotEmpty()) header("Authorization", "Bearer $key")
            if (body != null) {
                post(body.toString().toRequestBody(JSON_MEDIA))
            } else {
                get()
            }
        }.build()

        val res = callClient.newCall(req).execute()
        res.use { r ->
            if (r.code == 401 || r.code == 403) {
                throw ConnectionRefusedException("This server needs a key, or didn’t accept the one you entered.")
            }
            if (allowMissingModels && r.code in setOf(404, 405, 501)) {
                return JSONObject()
            }
            if (!r.isSuccessful) {
                throw HttpStatusException(r.code)
            }
            val respBody = r.body ?: throw IllegalStateException("Empty response")
            val raw = SharedHttpPool.readBoundedUtf8(respBody, maxBytes = 2 * 1024 * 1024)
            return try {
                JSONObject(raw)
            } catch (_: Exception) {
                throw IllegalStateException("Invalid server JSON")
            }
        }
    }

    private class HttpStatusException(val code: Int) : IllegalStateException("HTTP $code")

    private fun probeVisionModel(root: String, model: String, key: String): Boolean {
        val chatPath = GatewayUrlValidator.chatCompletionsPath(root)
        fun makePayload(maxTokens: Int?): JSONObject {
            val userContent = JSONArray()
                .put(
                    JSONObject()
                        .put("type", "text")
                        .put("text", "This picture has two colors side by side. Name the color on the left, then the color on the right. Answer with two words.")
                )
                .put(
                    JSONObject()
                        .put("type", "image_url")
                        .put("image_url", JSONObject().put("url", TEST_PICTURE_DATA_URL))
                )
            return JSONObject()
                .put("model", model)
                .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", userContent)))
                .apply { if (maxTokens != null) put("max_tokens", maxTokens) }
        }

        var reply = try {
            serverRequest(root, chatPath, key, makePayload(300), 60_000L)
        } catch (e: HttpStatusException) {
            if (e.code == 400) serverRequest(root, chatPath, key, makePayload(null), 60_000L)
            else throw e
        }
        val finish = reply.optJSONArray("choices")?.optJSONObject(0)?.optStringOrNull("finish_reason")
        if (finish == "length") {
            reply = serverRequest(root, chatPath, key, makePayload(4000), 60_000L)
        }
        val msg = SseStreamParser.parseWholeMessage(reply)
        if (msg.toolCalls.isNotEmpty()) return false
        return RED_BLUE.containsMatchIn(msg.content.orEmpty())
    }
}
