package io.opensky.android.design

import java.util.Locale

/**
 * Multi-locale strings used by pure-Kotlin status & approval overlays (JVM unit-testable).
 */
object I18n {
    fun resolveLocale(tag: String?): String {
        val raw = tag?.trim().orEmpty()
        if (raw.isEmpty()) return resolveLocale(Locale.getDefault().toLanguageTag())
        val normalized = raw.replace('_', '-')
        val lower = normalized.lowercase(Locale.ROOT)
        if (lower.startsWith("zh")) {
            return when {
                lower.contains("-hans") -> "zh-Hans"
                lower.contains("-hant") -> "zh-Hant"
                lower.contains("-tw") || lower.contains("-hk") || lower.contains("-mo") -> "zh-Hant"
                else -> "zh-Hans"
            }
        }
        val base = when (val prefix = lower.substringBefore('-')) {
            "in" -> "id" // Android legacy ISO code for Indonesian
            else -> prefix
        }
        return if (I18N_TRANSLATIONS.containsKey(base)) base else "en"
    }

    fun tr(
        key: String,
        vars: Map<String, String> = emptyMap(),
        localeTag: String? = null
    ): String {
        val lang = resolveLocale(localeTag)
        var text = I18N_TRANSLATIONS[lang]?.get(key)
            ?: I18N_TRANSLATIONS["en"]?.get(key)
            ?: key
        for ((k, v) in vars) {
            text = text.replace("{$k}", v)
        }
        return text
    }
}
