package io.opensky.android.providers

import android.content.Context
import android.content.SharedPreferences
import io.opensky.android.commands.LanguagePhrases
import io.opensky.android.controls.ReviewMode
import org.json.JSONObject

/**
 * Persistent configuration store enforcing all opensky-main safety invariants (AI-5, AI-6, SETUP-3, VOICE-4):
 * - Switching AI provider automatically resets `shareControls = false`, downgrades `reviewMode = NEVER`
 *   back to `MATTERS`, and resets `autoListen = false`.
 * - Changing custom server root clears the previous custom server key and disables `shareControls`/`autoListen`.
 * - Preserves setup step so closing mid-onboarding resumes seamlessly.
 */
data class AppConfig(
    val provider: ProviderId = ProviderId.LOCAL_ONLY,
    val models: Map<String, String> = emptyMap(),
    val reviewMode: ReviewMode = ReviewMode.MATTERS,
    val shareControls: Boolean = false,
    val localVoiceOnDevice: Boolean = true,
    val autoListen: Boolean = false,
    val speakReplies: Boolean = true,
    val privacyShieldEnabled: Boolean = true,
    val language: String = "auto",
    val customBaseUrl: String = "",
    val customInstructions: String = "",
    val setupDone: Boolean = false,
    val setupStep: Int = 0,
    val completedTasksCount: Int = 0,
    val pillTipShown: Boolean = false
) {
    fun isNewUserGuardActive(): Boolean = completedTasksCount < 20
    fun activeModel(): String {
        val saved = models[provider.id]?.trim().orEmpty()
        return saved.ifEmpty { provider.defaultModel }
    }

    fun voiceGoesToCloud(): Boolean = provider.isLive

    fun whoHearsYou(): String = when {
        provider.isLive -> provider.serviceName
        else -> "Only this device"
    }
}

interface ConfigPersistence {
    fun loadRaw(): String?
    fun saveRaw(json: String)
}

class SharedPrefsConfigPersistence(private val prefs: SharedPreferences) : ConfigPersistence {
    override fun loadRaw(): String? = prefs.getString("config_json_v1", null)
    override fun saveRaw(json: String) {
        prefs.edit().putString("config_json_v1", json).apply()
    }
}

