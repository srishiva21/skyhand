package io.opensky.android.core

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Privacy-safe, zero-telemetry local ring buffer for recent sanitized status, error,
 * and persisted crash events. Exported only when the user taps "Copy diagnostics".
 */
object DiagnosticsLog {
    private const val MAX_ENTRIES = 30
    private const val CRASH_PREFS = "skyhand_crash_log_v1"
    private const val KEY_LAST_CRASH = "last_crash"
    private val SECRET_SCRUB = Regex(
        "(AIza[0-9A-Za-z_-]{10,}|AQ\\.[0-9A-Za-z._-]{10,}|sk-[0-9A-Za-z_-]{10,}|vck[_-][0-9A-Za-z_-]{10,})"
    )
    private val entries = ArrayDeque<String>(MAX_ENTRIES)
    @Volatile private var crashPrefs: SharedPreferences? = null

    @Synchronized
    fun attachCrashStore(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(CRASH_PREFS, Context.MODE_PRIVATE)
        crashPrefs = prefs
        val previous = prefs.getString(KEY_LAST_CRASH, null)?.trim().orEmpty()
        if (previous.isNotEmpty() && entries.none { it == previous }) {
            if (entries.size >= MAX_ENTRIES) entries.removeFirst()
            entries.addLast(previous)
        }
    }

    @Synchronized
    fun record(category: String, message: String) {
        val clean = SECRET_SCRUB.replace(message.trim().take(220), "[REDACTED]")
        if (clean.isEmpty()) return
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val line = "$ts [$category] $clean"
        if (entries.size >= MAX_ENTRIES) entries.removeFirst()
        entries.addLast(line)
        if (category == "CRASH") {
            try { crashPrefs?.edit()?.putString(KEY_LAST_CRASH, line)?.commit() } catch (_: Exception) {}
        }
    }

    @Synchronized
    fun snapshot(): List<String> = entries.toList()

    @Synchronized
    fun clear() {
        entries.clear()
        try { crashPrefs?.edit()?.remove(KEY_LAST_CRASH)?.apply() } catch (_: Exception) {}
    }

    @Synchronized
    fun exportReport(appVersion: String, providerName: String): String = buildString {
        appendLine("Skyhand Diagnostics Report (Local Only)")
        appendLine("App: v$appVersion · Android API ${Build.VERSION.SDK_INT} (${Build.MANUFACTURER} ${Build.MODEL})")
        appendLine("Active AI mode: $providerName")
        appendLine("--- Recent Events (${entries.size}) ---")
        if (entries.isEmpty()) {
            appendLine("No errors or warnings recorded in this session.")
        } else {
            for (line in entries) appendLine(line)
        }
    }.trim()
}
