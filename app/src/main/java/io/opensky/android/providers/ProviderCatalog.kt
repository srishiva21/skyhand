package io.opensky.android.providers

/**
 * Complete provider & model catalog ported from opensky-main/app/ai.js and app/providers.js.
 * Supports automatic key-prefix recognition, cross-provider key guards, live/quiet pair switching,
 * and on-device local-only mode.
 */
enum class ProviderId(
    val id: String,
    val serviceName: String,
    val keySlot: String?,
    val isLive: Boolean,
    val defaultModel: String
) {
    GOOGLE_LIVE("gemini", "Google", "geminiSecret", true, "gemini-2.5-flash-native-audio-preview-12-2025"),
    GOOGLE("google", "Google", "geminiSecret", false, "gemini-2.5-flash"),
    OPENAI("openai", "OpenAI", "openaiSecret", false, "gpt-4.1-mini"),
    OPENAI_REALTIME("api", "OpenAI", "openaiSecret", true, "gpt-realtime"),
    OPENROUTER("openrouter", "OpenRouter", "routerSecret", false, "openai/gpt-4.1-mini"),
    OPENROUTER_LIVE("routerlive", "OpenRouter", "routerSecret", true, "google/gemini-2.5-flash-live"),
    VERCEL("vercel", "Vercel AI Gateway", "vercelSecret", false, "openai/gpt-4.1-mini"),
    DEEPSEEK("deepseek", "DeepSeek", "deepseekSecret", false, "deepseek-chat"),
    TRUSTEDROUTER("trustedrouter", "TrustedRouter", "trustedRouterSecret", false, "anthropic/claude-haiku-4.5"),
    CUSTOM("custom", "Your server", "customSecret", false, ""),
    LOCAL_ONLY("local_only", "This device only", null, false, "local-commands");

    companion object {
        fun fromId(id: String?): ProviderId =
            entries.firstOrNull { it.id == id } ?: LOCAL_ONLY
    }
}

data class ModelOption(
    val provider: ProviderId,
    val id: String,
    val displayName: String,
    val detail: String,
    val isLive: Boolean = provider.isLive
)

sealed class KeyRecognition {
    data class Matched(val service: String, val defaultProvider: ProviderId) : KeyRecognition()
    data class Ambiguous(val services: List<Pair<String, ProviderId>>) : KeyRecognition()
    data object Unknown : KeyRecognition()
    data object TooShort : KeyRecognition()
}

