package io.opensky.android.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import io.opensky.android.commands.ActionStep
import io.opensky.android.controls.ControlMap
import io.opensky.android.controls.HardwareKillSwitch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/**
 * Android Accessibility gesture dispatcher, hardware kill-switch listener,
 * user-touch takeover detector, and sanitized window control provider.
 */
class SkyAccessibilityService : AccessibilityService() {
    companion object {
        private const val TAP_DURATION_MS = 45L
        private const val LONG_PRESS_DURATION_MS = 520L
        private const val SWIPE_DURATION_MS = 320L
        private const val FLING_SWIPE_DURATION_MS = 160L

        @Volatile var instance: SkyAccessibilityService? = null
        @Volatile var isAgentBusy: () -> Boolean = { false }
        @Volatile var isApprovalOrOverlayActive: () -> Boolean = { false }
        @Volatile var onHardwareKillSwitch: (() -> Unit)? = null
        @Volatile var onUserTouchTakeover: (() -> Unit)? = null
        @Volatile var onWindowStateChanged: ((String) -> Unit)? = null
        @Volatile var lastUserTouchMs: Long = 0L
            private set
        @Volatile private var suppressTouchUntilMs: Long = 0L

        fun markAgentGestureWindow(durationMs: Long = 350L) {
            val until = SystemClock.elapsedRealtime() + durationMs
            if (until > suppressTouchUntilMs) suppressTouchUntilMs = until
        }

        fun markOwnUiInteraction(durationMs: Long = 450L) {
            val until = SystemClock.elapsedRealtime() + durationMs
            if (until > suppressTouchUntilMs) suppressTouchUntilMs = until
        }
    }

