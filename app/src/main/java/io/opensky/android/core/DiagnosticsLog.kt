package io.opensky.android.core

import android.os.Build
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Privacy-safe, zero-telemetry local ring buffer for recent sanitized status & error events.
 * Never writes to external servers; exported only when the user taps "Copy diagnostics".
 */
object DiagnosticsLog {
    private const val MAX_ENTRIES = 30
    private val SECRET_SCRUB = Regex("(AIza[0-9A-Za-z_-]{10,}|sk-[0-9A-Za-z_-]{10,}|vck_[0-9A-Za-z_-]{10,})")
    private val entries = ArrayDeque<String>(MAX_ENTRIES)

    @Synchronized
    fun record(category: String, message: String) {
        val clean = SECRET_SCRUB.replace(message.trim().take(220), "[REDACTED]")
        if (clean.isEmpty()) return
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        if (entries.size >= MAX_ENTRIES) entries.removeFirst()
        entries.addLast("$ts [$category] $clean")
    }

    @Synchronized
    fun snapshot(): List<String> = entries.toList()

    @Synchronized
    fun clear() {
        entries.clear()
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
