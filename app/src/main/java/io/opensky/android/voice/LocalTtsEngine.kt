package io.opensky.android.voice

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * Lightweight, zero-dependency offline Text-to-Speech engine for non-Live AI providers
 * (OpenAI, Google Flash, DeepSeek, OpenRouter, Vercel, TrustedRouter, Ollama/Custom).
 * Uses Android's built-in TTS with USAGE_ASSISTANT audio so media playback isn't disrupted,
 * and stops instantaneously on user barge-in or Stop.
 */
class LocalTtsEngine(context: Context) {
    private val appContext = context.applicationContext

    @Volatile
    private var tts: TextToSpeech? = null
    @Volatile
    private var ready = false
    @Volatile
    private var closed = false

    fun warmUp() {
        if (closed || tts != null) return
        try {
            tts = TextToSpeech(appContext) { status ->
                ready = (status == TextToSpeech.SUCCESS)
                if (ready) {
                    tts?.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    tts?.setSpeechRate(1.08f)
                }
            }
        } catch (_: Exception) {
            ready = false
        }
    }

    fun speak(text: String, languageTag: String = "auto") {
        if (closed) return
        val clean = text.trim()
            .replace(Regex("[*_`#]+"), "")
            .take(260)
        if (clean.isEmpty()) return
        if (tts == null) warmUp()
        val engine = tts ?: return
        if (!ready) return
        try {
            if (languageTag != "auto" && languageTag.isNotBlank()) {
                val loc = Locale.forLanguageTag(languageTag)
                if (engine.isLanguageAvailable(loc) >= TextToSpeech.LANG_AVAILABLE) {
                    engine.language = loc
                }
            }
            engine.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "opensky_reply")
        } catch (_: Exception) {
        }
    }

    fun stop() {
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
    }

    fun close() {
        closed = true
        ready = false
        try { tts?.stop() } catch (_: Exception) {}
        try { tts?.shutdown() } catch (_: Exception) {}
        tts = null
    }
}
