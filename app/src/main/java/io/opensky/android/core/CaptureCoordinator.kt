package io.opensky.android.core

import io.opensky.android.controls.PrivacyShield
import io.opensky.android.providers.ConfigStore
import kotlinx.coroutines.delay
import java.util.Base64

/**
 * Coordinates Privacy Shield enforcement, speculative screen prefetching, and SEE-6 overlay hiding
 * around screen captures, clipboard crops, and silent video recordings.
 */
class CaptureCoordinator(
    private val configStore: ConfigStore,
    private val uiController: UiController,
    private val screenSource: ScreenSource,
    private val systemLauncher: SystemLauncher,
    val prefetcher: SpeculativePrefetcher = SpeculativePrefetcher(),
    private val overlayBridgeProvider: () -> OverlayBridge?
) {
    fun privacyShieldVerdict(): PrivacyShield.ShieldVerdict {
        val cfg = configStore.get()
        return PrivacyShield.evaluate(
            packageName = uiController.currentPackageName(),
            isDeviceLocked = systemLauncher.isDeviceLocked(),
            shieldEnabled = cfg.privacyShieldEnabled
        )
    }

    fun isPrivacyShieldBlocked(): Boolean = privacyShieldVerdict().blocked

    suspend fun captureJpegBase64(usePrefetch: Boolean = true, hideOverlay: Boolean = true): String? {
        if (isPrivacyShieldBlocked()) return null
        if (usePrefetch) {
            prefetcher.takeFreshIfAvailable()?.jpegBase64?.let { return it }
        }
        val bridge = if (hideOverlay) overlayBridgeProvider() else null
        bridge?.setOverlayVisibleForCapture(false)
        return try {
            if (bridge != null) delay(28)
            val bytes = screenSource.captureFreshJpeg(200L) ?: return null
            Base64.getEncoder().encodeToString(bytes)
        } finally {
            bridge?.setOverlayVisibleForCapture(true)
        }
    }

    suspend fun copyRegion(nx: Int, ny: Int, nw: Int, nh: Int): String {
        val bridge = overlayBridgeProvider()
        bridge?.setOverlayVisibleForCapture(false)
        return try {
            if (bridge != null) delay(28)
            screenSource.copyRegionToClipboard(nx, ny, nw, nh)
        } finally {
            bridge?.setOverlayVisibleForCapture(true)
        }
    }

    suspend fun recordClip(seconds: Int): String {
        val bridge = overlayBridgeProvider()
        bridge?.setOverlayVisibleForCapture(false)
        return try {
            if (bridge != null) delay(28)
            screenSource.recordSilentClip(seconds)
        } finally {
            bridge?.setOverlayVisibleForCapture(true)
        }
    }
}