    private val killSwitch = HardwareKillSwitch(nowMs = { SystemClock.elapsedRealtime() })
    @Volatile private var lastEventPackage: String? = null
    @Volatile private var cachedNodesById: Map<String, AccessibilityNodeInfo> = emptyMap()
    private val windowChanges = MutableSharedFlow<String>(replay = 1, extraBufferCapacity = 32)

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val type = event.eventType
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString()
            if (!pkg.isNullOrBlank() && pkg != packageName) {
                lastEventPackage = pkg
                cachedNodesById = emptyMap()
                windowChanges.tryEmit(pkg)
                onWindowStateChanged?.invoke(pkg)
            }
        } else if (type == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START ||
            type == AccessibilityEvent.TYPE_VIEW_CLICKED
        ) {
            val now = SystemClock.elapsedRealtime()
            val pkg = event.packageName?.toString()
            val isOwnPkg = pkg == packageName || isApprovalOrOverlayActive()
            if (now > suppressTouchUntilMs && !isOwnPkg) {
                lastUserTouchMs = now
                if (isAgentBusy()) onUserTouchTakeover?.invoke()
            }
        }
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event == null) return super.onKeyEvent(event)
        val triggered = killSwitch.onKeyEvent(event.keyCode, event.action, event.repeatCount, isAgentBusy())
        if (triggered) {
            onHardwareKillSwitch?.invoke()
            return true
        }
        return super.onKeyEvent(event)
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        if (instance === this) instance = null
        lastEventPackage = null
        cachedNodesById = emptyMap()
        super.onDestroy()
    }

    fun currentPackageName(): String? {
        val activePkg = rootInActiveWindow?.packageName?.toString()
        if (!activePkg.isNullOrBlank() && activePkg != packageName) return activePkg
        return lastEventPackage
    }

    fun screenSize(): Pair<Int, Int> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
    }

    suspend fun awaitPackageChange(prevPkg: String?, timeoutMs: Long = 1600L): Boolean {
        val current = currentPackageName()
        if (current != null && current != prevPkg) { delay(90); return true }
        val arrived = withTimeoutOrNull(timeoutMs) { windowChanges.first { pkg -> pkg != prevPkg } }
        if (arrived != null) { delay(100); return true }
        val after = currentPackageName()
        return after != null && after != prevPkg
    }

    fun goHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)
    fun goBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    fun openRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)
    fun openNotifications(): Boolean = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)

    fun captureSnapshot(): ControlMap.RawSnapshot? {
        val (w, h) = screenSize()
        val res = AccessibilityTreeExtractor.extract(rootInActiveWindow, packageName, w, h) ?: return null
        cachedNodesById = res.nodesById
        return res.snapshot
    }

    fun captureControlList(namedSearch: Boolean = false): List<ControlMap.UiControl> {
        val snap = captureSnapshot() ?: return emptyList()
        val (w, h) = screenSize()
        return ControlMap.buildControlMap(snap, ControlMap.Bounds(0, 0, w, h), namedSearch)
    }

    /**
     * Attempts a native Accessibility ACTION_CLICK on a refreshed, still-visible node.
     * Returns true if dispatched, false if node was stale/missing/not clickable.
     */
    fun clickNativeControl(nativeId: String): Boolean {
        val node = cachedNodesById[nativeId] ?: return false
        if (!node.refresh() || !node.isVisibleToUser) return false
        markAgentGestureWindow(350L)
        var cur: AccessibilityNodeInfo? = node
        while (cur != null) {
            if (cur.isClickable && cur.isEnabled) {
                return cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            cur = cur.parent
        }
        return false
    }

    private suspend fun dispatchGestureAndWait(
        gesture: GestureDescription,
        gestureDurationMs: Long,
        timeoutMs: Long = 1200L
    ): Boolean {
        markAgentGestureWindow(gestureDurationMs + 280L)
        val done = CompletableDeferred<Boolean>()
        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) { done.complete(true) }
                override fun onCancelled(gestureDescription: GestureDescription?) { done.complete(false) }
            },
            null
        )
        if (!dispatched) return false
        return withTimeoutOrNull(timeoutMs) { done.await() } ?: false
    }

    suspend fun tap(nx: Int, ny: Int, durationMs: Long = TAP_DURATION_MS): Boolean {
        val (w, h) = screenSize()
        if (w <= 0 || h <= 0) return false
        val px = (nx.coerceIn(0, 1000) * w / 1000f).coerceIn(1f, (w - 2).toFloat())
        val py = (ny.coerceIn(0, 1000) * h / 1000f).coerceIn(1f, (h - 2).toFloat())
        val path = Path().apply { moveTo(px, py) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        return dispatchGestureAndWait(gesture, durationMs)
    }

    suspend fun doubleTap(nx: Int, ny: Int): Boolean =
        tap(nx, ny, TAP_DURATION_MS) && run { delay(55); tap(nx, ny, TAP_DURATION_MS) }

    suspend fun longPress(nx: Int, ny: Int): Boolean = tap(nx, ny, LONG_PRESS_DURATION_MS)

    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = SWIPE_DURATION_MS): Boolean {
        val (w, h) = screenSize()
        if (w <= 0 || h <= 0) return false
        val sx = (x1.coerceIn(0, 1000) * w / 1000f).coerceIn(1f, (w - 2).toFloat())
        val sy = (y1.coerceIn(0, 1000) * h / 1000f).coerceIn(1f, (h - 2).toFloat())
        val ex = (x2.coerceIn(0, 1000) * w / 1000f).coerceIn(1f, (w - 2).toFloat())
        val ey = (y2.coerceIn(0, 1000) * h / 1000f).coerceIn(1f, (h - 2).toFloat())
        val path = Path().apply { moveTo(sx, sy); lineTo(ex, ey) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        return dispatchGestureAndWait(gesture, durationMs)
    }

    /**
     * Exact-match button lookup only (prevents substring "Go" accidentally tapping "Google"/"Log out").
     */
    suspend fun tapText(query: String): Boolean {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) return false
        val controls = captureControlList(namedSearch = true)
        val matches = controls.filter { it.name.trim().lowercase() == needle }
        if (matches.size != 1) return false
        val exact = matches[0]
        return clickNativeControl(exact.nativeId) || tap(exact.x, exact.y)
    }

    suspend fun typeText(text: String, targetControl: ControlMap.UiControl? = null, submit: Boolean = false): Boolean {
        if (targetControl != null) {
            if (!clickNativeControl(targetControl.nativeId)) tap(targetControl.x, targetControl.y)
            var waited = 0
            while (waited < 320) {
                delay(50); waited += 50
                if (rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) != null) break
            }
        }
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val target = when {
            focused != null && !focused.isPassword -> focused
            focused != null && focused.isPassword -> return false // Never type into password fields
            targetControl != null -> return false // Do not hijack a random editable field when a specific target failed focus
            else -> AccessibilityTreeExtractor.findEditableNode(root) ?: return false
        }

        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text.take(ActionStep.MAX_TEXT_LENGTH))
        }
        val ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (ok && submit) {
            submitFocusedInput(target)
        }
        return ok
    }

    private suspend fun submitFocusedInput(target: AccessibilityNodeInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) return true
        }
        return tapText("Search") || tapText("Send") || tapText("Go") || tapText("Done")
    }

    suspend fun scrollBy(dy: Int): Boolean {
        val scrollUp = dy < 0
        val magnitude = abs(dy)
        val root = rootInActiveWindow
        if (root != null && magnitude in 400..900) {
            val scrollable = AccessibilityTreeExtractor.findScrollableNode(root)
            if (scrollable != null) {
                val action = if (scrollUp) AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                if (scrollable.performAction(action)) return true
            }
        }
        val span = when {
            magnitude <= 250 -> 200
            magnitude >= 1500 -> 620
            else -> 440
        }
        val duration = if (magnitude >= 1500) FLING_SWIPE_DURATION_MS else SWIPE_DURATION_MS
        val startY = if (scrollUp) 500 - span / 2 else 500 + span / 2
        val endY = if (scrollUp) 500 + span / 2 else 500 - span / 2
        return swipe(500, startY, 500, endY, durationMs = duration)
    }

    suspend fun pressChord(chord: String): Boolean = when (chord.lowercase()) {
        "escape", "alt+left", "primary+[" -> goBack()
        "pagedown", "down" -> scrollBy(600)
        "pageup", "up" -> scrollBy(-600)
        "ctrl+home", "primary+up" -> scrollBy(-2400)
        "ctrl+end", "primary+down" -> scrollBy(2400)
        "alt+tab", "primary+tab" -> openRecents()
        "enter" -> {
            val target = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (target != null) submitFocusedInput(target)
            else tapText("Search") || tapText("Send") || tapText("Done")
        }
        "primary+c" -> rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.performAction(AccessibilityNodeInfo.ACTION_COPY) ?: false
        "primary+v" -> rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.performAction(AccessibilityNodeInfo.ACTION_PASTE) ?: false
        "primary+a" -> {
            val focused = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
            val args = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, focused.text?.length ?: 0)
            }
            focused.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args)
        }
        else -> false
    }
}
