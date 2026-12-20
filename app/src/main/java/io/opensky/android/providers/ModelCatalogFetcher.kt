package io.opensky.android.providers

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * Live vision+tool model catalog fetcher ported from opensky-main's openrouter.js,
 * vercel.js, deepseek.js, and trustedrouter.js.
 * Public catalogs (OpenRouter, Vercel, TrustedRouter) send NO credentials; DeepSeek sends its Bearer key.
 */
data class CatalogModel(
    val id: String,
    val supportsAudio: Boolean = false
)

class ModelCatalogFetcher(
    private val client: OkHttpClient = SharedHttpPool.catalogClient
) {
    companion object {
        val BROWSABLE_PROVIDERS = setOf(
            ProviderId.OPENROUTER,
            ProviderId.OPENROUTER_LIVE,
            ProviderId.VERCEL,
            ProviderId.DEEPSEEK,
            ProviderId.TRUSTEDROUTER
        )

        private val BATCH_SUFFIX = Regex("(?:-|:|/)batch$")

        private fun jsonArrayContains(arr: JSONArray?, value: String): Boolean {
            if (arr == null) return false
            for (i in 0 until arr.length()) {
                if (arr.optStringSafe(i) == value) return true
            }
            return false
        }
    }

    suspend fun fetchModels(
        provider: ProviderId,
        apiKey: String = "",
        overrideUrl: String? = null
    ): List<CatalogModel> = withContext(Dispatchers.IO) {
        val cleanKey = ProviderCatalog.sanitizeKeyInput(apiKey)
        if (provider == ProviderId.DEEPSEEK && cleanKey.isBlank() && overrideUrl == null) {
            return@withContext emptyList()
        }
        val url = overrideUrl ?: when (provider) {
            ProviderId.OPENROUTER, ProviderId.OPENROUTER_LIVE -> "https://openrouter.ai/api/v1/models"
            ProviderId.VERCEL -> "https://ai-gateway.vercel.sh/v1/models"
            ProviderId.DEEPSEEK -> "https://api.deepseek.com/models"
            ProviderId.TRUSTEDROUTER -> "https://api.trustedrouter.com/v1/models"
            else -> return@withContext emptyList()
        }

        val req = Request.Builder().url(url).apply {
            if (provider == ProviderId.DEEPSEEK && cleanKey.isNotBlank()) {
                header("Authorization", "Bearer $cleanKey")
            }
            get()
        }.build()

        val bodyStr = client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) {
                throw IllegalStateException("${provider.serviceName} model list unavailable (HTTP ${res.code}).")
            }
            val body = res.body ?: throw IllegalStateException("Empty catalog response.")
            SharedHttpPool.readBoundedUtf8(body, maxBytes = 4 * 1024 * 1024)
        }

        val data = try {
            JSONObject(bodyStr).optJSONArray("data")
        } catch (_: Exception) {
            null
        } ?: throw IllegalStateException("${provider.serviceName} returned an unexpected model catalog.")

        when (provider) {
            ProviderId.OPENROUTER -> parseRouterCatalog(data, ProviderId.OPENROUTER, requireAudio = false)
            ProviderId.OPENROUTER_LIVE -> parseRouterCatalog(data, ProviderId.OPENROUTER_LIVE, requireAudio = true)
            ProviderId.TRUSTEDROUTER -> parseTrustedRouterCatalog(data)
            ProviderId.VERCEL -> parseVercelCatalog(data)
            ProviderId.DEEPSEEK -> parseDeepSeekCatalog(data)
            else -> emptyList()
        }
    }

    private fun parseRouterCatalog(data: JSONArray, provider: ProviderId, requireAudio: Boolean): List<CatalogModel> {
        val out = mutableListOf<CatalogModel>()
        val seen = HashSet<String>()
        for (i in 0 until data.length()) {
            val m = data.optJSONObject(i) ?: continue
            val id = m.optStringSafe("id").trim()
            if (!ProviderCatalog.isValidModelId(provider, id) || id.endsWith(":batch")) continue
            val arch = m.optJSONObject("architecture")
            val inputMods = arch?.optJSONArray("input_modalities")
            val params = m.optJSONArray("supported_parameters")
            if (!jsonArrayContains(inputMods, "image") || !jsonArrayContains(params, "tools")) continue
            val hasAudio = jsonArrayContains(inputMods, "audio")
            if (requireAudio && !hasAudio) continue
            if (seen.add(id)) {
                out.add(CatalogModel(id = id, supportsAudio = hasAudio))
            }
        }
        return out.sortedWith(compareByDescending<CatalogModel> { it.supportsAudio }.thenBy { it.id })
    }

    private fun parseTrustedRouterCatalog(data: JSONArray): List<CatalogModel> {
        val out = mutableListOf<CatalogModel>()
        val seen = HashSet<String>()
        for (i in 0 until data.length()) {
            val m = data.optJSONObject(i) ?: continue
            val id = m.optStringSafe("id").trim()
            if (!ProviderCatalog.isValidModelId(ProviderId.TRUSTEDROUTER, id) || id.endsWith(":batch")) continue
            val arch = m.optJSONObject("architecture")
            val inputMods = arch?.optJSONArray("input_modalities")
            val outputMods = arch?.optJSONArray("output_modalities")
            val params = m.optJSONArray("supported_parameters")
            if (!jsonArrayContains(inputMods, "image") ||
                !jsonArrayContains(outputMods, "text") ||
                !jsonArrayContains(params, "tools")
            ) continue
            if (seen.add(id)) out.add(CatalogModel(id = id))
        }
        return out.sortedBy { it.id }
    }

    private fun parseVercelCatalog(data: JSONArray): List<CatalogModel> {
        val out = mutableListOf<CatalogModel>()
        val seen = HashSet<String>()
        for (i in 0 until data.length()) {
            val m = data.optJSONObject(i) ?: continue
            val id = m.optStringSafe("id").trim()
            if (!ProviderCatalog.isValidModelId(ProviderId.VERCEL, id) || BATCH_SUFFIX.containsMatchIn(id)) continue
            if (m.optStringSafe("type") != "language") continue
            val mods = m.optJSONObject("modalities")
            if (!jsonArrayContains(mods?.optJSONArray("input"), "image")) continue
            if (!jsonArrayContains(mods?.optJSONArray("output"), "text")) continue
            val params = m.optJSONArray("supported_parameters")
            val hasTools = if (params != null) {
                jsonArrayContains(params, "tools")
            } else {
                jsonArrayContains(m.optJSONArray("tags"), "tool-use")
            }
            if (!hasTools) continue
            if (seen.add(id)) out.add(CatalogModel(id = id))
        }
        return out.sortedBy { it.id }
    }

    private fun parseDeepSeekCatalog(data: JSONArray): List<CatalogModel> {
        val out = mutableListOf<CatalogModel>()
        val seen = HashSet<String>()
        for (i in 0 until data.length()) {
            val m = data.optJSONObject(i) ?: continue
            val id = m.optStringSafe("id").trim()
            if (!ProviderCatalog.isValidModelId(ProviderId.DEEPSEEK, id)) continue
            val mods = m.optJSONArray("input_modalities")
            if (!jsonArrayContains(mods, "image")) continue
            if (seen.add(id)) out.add(CatalogModel(id = id))
        }
        return out.sortedBy { it.id }
    }
}
