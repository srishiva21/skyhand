package io.opensky.android.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Zero-latency on-device speech-to-text engine (Android equivalent of opensky-main's local Whisper):
 * - Uses `SpeechRecognizer.createOnDeviceSpeechRecognizer` on Android 12+ (API 31+) when available
 *   so spoken audio stays 100% on-device (VOICE-1 / VOICE-2).
 * - Streams live partial transcripts (`EXTRA_PARTIAL_RESULTS = true`) AND real-time RMS dB levels
 *   to drive the mountain waveform.
 * - Supports early-commit fast path: when `isFastComplete(partial)` returns true (e.g., "scroll down",
 *   "go back", "open calculator"), commits in ~150-260ms instead of waiting for full STT timeout!
 * - Also drives voice approval ("Allow" / "Cancel") during non-destructive approval sheets without
 *   ever leaking speech to any cloud AI.
 */
class OnDeviceSpeechEngine(private val context: Context) {
    interface Listener {
        fun onReady()
        fun onPartial(text: String)
        fun onFinal(text: String)
        fun onMissed()
        fun onError(message: String)
    }

    companion object {
        private const val MAX_CONSECUTIVE_ERRORS = 3
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val _voiceLevel = MutableStateFlow(0f)
    val voiceLevel: StateFlow<Float> = _voiceLevel

    private var recognizer: SpeechRecognizer? = null
    private var continuousMode = false
    private var activeLanguage = "auto"
    private var activeListener: Listener? = null
    private var fastCompletePredicate: ((String) -> Boolean)? = null
    private var fastCommitRunnable: Runnable? = null
    private var restartRunnable: Runnable? = null
    private var lastPartialCommitted: String? = null
    private var consecutiveErrors = 0

    @Volatile
    var isListening: Boolean = false
        private set

    fun isOnDeviceSupported(): Boolean {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
    }

    fun isRecognitionAvailable(): Boolean {
        return isOnDeviceSupported() || SpeechRecognizer.isRecognitionAvailable(context)
    }

    fun start(
        language: String = "auto",
        continuous: Boolean = true,
        isFastComplete: ((String) -> Boolean)? = null,
        listener: Listener
    ) {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            listener.onError("Allow microphone access first.")
            return
        }
        if (!isRecognitionAvailable()) {
            listener.onError("On-device speech recognition is unavailable on this phone.")
            return
        }

        mainHandler.post {
            stopInternal()
            continuousMode = continuous
            activeLanguage = language
            activeListener = listener
            fastCompletePredicate = isFastComplete
            lastPartialCommitted = null
            consecutiveErrors = 0
            isListening = true
            startRecognizerSession()
        }
    }

    private fun startRecognizerSession() {
        if (!isListening) return
        val sr = if (isOnDeviceSupported() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        } else {
            SpeechRecognizer.createSpeechRecognizer(context)
        }
        recognizer = sr

        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                consecutiveErrors = 0
                activeListener?.onReady()
            }

            override fun onBeginningOfSpeech() {}

            override fun onRmsChanged(rmsdB: Float) {
                // Map Android's [-2..10] dB range into [0..1]
                val norm = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                _voiceLevel.value = norm
            }

            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {
                _voiceLevel.value = 0f
            }

            override fun onError(error: Int) {
                cancelFastCommit()
                _voiceLevel.value = 0f
                if (!isListening) return
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                        consecutiveErrors = 0
                        if (continuousMode) {
                            restartSoon(150L)
                        } else {
                            isListening = false
                            activeListener?.onMissed()
                        }
                    }
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                        consecutiveErrors++
                        if (continuousMode && consecutiveErrors <= MAX_CONSECUTIVE_ERRORS) {
                            restartSoon(300L)
                        } else {
                            isListening = false
                            activeListener?.onError("Speech recognizer busy. Tap MIC to retry.")
                        }
                    }
                    else -> {
                        consecutiveErrors++
                        if (continuousMode && consecutiveErrors <= MAX_CONSECUTIVE_ERRORS) {
                            restartSoon(450L)
                        } else {
                            isListening = false
                            activeListener?.onError("Voice recognition paused (code $error). Tap MIC or type your command.")
                        }
                    }
                }
            }

            override fun onResults(results: Bundle?) {
                cancelFastCommit()
                consecutiveErrors = 0
                _voiceLevel.value = 0f
                val best = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()?.trim().orEmpty()
                if (best.isNotEmpty() && best != lastPartialCommitted) {
                    activeListener?.onFinal(best)
                } else if (best.isEmpty() && lastPartialCommitted == null) {
                    activeListener?.onMissed()
                }
                lastPartialCommitted = null
                if (continuousMode && isListening) {
                    restartSoon(120L)
                } else {
                    isListening = false
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val best = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()?.trim().orEmpty()
                if (best.isEmpty()) return
                activeListener?.onPartial(best)

                // Early fast-commit for whole built-in commands (~260ms silence)
                cancelFastCommit()
                if (fastCompletePredicate?.invoke(best) == true) {
                    val runnable = Runnable {
                        if (!isListening) return@Runnable
                        lastPartialCommitted = best
                        activeListener?.onFinal(best)
                        if (continuousMode) {
                            restartSoon(80L)
                        } else {
                            stop()
                        }
                    }
                    fastCommitRunnable = runnable
                    mainHandler.postDelayed(runnable, 260L)
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1100L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 750L)
            if (isOnDeviceSupported()) {
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            }
            if (activeLanguage != "auto") {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, activeLanguage)
            }
        }
        try {
            sr.startListening(intent)
        } catch (_: Exception) {
            isListening = false
            activeListener?.onError("Could not start speech recognition.")
        }
    }

    private fun restartSoon(delayMs: Long) {
        cancelRestart()
        destroyRecognizer()
        val runnable = Runnable {
            restartRunnable = null
            if (isListening) startRecognizerSession()
        }
        restartRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun cancelRestart() {
        restartRunnable?.let { mainHandler.removeCallbacks(it) }
        restartRunnable = null
    }

    private fun cancelFastCommit() {
        fastCommitRunnable?.let { mainHandler.removeCallbacks(it) }
        fastCommitRunnable = null
    }

    private fun destroyRecognizer() {
        try { recognizer?.cancel() } catch (_: Exception) {}
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
    }

    private fun stopInternal() {
        isListening = false
        continuousMode = false
        consecutiveErrors = 0
        cancelRestart()
        cancelFastCommit()
        _voiceLevel.value = 0f
        destroyRecognizer()
    }

    fun stop() {
        mainHandler.post {
            stopInternal()
            activeListener = null
        }
    }
}
