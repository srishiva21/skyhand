package io.opensky.android.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.zip.CRC32

/**
 * Zero-Latency Speculative Screen & UI Prefetcher:
 * - Captures the latest JPEG + sanitized ControlMap hints while speech is in progress,
 *   periodically refreshing every 350ms so long sentences stay hot (<1ms at commit).
 * - Awaits an in-flight prefetch briefly on commit instead of firing a duplicate capture.
 */
class SpeculativePrefetcher(
    private val maxAgeMs: Long = 1200L,
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) {
    data class PrefetchedObservation(
        val jpegBase64: String?,
        val hints: String,
        val crc32: Long,
        val capturedAtMs: Long
    )

    @Volatile private var latest: PrefetchedObservation? = null
    @Volatile private var lastUploadedCrc: Long = 0L
    @Volatile private var lastTriggeredMs: Long = 0L
    @Volatile private var prefetchJob: Job? = null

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
        lastTriggeredMs = nowMs()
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
     * Triggers a fresh prefetch only if none is running and at least [minIntervalMs] elapsed.
     */
    fun triggerRefreshIfStale(
        scope: CoroutineScope,
        minIntervalMs: Long = 350L,
        captureJpeg: suspend () -> String?,
        captureHints: suspend () -> String
    ) {
        val job = prefetchJob
        if (job != null && job.isActive) return
        if (nowMs() - lastTriggeredMs < minIntervalMs) return
        triggerPrefetch(scope, captureJpeg, captureHints)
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
     * Awaits an in-flight prefetch briefly before consuming so final turns reuse it cleanly.
     */
    suspend fun awaitOrTakeFresh(maxWaitMs: Long = 140L): PrefetchedObservation? {
        val job = prefetchJob
        if (job != null && job.isActive) {
            withTimeoutOrNull(maxWaitMs) { job.join() }
        }
        return takeFreshIfAvailable()
    }

    fun shouldUploadFrame(jpegBase64: String?): Boolean {
        if (jpegBase64.isNullOrEmpty()) return false
        val hash = computeCrc32(jpegBase64)
        if (hash != 0L && hash == lastUploadedCrc) return false
        lastUploadedCrc = hash
        return true
    }

    fun resetUploadDedupe() { lastUploadedCrc = 0L }

    fun clear() {
        prefetchJob?.cancel()
        prefetchJob = null
        latest = null
        lastTriggeredMs = 0L
    }
}
