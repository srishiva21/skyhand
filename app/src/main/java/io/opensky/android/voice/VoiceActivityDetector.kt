package io.opensky.android.voice

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Pure-Kotlin Voice Activity Detector & PCM/WAV utility ported from opensky-main/app/speech.js.
 * - Computes normalized RMS amplitude for live mountain-wave UI visualization.
 * - Detects speech onset (4 consecutive 20ms loud blocks), fast-command silence (260ms = 13 blocks),
 *   and thinking-sentence silence (1200ms = 60 blocks).
 * - Implements 5-second dead-microphone watchdog (VOICE-8).
 */
object VoiceActivityDetector {
    const val LOUD_RMS_THRESHOLD = 380.0
    const val ONSET_BLOCKS = 4
    const val FAST_SILENCE_BLOCKS = 13   // 260 ms for complete local commands
    const val THINKING_SILENCE_BLOCKS = 60 // 1.2 s for longer sentences
    const val DEAD_MIC_TIMEOUT_MS = 5_000L

    fun rms(pcm16Le: ByteArray, length: Int = pcm16Le.size): Double {
        val samples = length / 2
        if (samples <= 0) return 0.0
        var sumSq = 0.0
        var i = 0
        while (i + 1 < length) {
            val s = ((pcm16Le[i + 1].toInt() shl 8) or (pcm16Le[i].toInt() and 0xFF)).toShort().toDouble()
            sumSq += s * s
            i += 2
        }
        return sqrt(sumSq / samples)
    }

    fun isLoud(pcm16Le: ByteArray, length: Int = pcm16Le.size): Boolean =
        rms(pcm16Le, length) > LOUD_RMS_THRESHOLD

    fun normalizedLevel(pcm16Le: ByteArray, length: Int = pcm16Le.size): Float {
        val r = rms(pcm16Le, length)
        return (r / 6000.0).toFloat().coerceIn(0f, 1f)
    }

    fun peakAbs(pcm16Le: ByteArray, length: Int = pcm16Le.size): Int {
        var maxPeak = 0
        var i = 0
        while (i + 1 < length) {
            val s = ((pcm16Le[i + 1].toInt() shl 8) or (pcm16Le[i].toInt() and 0xFF)).toShort().toInt()
            val a = abs(s)
            if (a > maxPeak) maxPeak = a
            i += 2
        }
        return maxPeak
    }

    fun dampInPlace(raw: ByteArray, length: Int, out: ByteArray, shiftBits: Int = 3) {
        var i = 0
        while (i + 1 < length) {
            val s = ((raw[i + 1].toInt() shl 8) or (raw[i].toInt() and 0xFF)).toShort().toInt()
            val damped = s shr shiftBits
            out[i] = (damped and 0xFF).toByte()
            out[i + 1] = ((damped shr 8) and 0xFF).toByte()
            i += 2
        }
    }

    fun encodeWav(pcm16Le: ByteArray, sampleRate: Int = 16000): ByteArray {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(pcm16Le.size + 36)
        header.put("WAVEfmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16) // PCM chunk size
        header.putShort(1) // PCM format
        header.putShort(1) // mono
        header.putInt(sampleRate)
        header.putInt(sampleRate * 2) // byte rate
        header.putShort(2) // block align
        header.putShort(16) // bits per sample
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(pcm16Le.size)
        val out = ByteArray(44 + pcm16Le.size)
        System.arraycopy(header.array(), 0, out, 0, 44)
        System.arraycopy(pcm16Le, 0, out, 44, pcm16Le.size)
        return out
    }
}