class ConfigStore(
    private val persistence: ConfigPersistence,
    private val vault: SecureKeyVault
) {
    companion object {
        private const val CONFIG_PREFS = "opensky_config_v1"
        private const val LEGACY_PREFS = "opensky_prefs"

        fun create(context: Context, vault: SecureKeyVault): ConfigStore {
            val prefs = context.applicationContext.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
            val store = ConfigStore(SharedPrefsConfigPersistence(prefs), vault)
            store.migrateLegacyIfNeeded(context)
            return store
        }
    }

    @Volatile
    private var cached: AppConfig = loadFromDisk()

    fun get(): AppConfig = cached

    private fun loadFromDisk(): AppConfig {
        val raw = persistence.loadRaw() ?: return AppConfig()
        return try {
            val obj = JSONObject(raw)
            val modelsObj = obj.optJSONObject("models")
            val modelsMap = mutableMapOf<String, String>()
            if (modelsObj != null) {
                val keys = modelsObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    modelsMap[k] = modelsObj.optStringSafe(k)
                }
            }
            AppConfig(
                provider = ProviderId.fromId(obj.optStringSafe("provider", ProviderId.LOCAL_ONLY.id)),
                models = modelsMap,
                reviewMode = ReviewMode.fromWire(obj.optStringSafe("reviewMode", ReviewMode.MATTERS.wire)),
                shareControls = obj.optBoolean("shareControls", false),
                localVoiceOnDevice = obj.optBoolean("localVoiceOnDevice", true),
                autoListen = obj.optBoolean("autoListen", false),
                speakReplies = obj.optBoolean("speakReplies", true),
                privacyShieldEnabled = obj.optBoolean("privacyShieldEnabled", true),
                language = LanguagePhrases.languageCode(obj.optStringSafe("language", "auto")),
                customBaseUrl = obj.optStringSafe("customBaseUrl"),
                customInstructions = obj.optStringSafe("customInstructions").take(3000),
                setupDone = obj.optBoolean("setupDone", false),
                setupStep = obj.optInt("setupStep", 0).coerceIn(0, 6),
                completedTasksCount = obj.optInt("completedTasksCount", 0).coerceAtLeast(0),
                pillTipShown = obj.optBoolean("pillTipShown", false)
            )
        } catch (_: Exception) {
            AppConfig()
        }
    }

    @Synchronized
    private fun saveToDisk(config: AppConfig) {
        val modelsObj = JSONObject()
        for ((k, v) in config.models) modelsObj.put(k, v)
        val obj = JSONObject()
            .put("provider", config.provider.id)
            .put("models", modelsObj)
            .put("reviewMode", config.reviewMode.wire)
            .put("shareControls", config.shareControls)
            .put("localVoiceOnDevice", config.localVoiceOnDevice)
            .put("autoListen", config.autoListen)
            .put("speakReplies", config.speakReplies)
            .put("privacyShieldEnabled", config.privacyShieldEnabled)
            .put("language", config.language)
            .put("customBaseUrl", config.customBaseUrl)
            .put("customInstructions", config.customInstructions.take(3000))
            .put("setupDone", config.setupDone)
            .put("setupStep", config.setupStep)
            .put("completedTasksCount", config.completedTasksCount)
            .put("pillTipShown", config.pillTipShown)
        persistence.saveRaw(obj.toString())
        cached = config
    }

    /**
     * Migrates v0.4.0 plaintext Gemini API key into hardware-encrypted SecureKeyVault and wipes plaintext.
     */
    private fun migrateLegacyIfNeeded(context: Context) {
        val legacy = context.applicationContext.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)
        val oldKey = legacy.getString("api_key", null)?.trim().orEmpty()
        if (oldKey.isEmpty()) return
        val oldModel = legacy.getString("model_id", null)?.trim().orEmpty()
            .removePrefix("models/")
        try {
            if (vault.isEncryptionAvailable()) {
                vault.saveKey(ProviderId.GOOGLE_LIVE, oldKey)
                val targetModel = if (oldModel.isNotEmpty() && oldModel != "gemini-live-1") {
                    oldModel
                } else {
                    ProviderId.GOOGLE_LIVE.defaultModel
                }
                switchProvider(
                    provider = ProviderId.GOOGLE_LIVE,
                    model = targetModel,
                    apiKey = null // already saved in vault
                )
                legacy.edit().remove("api_key").remove("model_id").apply()
            }
        } catch (_: Exception) {
            // Keep safe if migration fails
        }
    }

    /**
     * Enforces AI-3, AI-4, AI-6 on every provider switch.
     */
    @Synchronized
    fun switchProvider(
        provider: ProviderId,
        model: String,
        apiKey: String? = null,
        customBaseUrl: String? = null,
        removeKey: Boolean = false
    ): AppConfig {
        val current = cached
        val cleanModel = model.trim().ifEmpty { provider.defaultModel }
        if (provider != ProviderId.LOCAL_ONLY && !ProviderCatalog.isValidModelId(provider, cleanModel)) {
            throw IllegalArgumentException("Choose a valid model first.")
        }

        val normalizedRoot = if (provider == ProviderId.CUSTOM) {
            GatewayUrlValidator.normalizeBaseUrl(customBaseUrl ?: current.customBaseUrl)
        } else {
            current.customBaseUrl
        }

        val providerChanged = provider != current.provider ||
            (provider == ProviderId.CUSTOM && normalizedRoot != current.customBaseUrl)

        if (provider == ProviderId.CUSTOM && current.customBaseUrl.isNotEmpty() && normalizedRoot != current.customBaseUrl) {
            vault.deleteKey(ProviderId.CUSTOM)
        }

        if (removeKey) {
            vault.deleteKey(provider)
        } else if (!apiKey.isNullOrBlank()) {
            vault.saveKey(provider, apiKey, normalizedRoot)
        }

        if (provider.keySlot != null && provider != ProviderId.CUSTOM && !removeKey &&
            !vault.hasKey(provider, normalizedRoot)
        ) {
            throw IllegalArgumentException("Enter your ${provider.serviceName} API key.")
        }

        val updatedModels = current.models.toMutableMap()
        if (cleanModel.isNotEmpty()) updatedModels[provider.id] = cleanModel

        // AI-6: Switching AI resets shareControls, autoListen, and NEVER -> MATTERS
        val nextReview = if (providerChanged && current.reviewMode == ReviewMode.NEVER) {
            ReviewMode.MATTERS
        } else {
            current.reviewMode
        }
        val nextShareControls = if (providerChanged) false else current.shareControls
        val nextAutoListen = if (providerChanged || removeKey) false else current.autoListen

        val next = current.copy(
            provider = provider,
            models = updatedModels,
            reviewMode = nextReview,
            shareControls = nextShareControls,
            autoListen = nextAutoListen,
            customBaseUrl = normalizedRoot
        )
        saveToDisk(next)
        return next
    }

    @Synchronized
    fun updateSettings(transform: (AppConfig) -> AppConfig): AppConfig {
        val raw = transform(cached)
        val clean = raw.copy(
            language = LanguagePhrases.languageCode(raw.language),
            customInstructions = raw.customInstructions.take(3000)
        )
        saveToDisk(clean)
        return clean
    }
}
