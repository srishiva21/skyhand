package io.opensky.android.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.SystemClock
import android.util.Base64
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Race-free, ultra-low-latency full-duplex audio engine for Live voice sessions:
 * - Generation-guarded AudioRecord capture (fixes v0.4.0 mute/unmute race where an exiting
 *   capture coroutine could clobber `micRunning = false` on a freshly started capture!).
 * - Dedicated single-thread AudioTrack playback dispatcher so `flush()` and `release()`
 *   NEVER block OkHttp's reader thread or Android's Main UI thread!
 * - Zero-conflict `USAGE_ASSISTANT` audio (hardware media volume & background YouTube keep working).
 * - Exposes live normalized RMS amplitude (`voiceLevel: StateFlow<Float>`) for the animated
 *   night-sky mountain wave in the Dynamic Island.
 */
class AudioEngine(private val context: Context) {
    companion object {
        private const val OUTPUT_SAMPLE_RATE = 24000
        private const val AI_SPEAKING_ECHO_WINDOW_MS = 380L
        private const val BARGE_IN_PEAK_THRESHOLD = 8200
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val playerDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "OpenskyAudioOut").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    private val audioOutChannel = Channel<ByteArray>(capacity = Channel.UNLIMITED)
    private val micGeneration = AtomicLong(0L)
    private val micActiveFlag = AtomicBoolean(false)
    private val flushRequested = AtomicBoolean(false)

    private val _voiceLevel = MutableStateFlow(0f)
    val voiceLevel: StateFlow<Float> = _voiceLevel

    @Volatile
    private var closed = false
    @Volatile
    private var lastAiAudioMs: Long = 0L
    @Volatile
    private var micJob: Job? = null
    @Volatile
    private var activeRecorder: AudioRecord? = null
    @Volatile
    private var audioTrack: AudioTrack? = null

    init {
        startPlayerLoop()
    }

    val isMicRunning: Boolean
        get() = micActiveFlag.get()

    private fun startPlayerLoop() {
        scope.launch(playerDispatcher) {
            try {
                for (pcm in audioOutChannel) {
                    if (closed) break
                    if (flushRequested.getAndSet(false)) {
                        performFlushOnPlayerThread()
                        if (pcm.isEmpty()) continue
                    }
                    writePcmOnPlayerThread(pcm)
                }
            } finally {
                releaseTrackOnPlayerThread()
            }
        }
    }

    fun enqueueOutputPcm(pcmBytes: ByteArray) {
        if (closed || pcmBytes.isEmpty()) return
        audioOutChannel.trySend(pcmBytes)
    }

    /**
     * Non-blocking barge-in flush (never contends on audioOutLock from OkHttp or Main thread).
     */
    fun flushOutput() {
        lastAiAudioMs = 0L
        while (audioOutChannel.tryReceive().isSuccess) {
            // drain queued bursts
        }
        flushRequested.set(true)
        try {
            audioTrack?.pause()
        } catch (_: Exception) {
        }
        audioOutChannel.trySend(ByteArray(0))
    }

    private fun performFlushOnPlayerThread() {
        try {
            audioTrack?.pause()
            audioTrack?.flush()
            audioTrack?.play()
        } catch (_: Exception) {
        }
    }