object ProviderCatalog {
    val models: List<ModelOption> = listOf(
        // Google
        ModelOption(ProviderId.GOOGLE_LIVE, "gemini-2.5-flash-native-audio-preview-12-2025", "Gemini 2.5 Live Native Audio", "Follows along live with full voice output. Voice and screen go to Google."),
        ModelOption(ProviderId.GOOGLE_LIVE, "gemini-4-live", "Gemini 4 Live", "Next-gen Gemini Live audio & vision stream."),
        ModelOption(ProviderId.GOOGLE_LIVE, "gemini-3.8-live", "Gemini 3.8 Live", "Earlier Gemini Live model."),
        ModelOption(ProviderId.GOOGLE, "gemini-2.5-flash", "Gemini 2.5 Flash", "Fast vision + tools. Your voice stays on this device."),
        ModelOption(ProviderId.GOOGLE, "gemini-4-neon", "Gemini 4 Neon", "Quick Google model. Voice stays on this device."),

        // OpenAI
        ModelOption(ProviderId.OPENAI, "gpt-4.1-mini", "GPT-4.1 Mini", "Fast vision & tool calling via Responses API (store=false)."),
        ModelOption(ProviderId.OPENAI, "gpt-6.1-terra", "GPT-6.1 Terra", "Sees your screen well and answers quickly."),
        ModelOption(ProviderId.OPENAI, "gpt-6.2-sol", "GPT-6.2 Sol", "Better at longer tasks. Costs more."),
        ModelOption(ProviderId.OPENAI_REALTIME, "gpt-realtime", "GPT Realtime", "OpenAI Realtime WebSocket with server VAD."),
        ModelOption(ProviderId.OPENAI_REALTIME, "gpt-realtime-2.1", "GPT Realtime 2.1", "Hears you directly, so your voice goes to OpenAI."),

        // OpenRouter
        ModelOption(ProviderId.OPENROUTER, "openai/gpt-4.1-mini", "GPT-4.1 Mini (OpenRouter)", "Fast vision via OpenRouter."),
        ModelOption(ProviderId.OPENROUTER, "google/gemini-2.5-flash", "Gemini 2.5 Flash (OpenRouter)", "Google's quick model via OpenRouter."),
        ModelOption(ProviderId.OPENROUTER, "anthropic/claude-haiku-4.5", "Claude Haiku 4.5 (OpenRouter)", "Anthropic's small, quick model."),
        ModelOption(ProviderId.OPENROUTER_LIVE, "google/gemini-3.8-live", "Gemini 3.8 Live (OpenRouter)", "Live voice + screen via OpenRouter."),

        // Vercel AI Gateway
        ModelOption(ProviderId.VERCEL, "openai/gpt-4.1-mini", "GPT-4.1 Mini (Vercel)", "Via Vercel AI Gateway."),
        ModelOption(ProviderId.VERCEL, "google/gemini-2.5-flash", "Gemini 2.5 Flash (Vercel)", "Via Vercel AI Gateway."),

        // DeepSeek
        ModelOption(ProviderId.DEEPSEEK, "deepseek-chat", "DeepSeek Chat", "Fast low-cost model (thinking disabled for tool speed)."),
        ModelOption(ProviderId.DEEPSEEK, "deepseek-flash", "DeepSeek Flash", "Fast DeepSeek vision model."),

        // TrustedRouter
        ModelOption(ProviderId.TRUSTEDROUTER, "anthropic/claude-haiku-4.5", "Claude Haiku 4.5 (TrustedRouter)", "Via TrustedRouter."),

        // Local-only
        ModelOption(ProviderId.LOCAL_ONLY, "local-commands", "Built-in Local Commands + RAG", "100% offline. No account or API key needed.")
    )

    private val GOOGLE_KEY = Regex("^(?:AIza|AQ\\.)")
    private val OPENAI_KEY = Regex("^sk-(?:proj|svcacct|admin)-")
    private val OPENROUTER_KEY = Regex("^sk-or-")
    private val VERCEL_KEY = Regex("^vck[_-]")
    private val TRUSTEDROUTER_KEY = Regex("^sk-tr-v1-")
    private val VALID_MODEL_ID = Regex("^[~a-zA-Z0-9._:/-]{1,160}$")
    private val VALID_CUSTOM_MODEL = Regex("^[^\\p{Cc}]{1,256}$")
    private val INVISIBLE_CHARS = Regex("[\\u200B-\\u200D\\uFEFF]")

    fun sanitizeKeyInput(raw: String): String = raw.replace(INVISIBLE_CHARS, "").trim()

    fun recognizeApiKey(raw: String): KeyRecognition {
        val key = sanitizeKeyInput(raw)
        if (key.length <= 8) return KeyRecognition.TooShort
        return when {
            GOOGLE_KEY.containsMatchIn(key) -> KeyRecognition.Matched("Google", ProviderId.GOOGLE)
            OPENROUTER_KEY.containsMatchIn(key) -> KeyRecognition.Matched("OpenRouter", ProviderId.OPENROUTER)
            TRUSTEDROUTER_KEY.containsMatchIn(key) -> KeyRecognition.Matched("TrustedRouter", ProviderId.TRUSTEDROUTER)
            VERCEL_KEY.containsMatchIn(key) -> KeyRecognition.Matched("Vercel AI Gateway", ProviderId.VERCEL)
            OPENAI_KEY.containsMatchIn(key) -> KeyRecognition.Matched("OpenAI", ProviderId.OPENAI)
            key.startsWith("sk-") -> KeyRecognition.Ambiguous(
                listOf("OpenAI" to ProviderId.OPENAI, "DeepSeek" to ProviderId.DEEPSEEK)
            )
            else -> KeyRecognition.Unknown
        }
    }

