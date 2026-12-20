package io.opensky.android.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import io.opensky.android.commands.CommandParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicLong

/**
 * Low-latency on-device speech-to-text engine:
 * - Reuses a single SpeechRecognizer instance across continuous turns (eliminating 150-500ms binder
 *   teardown/recreation gaps) and recreates only on fatal/busy errors.
 * - Always sets EXTRA_PREFER_OFFLINE = true and uses createOnDeviceSpeechRecognizer on API 31+.
 * - Uses normalized fast-commit deduplication, empty-result partial fallback, silent backoff,
 *   and immediate utterance discard when voice approval consumes a word.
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
        private const val SILENT_IDLE_TIMEOUT_MS = 45_000L
        private val FATAL_CODES = setOf(
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS,
            12, // ERROR_LANGUAGE_NOT_SUPPORTED (API 31+)
            13  // ERROR_LANGUAGE_UNAVAILABLE (API 31+)
        )
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val _voiceLevel = MutableStateFlow(0f)
    val voiceLevel: StateFlow<Float> = _voiceLevel

    private val sessionGen = AtomicLong(0L)
    private var recognizer: SpeechRecognizer? = null
    private var continuousMode = false
    private var activeLanguage = "auto"
    private var activeListener: Listener? = null
    private var fastCompletePredicate: ((String) -> Boolean)? = null
    private var fastCommitRunnable: Runnable? = null
    private var restartRunnable: Runnable? = null
    private var lastPartialNormCommitted: String? = null
    private var latestPartialInUtterance: String = ""
    private var discardCurrentUtteranceFlag = false
    private var consecutiveErrors = 0
    private var consecutiveEmptyCycles = 0
    private var lastSpeechActivityMs = 0L

    @Volatile var isListening: Boolean = false
        private set

    fun isOnDeviceSupported(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    fun isRecognitionAvailable(): Boolean =
        isOnDeviceSupported() || SpeechRecognizer.isRecognitionAvailable(context)

    fun start(
        language: String = "auto",
        continuous: Boolean = true,
        isFastComplete: ((String) -> Boolean)? = null,
        listener: Listener
    ) {
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            listener.onError("Allow microphone access first.")
            return
        }
        if (!isRecognitionAvailable()) {
            listener.onError("Speech recognition is unavailable on this phone.")
            return
        }

        val gen = sessionGen.incrementAndGet()
        isListening = true
        mainHandler.post {
            if (sessionGen.get() != gen) return@post
            stopInternal(keepListeningFlag = true)
            continuousMode = continuous
            activeLanguage = language
            activeListener = listener
            fastCompletePredicate = isFastComplete
            lastPartialNormCommitted = null
            latestPartialInUtterance = ""
            discardCurrentUtteranceFlag = false
            consecutiveErrors = 0
            consecutiveEmptyCycles = 0
            lastSpeechActivityMs = SystemClock.elapsedRealtime()
            startRecognizerSession(gen, recreate = true)
        }
    }

    /**
     * Discards the active utterance (e.g. after ApprovalOverlay consumes "Allow"/"Cancel")
     * so the word cannot leak into onFinal() as a command.
     */
    fun discardCurrentUtterance() {
        mainHandler.post {
            discardCurrentUtteranceFlag = true
            latestPartialInUtterance = ""
            cancelFastCommit()
            try { recognizer?.cancel() } catch (_: Exception) {}
            if (continuousMode && isListening) {
                restartSoon(sessionGen.get(), 120L, recreate = false)
            }
        }
    }

    private fun buildListenIntent(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1050L)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        if (activeLanguage != "auto") putExtra(RecognizerIntent.EXTRA_LANGUAGE, activeLanguage)
    }

    private fun startRecognizerSession(gen: Long, recreate: Boolean) {
        if (!isListening || sessionGen.get() != gen) return
        if (recreate || recognizer == null) {
            destroyRecognizer()
            val sr = if (isOnDeviceSupported() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            } else {
                SpeechRecognizer.createSpeechRecognizer(context)
            }
            recognizer = sr
            sr.setRecognitionListener(createRecognitionListener(gen))
        }
        latestPartialInUtterance = ""
        discardCurrentUtteranceFlag = false
        try {
            recognizer?.startListening(buildListenIntent())
        } catch (_: Exception) {
            destroyRecognizer()
            isListening = false
            activeListener?.onError("Could not start speech recognition.")
        }
    }

    private fun createRecognitionListener(gen: Long): RecognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            if (sessionGen.get() != gen || !isListening) return
            activeListener?.onReady()
        }

        override fun onBeginningOfSpeech() {
            if (sessionGen.get() != gen) return
            lastSpeechActivityMs = SystemClock.elapsedRealtime()
            consecutiveEmptyCycles = 0
        }

        override fun onRmsChanged(rmsdB: Float) {
            if (sessionGen.get() != gen || !isListening) return
            _voiceLevel.value = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
        }

        override fun onBufferReceived(buffer: ByteArray?) {}

        override fun onEndOfSpeech() { _voiceLevel.value = 0f }

        override fun onError(error: Int) {
            if (sessionGen.get() != gen) return
            cancelFastCommit()
            _voiceLevel.value = 0f
            if (!isListening) return

            if (error in FATAL_CODES) {
                isListening = false
                destroyRecognizer()
                val msg = if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                    "Allow microphone access first."
                } else {
                    "Selected speech language is unavailable offline. Switch voice language to Auto."
                }
                activeListener?.onError(msg)
                return
            }

            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    consecutiveErrors = 0
                    consecutiveEmptyCycles++
                    if (continuousMode) {
                        val idleMs = SystemClock.elapsedRealtime() - lastSpeechActivityMs
                        if (idleMs >= SILENT_IDLE_TIMEOUT_MS) {
                            isListening = false
                            activeListener?.onError("Mic paused after silence. Tap MIC when ready.")
                        } else {
                            val backoff = when {
                                consecutiveEmptyCycles <= 2 -> 140L
                                consecutiveEmptyCycles <= 5 -> 300L
                                else -> 550L
                            }
                            restartSoon(gen, backoff, recreate = false)
                        }
                    } else {
                        isListening = false
                        activeListener?.onMissed()
                    }
                }
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                    consecutiveErrors++
                    if (continuousMode && consecutiveErrors <= MAX_CONSECUTIVE_ERRORS) {
                        restartSoon(gen, 320L, recreate = true)
                    } else {
                        isListening = false
                        destroyRecognizer()
                        activeListener?.onError("Speech recognizer busy. Tap MIC to retry.")
                    }
                }
                else -> {
                    consecutiveErrors++
                    if (continuousMode && consecutiveErrors <= MAX_CONSECUTIVE_ERRORS) {
                        restartSoon(gen, 450L, recreate = true)
                    } else {
                        isListening = false
                        destroyRecognizer()
                        activeListener?.onError("Voice recognition paused (code $error). Tap MIC or type your command.")
                    }
                }
            }
        }

        override fun onResults(results: Bundle?) {
            if (sessionGen.get() != gen) return
            cancelFastCommit()
            consecutiveErrors = 0
            consecutiveEmptyCycles = 0
            lastSpeechActivityMs = SystemClock.elapsedRealtime()
            _voiceLevel.value = 0f

            val rawBest = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()?.trim().orEmpty()
            val best = rawBest.ifEmpty { latestPartialInUtterance }
            latestPartialInUtterance = ""

            if (!discardCurrentUtteranceFlag) {
                val normBest = CommandParser.spoken(best)
                if (best.isNotEmpty() && (lastPartialNormCommitted == null || normBest != lastPartialNormCommitted)) {
                    activeListener?.onFinal(best)
                } else if (best.isEmpty() && lastPartialNormCommitted == null) {
                    activeListener?.onMissed()
                }
            }
            discardCurrentUtteranceFlag = false
            lastPartialNormCommitted = null

            if (continuousMode && isListening) {
                restartSoon(gen, 80L, recreate = false)
            } else {
                isListening = false
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (sessionGen.get() != gen || !isListening || discardCurrentUtteranceFlag) return
            val best = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()?.trim().orEmpty()
            if (best.isEmpty()) return
            latestPartialInUtterance = best
            lastSpeechActivityMs = SystemClock.elapsedRealtime()
            consecutiveEmptyCycles = 0
            activeListener?.onPartial(best)

            cancelFastCommit()
            if (fastCompletePredicate?.invoke(best) == true) {
                val runnable = Runnable {
                    if (sessionGen.get() != gen || !isListening || discardCurrentUtteranceFlag) return@Runnable
                    lastPartialNormCommitted = CommandParser.spoken(best)
                    latestPartialInUtterance = ""
                    activeListener?.onFinal(best)
                    if (continuousMode) restartSoon(gen, 80L, recreate = false)
                    else stop()
                }
                fastCommitRunnable = runnable
                mainHandler.postDelayed(runnable, 260L)
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun restartSoon(gen: Long, delayMs: Long, recreate: Boolean) {
        cancelRestart()
        if (recreate) destroyRecognizer()
        val runnable = Runnable {
            restartRunnable = null
            if (sessionGen.get() == gen && isListening) startRecognizerSession(gen, recreate = recreate)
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

    private fun stopInternal(keepListeningFlag: Boolean = false) {
        if (!keepListeningFlag) isListening = false
        continuousMode = false
        consecutiveErrors = 0
        consecutiveEmptyCycles = 0
        latestPartialInUtterance = ""
        lastPartialNormCommitted = null
        discardCurrentUtteranceFlag = false
        cancelRestart()
        cancelFastCommit()
        _voiceLevel.value = 0f
        destroyRecognizer()
    }

    fun stop() {
        sessionGen.incrementAndGet()
        isListening = false
        mainHandler.post {
            stopInternal(keepListeningFlag = false)
            activeListener = null
        }
    }
}