    private fun writePcmOnPlayerThread(pcmBytes: ByteArray) {
        if (pcmBytes.isEmpty()) return
        lastAiAudioMs = SystemClock.elapsedRealtime()
        try {
            if (audioTrack == null) {
                val minBuf = AudioTrack.getMinBufferSize(
                    OUTPUT_SAMPLE_RATE,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(2048)
                audioTrack = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(OUTPUT_SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    .build()
                    .apply { play() }
            }
            audioTrack?.write(pcmBytes, 0, pcmBytes.size)
            lastAiAudioMs = SystemClock.elapsedRealtime()
        } catch (_: Exception) {
        }
    }

    private fun releaseTrackOnPlayerThread() {
        try { audioTrack?.stop() } catch (_: Exception) {}
        try { audioTrack?.release() } catch (_: Exception) {}
        audioTrack = null
    }

    fun startMic(
        sampleRate: Int = 16000,
        onChunkBase64: (String) -> Unit,
        onMicError: (String) -> Unit = {}
    ): Boolean {
        if (closed) return false
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            onMicError("Allow microphone access to use voice.")
            return false
        }

        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) {
            onMicError("Microphone unavailable.")
            return false
        }

        // Advance generation first so any older micJob exits cleanly without clobbering new state
        val gen = micGeneration.incrementAndGet()
        micActiveFlag.set(true)
        micJob?.cancel()
        try { activeRecorder?.stop() } catch (_: Exception) {}

        val chunkBytes = (sampleRate * 2) / 25 // 40ms mono PCM16
        micJob = scope.launch {
            val bufSize = maxOf(minBuf * 2, chunkBytes * 4)
            val buffer = ByteArray(chunkBytes)
            val damped = ByteArray(chunkBytes)
            var lastChunkMs = SystemClock.elapsedRealtime()

            while (isActive && !closed && micGeneration.get() == gen && micActiveFlag.get()) {
                var rec = createRecorder(MediaRecorder.AudioSource.VOICE_RECOGNITION, sampleRate, bufSize)
                if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
                    rec?.release()
                    rec = createRecorder(MediaRecorder.AudioSource.MIC, sampleRate, bufSize)
                }
                if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
                    rec?.release()
                    if (SystemClock.elapsedRealtime() - lastChunkMs > VoiceActivityDetector.DEAD_MIC_TIMEOUT_MS) {
                        onMicError("Microphone stopped responding.")
                        break
                    }
                    delay(250)
                    continue
                }
                activeRecorder = rec

                val aec = if (AcousticEchoCanceler.isAvailable()) {
                    try { AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true } } catch (_: Exception) { null }
                } else null
                val ns = if (NoiseSuppressor.isAvailable()) {
                    try { NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true } } catch (_: Exception) { null }
                } else null
                val agc = if (AutomaticGainControl.isAvailable()) {
                    try { AutomaticGainControl.create(rec.audioSessionId)?.apply { enabled = true } } catch (_: Exception) { null }
                } else null

                try {
                    rec.startRecording()
                    while (isActive && !closed && micGeneration.get() == gen && micActiveFlag.get()) {
                        val n = rec.read(buffer, 0, buffer.size)
                        if (n < 0) break
                        if (n == 0) {
                            if (SystemClock.elapsedRealtime() - lastChunkMs > VoiceActivityDetector.DEAD_MIC_TIMEOUT_MS) {
                                onMicError("Microphone delivered no audio for 5 seconds.")
                                break
                            }
                            continue
                        }
                        lastChunkMs = SystemClock.elapsedRealtime()
                        _voiceLevel.value = VoiceActivityDetector.normalizedLevel(buffer, n)

                        val aiSpeaking = (SystemClock.elapsedRealtime() - lastAiAudioMs) < AI_SPEAKING_ECHO_WINDOW_MS
                        val b64 = if (!aiSpeaking || VoiceActivityDetector.peakAbs(buffer, n) >= BARGE_IN_PEAK_THRESHOLD) {
                            Base64.encodeToString(buffer, 0, n, Base64.NO_WRAP)
                        } else {
                            VoiceActivityDetector.dampInPlace(buffer, n, damped, shiftBits = 3)
                            Base64.encodeToString(damped, 0, n, Base64.NO_WRAP)
                        }
                        onChunkBase64(b64)
                    }
                } catch (_: Exception) {
                } finally {
                    if (activeRecorder === rec) activeRecorder = null
                    try { rec.stop() } catch (_: Exception) {}
                    rec.release()
                    try { aec?.release() } catch (_: Exception) {}
                    try { ns?.release() } catch (_: Exception) {}
                    try { agc?.release() } catch (_: Exception) {}
                }

                if (isActive && !closed && micGeneration.get() == gen && micActiveFlag.get()) {
                    delay(180)
                }
            }

            if (micGeneration.get() == gen) {
                micActiveFlag.set(false)
                _voiceLevel.value = 0f
            }
        }
        return true
    }

    private fun createRecorder(source: Int, sampleRate: Int, bufSize: Int): AudioRecord? {
        return try {
            AudioRecord(
                source,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufSize
            )
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun stopMic() {
        micGeneration.incrementAndGet()
        micActiveFlag.set(false)
        _voiceLevel.value = 0f
        try { activeRecorder?.stop() } catch (_: Exception) {}
        micJob?.cancel()
        micJob = null
    }

    fun close() {
        closed = true
        stopMic()
        try { audioTrack?.stop() } catch (_: Exception) {}
        audioOutChannel.close()
        scope.cancel()
        playerDispatcher.close()
    }
}