    /**
     * AI-3: Reject obvious cross-provider API keys before saving or sending to the wrong company.
     */
    fun validateKeyForProvider(provider: ProviderId, rawKey: String) {
        val key = sanitizeKeyInput(rawKey)
        if (key.isEmpty()) {
            if (provider != ProviderId.CUSTOM && provider != ProviderId.LOCAL_ONLY) {
                throw IllegalArgumentException("Enter your ${provider.serviceName} API key.")
            }
            return
        }
        if (key.any { it == '\n' || it == '\r' }) {
            throw IllegalArgumentException("API key cannot contain line breaks.")
        }
        if (provider != ProviderId.TRUSTEDROUTER && provider != ProviderId.CUSTOM && TRUSTEDROUTER_KEY.containsMatchIn(key)) {
            throw IllegalArgumentException("Choose TrustedRouter for this key.")
        }
        if (provider != ProviderId.VERCEL && provider != ProviderId.CUSTOM && VERCEL_KEY.containsMatchIn(key)) {
            throw IllegalArgumentException("Choose Vercel AI Gateway for this key.")
        }
        if (provider == ProviderId.VERCEL && Regex("^(?:sk-|AIza|AQ\\.|vcp_)").containsMatchIn(key)) {
            throw IllegalArgumentException("Use a Vercel AI Gateway API key.")
        }
        if (provider in setOf(ProviderId.OPENAI, ProviderId.OPENAI_REALTIME, ProviderId.DEEPSEEK, ProviderId.TRUSTEDROUTER) &&
            OPENROUTER_KEY.containsMatchIn(key)
        ) {
            throw IllegalArgumentException("Choose OpenRouter for this key.")
        }
        if (provider in setOf(ProviderId.DEEPSEEK, ProviderId.TRUSTEDROUTER) && OPENAI_KEY.containsMatchIn(key)) {
            throw IllegalArgumentException("Choose OpenAI for this key.")
        }
        if (provider.keySlot == "routerSecret" && !OPENROUTER_KEY.containsMatchIn(key)) {
            throw IllegalArgumentException("Use an OpenRouter key beginning with sk-or-.")
        }
        if (provider in setOf(ProviderId.GOOGLE_LIVE, ProviderId.GOOGLE) && key.startsWith("sk-")) {
            throw IllegalArgumentException("Use a Gemini API key from Google AI Studio.")
        }
        if (provider in setOf(ProviderId.OPENAI, ProviderId.OPENAI_REALTIME, ProviderId.DEEPSEEK, ProviderId.TRUSTEDROUTER) &&
            GOOGLE_KEY.containsMatchIn(key)
        ) {
            throw IllegalArgumentException("Choose Google for this key.")
        }
    }

    fun isValidModelId(provider: ProviderId, model: String): Boolean {
        val trimmed = model.trim()
        if (trimmed.isEmpty()) return false
        return if (provider == ProviderId.CUSTOM) {
            VALID_CUSTOM_MODEL.matches(trimmed)
        } else {
            VALID_MODEL_ID.matches(trimmed)
        }
    }

    fun livePair(provider: ProviderId): Pair<ProviderId, ProviderId>? = when (provider) {
        ProviderId.GOOGLE_LIVE, ProviderId.GOOGLE -> ProviderId.GOOGLE_LIVE to ProviderId.GOOGLE
        ProviderId.OPENAI_REALTIME, ProviderId.OPENAI -> ProviderId.OPENAI_REALTIME to ProviderId.OPENAI
        ProviderId.OPENROUTER_LIVE, ProviderId.OPENROUTER -> ProviderId.OPENROUTER_LIVE to ProviderId.OPENROUTER
        else -> null
    }

    fun modelsFor(provider: ProviderId): List<ModelOption> = models.filter { it.provider == provider }

    fun displayNameForModel(id: String): String =
        models.firstOrNull { it.id == id }?.displayName ?: id
}
