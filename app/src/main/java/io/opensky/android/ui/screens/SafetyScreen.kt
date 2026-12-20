package io.opensky.android.ui.screens

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import io.opensky.android.BuildConfig
import io.opensky.android.R
import io.opensky.android.accessibility.SkyAccessibilityService
import io.opensky.android.capture.ScreenCaptureService
import io.opensky.android.commands.LanguagePhrases
import io.opensky.android.controls.ReviewMode
import io.opensky.android.core.DiagnosticsLog
import io.opensky.android.core.LatencyBenchmark
import io.opensky.android.core.OpenSkyEngine
import io.opensky.android.design.DesignTokens
import io.opensky.android.design.OpenSourceLicenses
import io.opensky.android.ui.MainViewModel
import io.opensky.android.ui.UiKit
import io.opensky.android.ui.UiKit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Tab 2 — Safety & Access Screen:
 * - Ask-Before modes with New-User 20-Task Guard on "Never ask"
 * - Native SwitchCompat rows for Speak Replies, Privacy Shield, Auto-Listen, and Share Button Names
 * - Permissions with Android 13-15 App Info Restricted Settings shortcut
 * - Collapsible Advanced & Diagnostics drawer (Health Check, Speed Benchmark, Diagnostics Copy,
 *   Open-Source Licenses, Privacy Policy & Disclaimer, Re-run Setup)
 */
