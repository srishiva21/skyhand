package io.opensky.android.core

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.view.KeyEvent
import io.opensky.android.accessibility.SkyAccessibilityService
import io.opensky.android.capture.ScreenCaptureService
import io.opensky.android.controls.ControlMap
import io.opensky.android.controls.PrivacyShield
import io.opensky.android.controls.ScreenThumb
import io.opensky.android.system.AndroidPowerTools
import io.opensky.android.voice.LocalTtsEngine

/**
 * Production Android platform adapters implementing core ports.
 */
class AndroidUiController : UiController {
    private val svc: SkyAccessibilityService? get() = SkyAccessibilityService.instance

    override val isConnected: Boolean get() = svc != null
    override fun currentPackageName(): String? = svc?.currentPackageName()
    override fun screenSize(): Pair<Int, Int> = svc?.screenSize() ?: (1080 to 2400)
    override fun screenDensity(): Float = svc?.resources?.displayMetrics?.density ?: 1f
    override fun captureControlList(namedSearch: Boolean): List<ControlMap.UiControl> =
        svc?.captureControlList(namedSearch).orEmpty()
    override suspend fun awaitPackageChange(prevPkg: String?, timeoutMs: Long): Boolean =
        svc?.awaitPackageChange(prevPkg, timeoutMs) ?: false
    override fun clickNativeControl(nativeId: String): Boolean = svc?.clickNativeControl(nativeId) ?: false
    override suspend fun tap(nx: Int, ny: Int): Boolean = svc?.tap(nx, ny) ?: false
    override suspend fun doubleTap(nx: Int, ny: Int): Boolean = svc?.doubleTap(nx, ny) ?: false
    override suspend fun longPress(nx: Int, ny: Int): Boolean = svc?.longPress(nx, ny) ?: false
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int): Boolean = svc?.swipe(x1, y1, x2, y2) ?: false
    override suspend fun tapText(query: String): Boolean = svc?.tapText(query) ?: false
    override suspend fun typeText(text: String, targetControl: ControlMap.UiControl?, submit: Boolean): Boolean =
        svc?.typeText(text, targetControl, submit) ?: false
    override suspend fun scrollBy(dy: Int): Boolean = svc?.scrollBy(dy) ?: false
    override suspend fun pressChord(chord: String): Boolean = svc?.pressChord(chord) ?: false
    override fun goHome(): Boolean = svc?.goHome() ?: false
    override fun goBack(): Boolean = svc?.goBack() ?: false
    override fun openRecents(): Boolean = svc?.openRecents() ?: false
    override fun openNotifications(): Boolean = svc?.openNotifications() ?: false
    override fun lastUserTouchMs(): Long = SkyAccessibilityService.lastUserTouchMs
}

class AndroidScreenSource(private val appContext: Context) : ScreenSource {
    override val isActive: Boolean get() = ScreenCaptureService.isRunning
    override fun latestThumb(): ScreenThumb? = ScreenCaptureService.latestThumb
    override fun clearCachedFrames() = ScreenCaptureService.clearCachedFrames()
    override suspend fun captureFreshJpeg(timeoutMs: Long): ByteArray? =
        ScreenCaptureService.captureFreshFrame(timeoutMs)
    override suspend fun copyRegionToClipboard(nx: Int, ny: Int, nw: Int, nh: Int): String =
        ScreenCaptureService.copyRegionToClipboard(appContext, nx, ny, nw, nh)
    override suspend fun recordSilentClip(seconds: Int): String =
        ScreenCaptureService.recordSilentClip(seconds)
}

class AndroidSystemLauncher(
    private val appContext: Context,
    private val appIndex: AppIndex
) : SystemLauncher {
    private fun launchContext(): Context = SkyAccessibilityService.instance ?: appContext

    override fun launchApp(name: String): String {
        var match = appIndex.resolve(name)
        if (match == null) {
            appIndex.refreshFromSystem(appContext)
            match = appIndex.resolve(name)
        }
        if (match == null) return "App “$name” not found."
        val intent = appContext.packageManager.getLaunchIntentForPackage(match.packageName)
            ?: return "Cannot launch ${match.displayLabel}."
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        launchContext().startActivity(intent)
        return "Opened ${match.displayLabel}"
    }

    override fun openUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() || it.isISOControl() }) {
            return "Invalid URL."
        }
        val url = if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) trimmed else "https://$trimmed"
        val parsed = Uri.parse(url)
        if (parsed.scheme?.lowercase() !in setOf("http", "https") || parsed.host.isNullOrBlank()) {
            return "Invalid web URL."
        }
        val intent = Intent(Intent.ACTION_VIEW, parsed).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        launchContext().startActivity(intent)
        return "Opened $url"
    }

    override fun controlMedia(action: String): String {
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        fun dispatchKey(keyCode: Int) {
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        }
        when (action.lowercase().trim()) {
            "play" -> dispatchKey(KeyEvent.KEYCODE_MEDIA_PLAY)
            "pause" -> dispatchKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
            "play_pause" -> dispatchKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            "next" -> dispatchKey(KeyEvent.KEYCODE_MEDIA_NEXT)
            "previous", "prev" -> dispatchKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            "volume_up" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            "volume_down" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            else -> return "Unknown media command: $action"
        }
        return "Media: $action"
    }

    override fun setAlarm(spec: String, title: String?): String =
        AndroidPowerTools.setAlarm(launchContext(), spec, title)
    override fun setTimer(seconds: Int, title: String?): String =
        AndroidPowerTools.setTimer(launchContext(), seconds, title)
    override fun toggleFlashlight(mode: String): String =
        AndroidPowerTools.toggleFlashlight(appContext, mode)
    override fun createCalendarEvent(title: String): String =
        AndroidPowerTools.createCalendarEvent(launchContext(), title)
    override fun dialNumber(number: String): String =
        AndroidPowerTools.dialNumber(launchContext(), number)
    override fun isDeviceLocked(): Boolean = PrivacyShield.isKeyguardLocked(appContext)
}

class AndroidSpeechOutput(private val tts: LocalTtsEngine) : SpeechOutput {
    override val isSpeaking: Boolean get() = tts.isSpeaking
    override fun speak(text: String, language: String) = tts.speak(text, language)
    override fun stop() = tts.stop()
}
