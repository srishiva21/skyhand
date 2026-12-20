package io.opensky.android.ui

import android.Manifest
import android.app.Activity
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import io.opensky.android.rag.RagBm25Engine

/**
 * Safe Android system settings launchers, runtime permission probes, and validated
 * plain-text document import helpers shared by MainActivity.
 */
object ActivityHelpers {
    fun hasMicPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun hasNotificationPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun isBatteryUnrestricted(context: Context): Boolean =
        (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(context.packageName)

    fun askRuntimePermissions(activity: Activity) {
        val needed = mutableListOf<String>()
        if (!hasMicPermission(activity)) needed += Manifest.permission.RECORD_AUDIO
        if (!hasNotificationPermission(activity) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        if (needed.isNotEmpty()) ActivityCompat.requestPermissions(activity, needed.toTypedArray(), 100)
    }

    fun safeLaunch(activity: Activity, intent: Intent, onError: (String) -> Unit) {
        try {
            activity.startActivity(intent)
        } catch (_: Exception) {
            onError("This device does not support opening that system settings page directly.")
        }
    }

    fun openOverlaySettings(activity: Activity, onError: (String) -> Unit) {
        try {
            activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${activity.packageName}")))
        } catch (_: Exception) {
            openAppInfoSettings(activity, onError)
        }
    }

    fun openAccessibilitySettings(activity: Activity, onError: (String) -> Unit) =
        safeLaunch(activity, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS), onError)

    fun openBatterySettings(activity: Activity, onError: (String) -> Unit) {
        try {
            activity.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } catch (_: Exception) {
            openAppInfoSettings(activity, onError)
        }
    }

    fun openAppInfoSettings(activity: Activity, onError: (String) -> Unit) =
        safeLaunch(activity, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${activity.packageName}")), onError)

    fun openAssistantSettings(activity: Activity, onError: (String) -> Unit) {
        try {
            activity.startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
        } catch (_: Exception) {
            safeLaunch(activity, Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS), onError)
        }
    }

    fun resolveFileName(resolver: ContentResolver, uri: Uri): String {
        resolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) {
                c.getString(idx)?.takeIf { it.isNotBlank() }?.let { return it }
            }
        }
        return uri.lastPathSegment?.takeIf { it.isNotBlank() } ?: "Document"
    }

    fun readPlainTextDocument(resolver: ContentResolver, uri: Uri): Pair<String, String> {
        val name = resolveFileName(resolver, uri)
        val bytes = resolver.openInputStream(uri)?.use { input ->
            val buf = ByteArray(RagBm25Engine.MAX_IMPORT_BYTES + 1)
            var total = 0
            while (total < buf.size) {
                val n = input.read(buf, total, buf.size - total)
                if (n <= 0) break
                total += n
            }
            require(total <= RagBm25Engine.MAX_IMPORT_BYTES) { "File exceeds 2 MB limit." }
            buf.copyOf(total)
        } ?: ByteArray(0)
        require(bytes.none { it == 0.toByte() }) {
            "Binary file not supported. Choose a plain text file (.txt, .md, .csv, .json)."
        }
        val text = String(bytes, Charsets.UTF_8)
        require(text.isNotBlank()) { "The selected file is empty." }
        return name to text
    }
}