class SafetyScreen(
    private val context: Context,
    private val engine: OpenSkyEngine,
    private val viewModel: MainViewModel,
    private val scope: CoroutineScope,
    private val callbacks: PermissionCallbacks,
    private val onRefresh: () -> Unit,
    private val onRestartWizard: () -> Unit,
    private val onNotice: (String, String) -> Unit,
    private val isStillActive: () -> Boolean = { true }
) {
    private var micBtn: Button? = null
    private var overlayBtn: Button? = null
    private var accBtn: Button? = null
    private var restrictedBtn: Button? = null
    private var screenBtn: Button? = null
    private var batteryBtn: Button? = null
    private var notifBtn: Button? = null

    private fun canShowDialog(): Boolean =
        isStillActive() && (context as? Activity)?.let { !it.isFinishing && !it.isDestroyed } != false

    private fun formatLanguageLabel(code: String): String {
        if (code == "auto" || code.isBlank()) return "Automatic"
        val entry = LanguagePhrases.catalog.firstOrNull { it.code.equals(code, ignoreCase = true) }
        return if (entry != null) "${entry.label} (${entry.code})" else code
    }
    interface PermissionCallbacks {
        fun hasMic(): Boolean
        fun hasOverlay(): Boolean
        fun hasAccessibility(): Boolean
        fun hasScreenVision(): Boolean
        fun hasBatteryUnrestricted(): Boolean
        fun hasNotifications(): Boolean
        fun requestRuntimePermissions()
        fun openOverlaySettings()
        fun openAccessibilitySettings()
        fun openAppInfoSettings()
        fun requestScreenVision()
        fun openBatterySettings()
        fun openAssistantSettings()
    }

    fun renderInto(slot: LinearLayout) {
        val cfg = engine.configStore.get()

        // 1. Ask Before Acting
        val askCard = UiKit.card(context)
        askCard.addView(UiKit.heading(context, context.getString(R.string.safety_ask_title)))
        askCard.addView(UiKit.caption(context, context.getString(R.string.safety_ask_lead)))

        val modes = listOf(
            ReviewMode.MATTERS to context.getString(R.string.safety_mode_matters),
            ReviewMode.ALL to context.getString(R.string.safety_mode_all),
            ReviewMode.NEVER to context.getString(R.string.safety_mode_never)
        )
        for ((mode, desc) in modes) {
            val effectiveMode = if (cfg.reviewMode == ReviewMode.NEVER && cfg.isNewUserGuardActive()) {
                ReviewMode.MATTERS
            } else cfg.reviewMode
            val mark = if (effectiveMode == mode) "✅  " else "○  "
            askCard.addView(UiKit.secondaryButton(context, "$mark$desc") {
                if (mode == ReviewMode.NEVER && cfg.isNewUserGuardActive()) {
                    onNotice(
                        context.getString(R.string.tab_safety),
                        context.getString(R.string.safety_new_user_guard, cfg.completedTasksCount)
                    )
                    return@secondaryButton
                }
                engine.configStore.updateSettings { it.copy(reviewMode = mode) }
                onRefresh()
            })
        }
        slot.addView(askCard)

        // 2. Voice & Privacy (real SwitchCompat switches!)
        val voiceCard = UiKit.card(context)
        voiceCard.addView(UiKit.heading(context, context.getString(R.string.safety_voice_title)))
        voiceCard.addView(
            UiKit.caption(
                context,
                context.getString(R.string.safety_who_hears_fmt, cfg.whoHearsYou()),
                DesignTokens.Color.ICE
            )
        )

        voiceCard.addView(UiKit.switchRow(context, context.getString(R.string.safety_sw_speak), cfg.speakReplies) { on ->
            engine.configStore.updateSettings { it.copy(speakReplies = on) }
        })
        voiceCard.addView(UiKit.switchRow(context, context.getString(R.string.safety_sw_shield), cfg.privacyShieldEnabled) { on ->
            engine.configStore.updateSettings { it.copy(privacyShieldEnabled = on) }
        })
        voiceCard.addView(UiKit.switchRow(context, context.getString(R.string.safety_sw_autolisten), cfg.autoListen) { on ->
            engine.configStore.updateSettings { it.copy(autoListen = on) }
        })
        voiceCard.addView(UiKit.switchRow(context, context.getString(R.string.safety_sw_share_controls), cfg.shareControls) { on ->
            engine.configStore.updateSettings { it.copy(shareControls = on) }
        })

        voiceCard.addView(UiKit.secondaryButton(context, context.getString(R.string.safety_lang_btn_fmt, formatLanguageLabel(cfg.language))) {
            val codes = listOf("auto") + LanguagePhrases.catalog.map { it.code }
            val labels = (listOf("Automatic") + LanguagePhrases.catalog.map { "${it.label} (${it.code})" }).toTypedArray()
            if (canShowDialog()) {
                AlertDialog.Builder(context)
                    .setTitle(context.getString(R.string.safety_voice_title))
                    .setItems(labels) { _, which ->
                        engine.configStore.updateSettings { it.copy(language = codes[which]) }
                        engine.syncProviderMetadata()
                        onRefresh()
                    }
                    .show()
            }
        })

        val prefInput = UiKit.inputField(context, context.getString(R.string.safety_custom_pref_hint)).apply {
            setText(cfg.customInstructions)
        }
        voiceCard.addView(prefInput)
        voiceCard.addView(UiKit.secondaryButton(context, context.getString(R.string.safety_save_pref)) {
            engine.configStore.updateSettings { it.copy(customInstructions = prefInput.text.toString().take(3000)) }
            engine.syncProviderMetadata()
            onNotice(context.getString(R.string.btn_ok), context.getString(R.string.safety_save_pref))
        })
        slot.addView(voiceCard)

        // 3. Phone Permissions (updated in place by refreshPermissions() so typing in prefInput is never lost)
        val permCard = UiKit.card(context)
        permCard.addView(UiKit.heading(context, context.getString(R.string.safety_perm_title)))
        micBtn = UiKit.secondaryButton(context, "") { callbacks.requestRuntimePermissions() }.also { permCard.addView(it) }
        overlayBtn = UiKit.secondaryButton(context, "") { callbacks.openOverlaySettings() }.also { permCard.addView(it) }
        accBtn = UiKit.secondaryButton(context, "") { callbacks.openAccessibilitySettings() }.also { permCard.addView(it) }
        restrictedBtn = UiKit.secondaryButton(context, "🔓  ${context.getString(R.string.safety_perm_restricted)}") {
            callbacks.openAppInfoSettings()
        }.also { permCard.addView(it) }
        screenBtn = UiKit.secondaryButton(context, "") { callbacks.requestScreenVision() }.also { permCard.addView(it) }
        batteryBtn = UiKit.secondaryButton(context, "") { callbacks.openBatterySettings() }.also { permCard.addView(it) }
        notifBtn = UiKit.secondaryButton(context, "") { callbacks.requestRuntimePermissions() }.also { permCard.addView(it) }
        refreshPermissions()
        permCard.addView(UiKit.secondaryButton(context, context.getString(R.string.safety_perm_assistant)) {
            callbacks.openAssistantSettings()
        })
        permCard.addView(UiKit.caption(context, context.getString(R.string.safety_kill_tip), DesignTokens.Color.TEXT_3).apply {
            setPaddingRelative(0, context.dp(8), 0, 0)
        })
        slot.addView(permCard)

        // 4. Collapsible Advanced & Diagnostics
        val advCard = UiKit.card(context)
        val advContent = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (viewModel.advancedExpanded) View.VISIBLE else View.GONE
        }
        lateinit var toggleAdvBtn: Button
        toggleAdvBtn = UiKit.secondaryButton(
            context,
            context.getString(if (viewModel.advancedExpanded) R.string.safety_adv_toggle_hide else R.string.safety_adv_toggle_show)
        ) {
            viewModel.advancedExpanded = !viewModel.advancedExpanded
            advContent.visibility = if (viewModel.advancedExpanded) View.VISIBLE else View.GONE
            toggleAdvBtn.text = context.getString(
                if (viewModel.advancedExpanded) R.string.safety_adv_toggle_hide else R.string.safety_adv_toggle_show
            )
        }
        advCard.addView(toggleAdvBtn)

        advContent.addView(UiKit.secondaryButton(context, context.getString(R.string.safety_adv_selfcheck)) {
            scope.launch(Dispatchers.IO) {
                val encOk = engine.vault.isEncryptionAvailable()
                val chunks = try { engine.ragStore.countChunks() } catch (_: Exception) { 0 }
                val workflows = try { engine.workflowStore.listNames().size } catch (_: Exception) { 0 }
                withContext(Dispatchers.Main) {
                    if (!isStillActive()) return@withContext
                    val report = buildString {
                        append("• Keystore encryption: ${if (encOk) "OK" else "Unavailable"}\n")
                        append("• Microphone: ${if (callbacks.hasMic()) "Allowed" else "Off"}\n")
                        append("• Floating bar: ${if (callbacks.hasOverlay()) "Allowed" else "Off"}\n")
                        append("• Accessibility: ${if (callbacks.hasAccessibility()) "Connected" else "Off"}\n")
                        append("• Screen Vision: ${if (ScreenCaptureService.isRunning) "Active" else "Off"}\n")
                        append("• Memory sections: $chunks\n")
                        append("• Saved shortcuts: $workflows")
                    }
                    onNotice(context.getString(R.string.safety_adv_selfcheck), report)
                }
            }
        })

        lateinit var benchBtn: Button
        benchBtn = UiKit.secondaryButton(context, context.getString(R.string.safety_adv_benchmark)) {
            benchBtn.isEnabled = false; benchBtn.alpha = 0.55f
            scope.launch(Dispatchers.Default) {
                try {
                    val accProbe: (() -> Unit)? = SkyAccessibilityService.instance?.let { svc -> { svc.captureControlList() } }
                    val report = LatencyBenchmark.formatReport(LatencyBenchmark.runAll(accProbe))
                    withContext(Dispatchers.Main) { onNotice(context.getString(R.string.safety_adv_benchmark), report) }
                } finally {
                    withContext(Dispatchers.Main) { benchBtn.isEnabled = true; benchBtn.alpha = 1f }
                }
            }
        }
        advContent.addView(benchBtn)

        advContent.addView(UiKit.secondaryButton(context, context.getString(R.string.safety_adv_diag)) {
            val report = DiagnosticsLog.exportReport(BuildConfig.VERSION_NAME, cfg.provider.serviceName)
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Skyhand Diagnostics", report))
            onNotice(context.getString(R.string.safety_adv_diag), report)
        })

        advContent.addView(UiKit.secondaryButton(context, context.getString(R.string.safety_adv_licenses)) {
            onNotice(context.getString(R.string.safety_adv_licenses), OpenSourceLicenses.SUMMARY_TEXT)
        })

        advContent.addView(UiKit.secondaryButton(context, context.getString(R.string.safety_adv_privacy)) {
            onNotice(context.getString(R.string.safety_adv_privacy), OpenSourceLicenses.PRIVACY_AND_DISCLAIMER)
        })

        advContent.addView(UiKit.secondaryButton(context, context.getString(R.string.safety_adv_wizard)) {
            onRestartWizard()
        })

        advCard.addView(advContent)
        slot.addView(advCard)
    }

    fun refreshPermissions() {
        val hasMic = callbacks.hasMic()
        val hasOverlay = callbacks.hasOverlay()
        val hasAcc = callbacks.hasAccessibility()
        val hasScreen = callbacks.hasScreenVision()
        val hasBattery = callbacks.hasBatteryUnrestricted()
        val hasNotif = callbacks.hasNotifications()
        micBtn?.text = "${if (hasMic) "✅" else "❌"}  ${context.getString(R.string.safety_perm_mic)}"
        overlayBtn?.text = "${if (hasOverlay) "✅" else "❌"}  ${context.getString(R.string.safety_perm_overlay)}"
        accBtn?.text = "${if (hasAcc) "✅" else "❌"}  ${context.getString(R.string.safety_perm_acc)}"
        restrictedBtn?.visibility = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasAcc) View.VISIBLE else View.GONE
        screenBtn?.text = "${if (hasScreen) "✅" else "○"}  ${context.getString(R.string.safety_perm_screen)}"
        batteryBtn?.text = "${if (hasBattery) "✅" else "○"}  ${context.getString(R.string.safety_perm_battery)}"
        notifBtn?.text = "${if (hasNotif) "✅" else "○"}  ${context.getString(R.string.safety_perm_notif)}"
    }
}
