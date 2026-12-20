package io.opensky.android.controls

/**
 * Pure-Kotlin hardware emergency kill-switch detector (Android equivalent of opensky-main's global Esc).
 * Triggers instant stop when Opensky is active AND:
 * 1) Volume Up + Volume Down are pressed simultaneously, OR
 * 2) Volume Down is double-pressed within 400 ms.
 * Never consumes normal single volume button presses.
 */
class HardwareKillSwitch(
    private val doublePressWindowMs: Long = 400L,
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) {
    companion object {
        const val KEYCODE_VOLUME_UP = 24
        const val KEYCODE_VOLUME_DOWN = 25
        const val ACTION_DOWN = 0
        const val ACTION_UP = 1
    }

    private var volUpHeld = false
    private var volDownHeld = false
    private var lastVolDownPressMs = 0L

    fun onKeyEvent(keyCode: Int, action: Int, repeatCount: Int, isAgentActive: Boolean): Boolean {
        if (keyCode != KEYCODE_VOLUME_UP && keyCode != KEYCODE_VOLUME_DOWN) return false

        when (action) {
            ACTION_DOWN -> {
                if (repeatCount > 0) return false
                val now = nowMs()
                if (keyCode == KEYCODE_VOLUME_UP) {
                    volUpHeld = true
                    if (isAgentActive && volDownHeld) {
                        reset()
                        return true
                    }
                } else {
                    volDownHeld = true
                    if (isAgentActive && volUpHeld) {
                        reset()
                        return true
                    }
                    if (isAgentActive && now - lastVolDownPressMs in 1..doublePressWindowMs) {
                        reset()
                        return true
                    }
                    lastVolDownPressMs = now
                }
            }
            ACTION_UP -> {
                if (keyCode == KEYCODE_VOLUME_UP) volUpHeld = false
                if (keyCode == KEYCODE_VOLUME_DOWN) volDownHeld = false
            }
        }
        return false
    }

    fun reset() {
        volUpHeld = false
        volDownHeld = false
        lastVolDownPressMs = 0L
    }
}
