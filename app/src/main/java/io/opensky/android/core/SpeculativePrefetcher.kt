package io.opensky.android.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.zip.CRC32

/**
 * Phase 1 Zero-Latency Speculative Screen & UI Prefetcher (inspired by opensky-main/app/realtime.js).
 * - Begins capturing the latest JPEG + sanitized ControlMap hints the moment speech onset starts,
 *   so observations are already hot in memory (<1ms) the millisecond the user finishes speaking.
 * - Enforces strict freshness TTL (default 650ms) so stale frames are never sent.
 * - Tracks CRC32 hash of the last uploaded frame to skip redundant identical frame uploads.
 */
class SpeculativePrefetcher(
    private val maxAgeMs: Long = 650L,
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) {
    data class PrefetchedObservation(
        val jpegBase64: String?,
        val hints: String,
        val crc32: Long,
        val capturedAtMs: Long
    )

    @Volatile
    private var latest: PrefetchedObservation? = null

    @Volatile
    private var lastUploadedCrc: Long = 0L

    @Volatile
    private var prefetchJob: Job? = null

    fun computeCrc32(data: String?): Long {
        if (data.isNullOrEmpty()) return 0L
        val crc = CRC32()
        crc.update(data.toByteArray(Charsets.US_ASCII))
        return crc.value
    }

    fun triggerPrefetch(
        scope: CoroutineScope,
        captureJpeg: suspend () -> String?,
        captureHints: suspend () -> String
    ) {
        prefetchJob?.cancel()
        prefetchJob = scope.launch {
            val jpeg = captureJpeg()
            val hints = captureHints()
            val ts = nowMs()
            latest = PrefetchedObservation(
                jpegBase64 = jpeg,
                hints = hints,
                crc32 = computeCrc32(jpeg),
                capturedAtMs = ts
            )
        }
    }

    /**
     * Returns a hot prefetched observation if fresh (< maxAgeMs) and consumes it once.
     */
    fun takeFreshIfAvailable(): PrefetchedObservation? {
        val snap = latest ?: return null
        latest = null
        return if (nowMs() - snap.capturedAtMs <= maxAgeMs) snap else null
    }

    /**
     * Returns true if this frame differs from the last uploaded frame (or has no hash).
     */
    fun shouldUploadFrame(jpegBase64: String?): Boolean {
        if (jpegBase64.isNullOrEmpty()) return false
        val hash = computeCrc32(jpegBase64)
        if (hash != 0L && hash == lastUploadedCrc) return false
        lastUploadedCrc = hash
        return true
    }

    fun resetUploadDedupe() {
        lastUploadedCrc = 0L
    }

    fun clear() {
        prefetchJob?.cancel()
        prefetchJob = null
        latest = null
    }
}
