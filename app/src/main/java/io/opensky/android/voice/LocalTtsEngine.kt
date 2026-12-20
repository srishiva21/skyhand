package io.opensky.android.voice

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Lightweight, zero-dependency offline Text-to-Speech engine for non-Live AI providers.
 * - Lazy-initializes on first speak() and queues the first utterance until ready.
 * - Tracks `isSpeaking` via UtteranceProgressListener so continuous STT doesn't self-interrupt.
 * - Caches applied locale and resets to device default on `"auto"`.
 */
class LocalTtsEngine(context: Context) {
    private val appContext = context.applicationContext

    @Volatile private var tts: TextToSpeech? = null
    @Volatile private var ready = false
    @Volatile private var closed = false
    @Volatile var isSpeaking: Boolean = false
        private set

    private var lastAppliedLang: String? = null
    @Volatile private var pendingUtterance: Pair<String, String>? = null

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
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) { isSpeaking = true }
                        override fun onDone(utteranceId: String?) { isSpeaking = false }
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) { isSpeaking = false }
                        override fun onError(utteranceId: String?, errorCode: Int) { isSpeaking = false }
                        override fun onStop(utteranceId: String?, interrupted: Boolean) { isSpeaking = false }
                    })
                    val queued = pendingUtterance
                    pendingUtterance = null
                    if (queued != null && !closed) speak(queued.first, queued.second)
                }
            }
        } catch (_: Exception) {
            ready = false
        }
    }

    private fun trimForSpeech(raw: String): String {
        val cleaned = raw.trim().replace(Regex("[*_`#]+"), "").replace(Regex("\\s+"), " ")
        if (cleaned.length <= 480) return cleaned
        val slice = cleaned.substring(0, 480)
        val sentenceCut = maxOf(slice.lastIndexOf(". "), slice.lastIndexOf("! "), slice.lastIndexOf("? "))
        if (sentenceCut >= 160) return slice.substring(0, sentenceCut + 1)
        val wordCut = slice.lastIndexOf(' ')
        return if (wordCut >= 160) slice.substring(0, wordCut) else slice
    }

    fun speak(text: String, languageTag: String = "auto") {
        if (closed) return
        val clean = trimForSpeech(text)
        if (clean.isEmpty()) return
        if (tts == null) warmUp()
        val engine = tts ?: return
        if (!ready) {
            pendingUtterance = clean to languageTag
            return
        }
        try {
            if (lastAppliedLang != languageTag) {
                val targetLocale = if (languageTag != "auto" && languageTag.isNotBlank()) {
                    Locale.forLanguageTag(languageTag)
                } else {
                    Locale.getDefault()
                }
                if (engine.isLanguageAvailable(targetLocale) >= TextToSpeech.LANG_AVAILABLE) {
                    engine.language = targetLocale
                }
                lastAppliedLang = languageTag
            }
            isSpeaking = true
            val res = engine.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "skyhand_reply")
            if (res != TextToSpeech.SUCCESS) isSpeaking = false
        } catch (_: Exception) {
            isSpeaking = false
        }
    }

    fun stop() {
        pendingUtterance = null
        isSpeaking = false
        try { tts?.stop() } catch (_: Exception) {}
    }

    fun close() {
        closed = true
        ready = false
        pendingUtterance = null
        isSpeaking = false
        try { tts?.stop() } catch (_: Exception) {}
        try { tts?.shutdown() } catch (_: Exception) {}
        tts = null
    }
}
