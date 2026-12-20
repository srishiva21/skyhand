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
    private var volUpDownAtMs = 0L
    private var volDownDownAtMs = 0L
    private var lastVolDownPressMs = 0L

    fun onKeyEvent(keyCode: Int, action: Int, repeatCount: Int, isAgentActive: Boolean): Boolean {
        if (keyCode != KEYCODE_VOLUME_UP && keyCode != KEYCODE_VOLUME_DOWN) return false

        when (action) {
            ACTION_DOWN -> {
                if (repeatCount > 0) return false
                val now = nowMs()
                // Expire stuck held states if an ACTION_UP was dropped by the OS
                if (volUpHeld && now - volUpDownAtMs > 2_000L) volUpHeld = false
                if (volDownHeld && now - volDownDownAtMs > 2_000L) volDownHeld = false

                if (keyCode == KEYCODE_VOLUME_UP) {
                    volUpHeld = true
                    volUpDownAtMs = now
                    if (isAgentActive && volDownHeld) {
                        reset()
                        return true
                    }
                } else {
                    volDownHeld = true
                    volDownDownAtMs = now
                    if (isAgentActive && volUpHeld) {
                        reset()
                        return true
                    }
                    if (isAgentActive && lastVolDownPressMs > 0L && now - lastVolDownPressMs in 0..doublePressWindowMs) {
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
        volUpDownAtMs = 0L
        volDownDownAtMs = 0L
        lastVolDownPressMs = 0L
    }
}
