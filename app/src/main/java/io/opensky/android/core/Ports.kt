package io.opensky.android.core

import io.opensky.android.controls.ControlMap
import io.opensky.android.controls.ScreenThumb

/**
 * Hexagonal ports decoupling core agent orchestration from Android framework singletons.
 * Enables 100% deterministic JVM unit testing of the full command & execution pipeline.
 */
interface UiController {
    val isConnected: Boolean
    fun currentPackageName(): String?
    fun screenSize(): Pair<Int, Int>
    fun screenDensity(): Float = 1f
    fun captureControlList(namedSearch: Boolean = false): List<ControlMap.UiControl>
    suspend fun awaitPackageChange(prevPkg: String?, timeoutMs: Long = 1500L): Boolean
    fun clickNativeControl(nativeId: String): Boolean
    suspend fun tap(nx: Int, ny: Int): Boolean
    suspend fun doubleTap(nx: Int, ny: Int): Boolean
    suspend fun longPress(nx: Int, ny: Int): Boolean
    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int): Boolean
    suspend fun tapText(query: String): Boolean
    suspend fun typeText(text: String, targetControl: ControlMap.UiControl? = null, submit: Boolean = false): Boolean
    suspend fun scrollBy(dy: Int): Boolean
    suspend fun pressChord(chord: String): Boolean
    fun goHome(): Boolean
    fun goBack(): Boolean
    fun openRecents(): Boolean
    fun openNotifications(): Boolean
    fun lastUserTouchMs(): Long
}

interface ScreenSource {
    val isActive: Boolean
    fun latestThumb(): ScreenThumb?
    fun clearCachedFrames() {}
    suspend fun captureFreshJpeg(timeoutMs: Long = 200L): ByteArray?
    suspend fun copyRegionToClipboard(nx: Int, ny: Int, nw: Int, nh: Int): String
    suspend fun recordSilentClip(seconds: Int): String
}

interface SystemLauncher {
    fun launchApp(name: String): String
    fun openUrl(rawUrl: String): String
    fun controlMedia(action: String): String
    fun setAlarm(spec: String, title: String?): String
    fun setTimer(seconds: Int, title: String?): String
    fun toggleFlashlight(mode: String): String
    fun createCalendarEvent(title: String): String
    fun dialNumber(number: String): String
    fun isDeviceLocked(): Boolean
}

interface SpeechOutput {
    val isSpeaking: Boolean get() = false
    fun speak(text: String, language: String = "auto")
    fun stop()
}
