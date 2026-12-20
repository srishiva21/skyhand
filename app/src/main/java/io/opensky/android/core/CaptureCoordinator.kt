package io.opensky.android.core

import io.opensky.android.controls.PrivacyShield
import io.opensky.android.controls.ScreenThumb
import io.opensky.android.providers.ConfigStore
import kotlinx.coroutines.delay
import java.util.Base64

/**
 * Coordinates Privacy Shield enforcement (with fast TTL cache for 50Hz audio loops),
 * speculative screen prefetching, and SEE-6 overlay hiding around captures, clipboard crops,
 * and silent video recordings.
 */
class CaptureCoordinator(
    private val configStore: ConfigStore,
    private val uiController: UiController,
    private val screenSource: ScreenSource,
    private val systemLauncher: SystemLauncher,
    val prefetcher: SpeculativePrefetcher = SpeculativePrefetcher(),
    private val overlayBridgeProvider: () -> OverlayBridge?
) {
    private companion object {
        const val SHIELD_CACHE_TTL_MS = 350L
    }

    @Volatile private var cachedVerdict: PrivacyShield.ShieldVerdict? = null
    @Volatile private var cachedVerdictAtMs: Long = 0L

    fun invalidatePrivacyShieldCache() {
        cachedVerdict = null
        cachedVerdictAtMs = 0L
    }

    fun privacyShieldVerdict(useCache: Boolean = false): PrivacyShield.ShieldVerdict {
        val now = System.currentTimeMillis()
        if (useCache) {
            val prev = cachedVerdict
            if (prev != null && now - cachedVerdictAtMs < SHIELD_CACHE_TTL_MS) return prev
        }
        val cfg = configStore.get()
        val verdict = PrivacyShield.evaluate(
            packageName = uiController.currentPackageName(),
            isDeviceLocked = systemLauncher.isDeviceLocked(),
            shieldEnabled = cfg.privacyShieldEnabled
        )
        if (verdict.blocked) {
            screenSource.clearCachedFrames()
            prefetcher.clear()
        }
        cachedVerdict = verdict
        cachedVerdictAtMs = now
        return verdict
    }

    fun isPrivacyShieldBlocked(useCache: Boolean = false): Boolean =
        privacyShieldVerdict(useCache).blocked

    suspend fun captureJpegBase64(usePrefetch: Boolean = true, hideOverlay: Boolean = true): String? {
        if (isPrivacyShieldBlocked()) return null
        if (usePrefetch) {
            prefetcher.takeFreshIfAvailable()?.jpegBase64?.let { return it }
        }
        val bridge = if (hideOverlay) overlayBridgeProvider() else null
        bridge?.setOverlayVisibleForCapture(false)
        return try {
            if (bridge != null) delay(36)
            val bytes = screenSource.captureFreshJpeg(220L) ?: return null
            if (isPrivacyShieldBlocked()) return null
            Base64.getEncoder().encodeToString(bytes)
        } finally {
            bridge?.setOverlayVisibleForCapture(true)
        }
    }

    suspend fun refreshThumbAfterApproval(): ScreenThumb? {
        if (isPrivacyShieldBlocked()) return null
        screenSource.captureFreshJpeg(160L)
        return screenSource.latestThumb()
    }

    suspend fun copyRegion(nx: Int, ny: Int, nw: Int, nh: Int): String {
        val verdict = privacyShieldVerdict()
        if (verdict.blocked) return "Privacy Shield active (${verdict.reason}). Screenshot blocked."
        val bridge = overlayBridgeProvider()
        bridge?.setOverlayVisibleForCapture(false)
        return try {
            if (bridge != null) delay(36)
            screenSource.copyRegionToClipboard(nx, ny, nw, nh)
        } finally {
            bridge?.setOverlayVisibleForCapture(true)
        }
    }

    suspend fun recordClip(seconds: Int): String {
        val verdict = privacyShieldVerdict()
        if (verdict.blocked) return "Privacy Shield active (${verdict.reason}). Recording blocked."
        val bridge = overlayBridgeProvider()
        bridge?.setOverlayVisibleForCapture(false)
        return try {
            if (bridge != null) delay(36)
            screenSource.recordSilentClip(seconds)
        } finally {
            bridge?.setOverlayVisibleForCapture(true)
        }
    }
}
