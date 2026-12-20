package io.opensky.android.system

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.CalendarContract

/**
 * Native 1-step Android Power Tools (alarms, timers, flashlight, calendar events, dialer).
 * Pure-Kotlin parameter parsers live in PowerToolParsers for 100% JVM unit testability.
 */
object PowerToolParsers {
    data class AlarmSpec(val hour: Int, val minute: Int, val label: String)
    data class TimerSpec(val seconds: Int, val label: String)

    private val ALARM_REGEX = Regex(
        "^(?:set (?:an )?alarm(?: for)?|alarm(?: for)?) (\\d{1,2})(?::(\\d{2}))?\\s*(a\\.?m\\.?|p\\.?m\\.?)?(?:\\s+(.+))?$",
        RegexOption.IGNORE_CASE
    )
    private val TIMER_REGEX = Regex(
        "^(?:set (?:a )?timer(?: for)?|timer(?: for)?) (\\d+)\\s*(seconds?|secs?|s|minutes?|mins?|m|hours?|hrs?|h)(?:\\s+(.+))?$",
        RegexOption.IGNORE_CASE
    )
    private val FLASHLIGHT_REGEX = Regex(
        "^(?:turn )?(?:the )?(?:flashlight|torch)(?: (on|off))?$|^toggle (?:the )?(?:flashlight|torch)$|^(?:turn )?(on|off) (?:the )?(?:flashlight|torch)$",
        RegexOption.IGNORE_CASE
    )
    private val DIAL_REGEX = Regex("^(?:dial|call) ([+0-9][0-9\\s\\-()]{2,20})$", RegexOption.IGNORE_CASE)
    private val EVENT_REGEX = Regex("^(?:create|add) (?:calendar )?event (.+)$", RegexOption.IGNORE_CASE)

    fun parseAlarm(text: String): AlarmSpec? {
        val m = ALARM_REGEX.matchEntire(text.trim()) ?: return null
        var hour = m.groupValues[1].toIntOrNull() ?: return null
        val minute = m.groupValues[2].toIntOrNull() ?: 0
        val ampm = m.groupValues[3].replace(".", "").lowercase()
        val label = m.groupValues[4].trim()
        if (minute !in 0..59) return null
        if (ampm.isNotEmpty() && hour !in 1..12) return null
        if (ampm == "pm" && hour in 1..11) hour += 12
        if (ampm == "am" && hour == 12) hour = 0
        if (hour !in 0..23) return null
        return AlarmSpec(hour, minute, label)
    }

    fun parseTimer(text: String): TimerSpec? {
        val m = TIMER_REGEX.matchEntire(text.trim()) ?: return null
        val qty = m.groupValues[1].toLongOrNull() ?: return null
        if (qty <= 0L) return null
        val unit = m.groupValues[2].lowercase()
        val seconds = when {
            unit.startsWith("h") -> if (qty > 24L) return null else qty * 3600L
            unit.startsWith("m") -> if (qty > 1440L) return null else qty * 60L
            else -> qty
        }
        if (seconds !in 1L..86400L) return null
        return TimerSpec(seconds.toInt(), m.groupValues[3].trim())
    }

    fun parseFlashlight(text: String): String? {
        val m = FLASHLIGHT_REGEX.matchEntire(text.trim()) ?: return null
        val arg = m.groupValues[1].ifEmpty { m.groupValues[2] }.lowercase()
        return when (arg) {
            "on" -> "on"
            "off" -> "off"
            else -> "toggle"
        }
    }

    fun parseDial(text: String): String? {
        val m = DIAL_REGEX.matchEntire(text.trim()) ?: return null
        return m.groupValues[1].replace(Regex("[\\s()-]"), "")
    }

    fun parseCalendarEvent(text: String): String? {
        val m = EVENT_REGEX.matchEntire(text.trim()) ?: return null
        return m.groupValues[1].trim().ifEmpty { null }
    }
}

object AndroidPowerTools {
    @Volatile
    private var torchState = false

    @Volatile
    private var torchCallbackRegistered = false

    fun setAlarm(launchContext: Context, specText: String, title: String? = null): String {
        val base = PowerToolParsers.parseAlarm("set alarm $specText")
            ?: parseRawHourMinute(specText, title.orEmpty())
            ?: return "Use format HH:MM (e.g. 07:30)."
        val parsed = if (base.label.isEmpty() && !title.isNullOrBlank()) {
            base.copy(label = title.trim())
        } else base
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, parsed.hour)
            putExtra(AlarmClock.EXTRA_MINUTES, parsed.minute)
            if (parsed.label.isNotEmpty()) putExtra(AlarmClock.EXTRA_MESSAGE, parsed.label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            launchContext.startActivity(intent)
            "Alarm set for %02d:%02d".format(parsed.hour, parsed.minute)
        } catch (e: Exception) {
            "Couldn’t open Clock app: ${e.message ?: "error"}"
        }
    }

    private fun parseRawHourMinute(raw: String, label: String): PowerToolParsers.AlarmSpec? {
        val parts = raw.trim().split(":")
        if (parts.size != 2) return null
        val h = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        if (h !in 0..23 || m !in 0..59) return null
        return PowerToolParsers.AlarmSpec(h, m, label)
    }

    fun setTimer(launchContext: Context, seconds: Int, label: String? = null): String {
        val clamped = seconds.coerceIn(1, 86400)
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, clamped)
            if (!label.isNullOrBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label.trim())
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            launchContext.startActivity(intent)
            "Timer set for ${clamped}s"
        } catch (e: Exception) {
            "Couldn’t start timer: ${e.message ?: "error"}"
        }
    }

    fun toggleFlashlight(context: Context, mode: String): String {
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            if (!torchCallbackRegistered) {
                torchCallbackRegistered = true
                try {
                    cm.registerTorchCallback(object : CameraManager.TorchCallback() {
                        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                            torchState = enabled
                        }
                    }, null)
                } catch (_: Exception) {}
            }
            val camId = cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return "No flashlight found on this device."
            val target = when (mode.lowercase().trim()) {
                "on" -> true
                "off" -> false
                else -> !torchState
            }
            cm.setTorchMode(camId, target)
            torchState = target
            if (target) "Flashlight turned on" else "Flashlight turned off"
        } catch (e: Exception) {
            "Flashlight unavailable: ${e.message ?: "error"}"
        }
    }

    fun createCalendarEvent(launchContext: Context, title: String): String {
        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, title.trim())
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            launchContext.startActivity(intent)
            "Opened calendar for “${title.trim()}”"
        } catch (e: Exception) {
            "Couldn’t open Calendar: ${e.message ?: "error"}"
        }
    }

    fun dialNumber(launchContext: Context, rawNumber: String): String {
        val clean = rawNumber.replace(Regex("[^+0-9*#]"), "")
        if (clean.isEmpty()) return "Invalid phone number."
        val intent = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", clean, null)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            launchContext.startActivity(intent)
            "Opened dialer for $clean"
        } catch (e: Exception) {
            "Couldn’t open dialer: ${e.message ?: "error"}"
        }
    }
}
