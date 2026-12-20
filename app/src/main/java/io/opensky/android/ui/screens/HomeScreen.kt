package io.opensky.android.ui.screens

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import io.opensky.android.R
import io.opensky.android.core.BarMode
import io.opensky.android.core.EngineUiState
import io.opensky.android.core.OpenSkyEngine
import io.opensky.android.design.DesignTokens
import io.opensky.android.overlay.WaveView
import io.opensky.android.ui.UiKit
import io.opensky.android.ui.UiKit.dp

/**
 * Tab 0 — Home Screen:
 * - Honest live summary ("Who hears you"), animated WaveView, Start/Stop & Mic toggle
 * - Actionable Fix banners if Overlay or Accessibility permission is off
 * - 3 One-Tap Hero Starter Cards ("Scroll down", "Number every button", "Set alarm 07:30")
 * - Quick command bar & live activity transcript
 */
class HomeScreen(
    private val context: Context,
    private val engine: OpenSkyEngine,
    private val hasMicPermission: () -> Boolean,
    private val requestMicPermission: () -> Unit,
    private val hasOverlayPermission: () -> Boolean,
    private val openOverlaySettings: () -> Unit,
    private val hasAccessibilityPermission: () -> Boolean,
    private val openAccessibilitySettings: () -> Unit,
    private val onStartStop: () -> Unit
) {
    private var overlayBanner: View? = null
    private var accBanner: View? = null
    private var whoHearsText: TextView? = null
    private var waveView: WaveView? = null
    private var statusLineText: TextView? = null
    private var primaryButton: Button? = null
    private var logText: TextView? = null
    private var lastVoiceLevel: Float = 0f

    fun renderInto(slot: LinearLayout) {
        val cfg = engine.configStore.get()
        val st = engine.uiState.value

        overlayBanner = UiKit.fixBanner(
            context = context,
            message = context.getString(R.string.home_fix_overlay_msg),
            fixLabel = context.getString(R.string.btn_fix_now),
            onFix = openOverlaySettings
        ).also { slot.addView(it) }

        accBanner = UiKit.fixBanner(
            context = context,
            message = context.getString(R.string.home_fix_acc_msg),
            fixLabel = context.getString(R.string.btn_fix_now),
            onFix = openAccessibilitySettings
        ).also { slot.addView(it) }

        refreshPermissions()

        val statusCard = UiKit.card(context)
        val summary = UiKit.caption(
            context,
            context.getString(R.string.home_summary_fmt, cfg.provider.serviceName, cfg.activeModel(), cfg.whoHearsYou(), cfg.reviewMode.wire),
            DesignTokens.Color.ICE
        )
        whoHearsText = summary
        statusCard.addView(summary)

        val wave = WaveView(context).apply {
            contentDescription = context.getString(R.string.cd_voice_waveform)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, context.dp(36)
            ).apply { topMargin = context.dp(8); bottomMargin = context.dp(8) }
        }
        waveView = wave
        statusCard.addView(wave)

        val statusLine = TextView(context).apply {
            text = st.statusLine
            textSize = DesignTokens.TextSizeSp.BODY
            setTextColor(DesignTokens.Color.TEXT)
            paint.isFakeBoldText = true
        }
        statusLineText = statusLine
        statusCard.addView(statusLine)

        val startBtn = UiKit.primaryButton(context, context.getString(R.string.home_btn_start)) {
            onStartStop()
        }
        primaryButton = startBtn
        statusCard.addView(startBtn)

        statusCard.addView(UiKit.secondaryButton(context, context.getString(R.string.home_btn_mic)) {
            if (!hasMicPermission()) requestMicPermission() else engine.toggleMic()
        })
        slot.addView(statusCard)

        // 3 One-Tap Hero Starter Cards
        val startersCard = UiKit.card(context)
        startersCard.addView(UiKit.heading(context, context.getString(R.string.home_starters_title)))
        startersCard.addView(UiKit.secondaryButton(context, context.getString(R.string.home_starter_1)) {
            engine.submitTextCommand("scroll down")
        })
        startersCard.addView(UiKit.secondaryButton(context, context.getString(R.string.home_starter_2)) {
            engine.submitTextCommand("show numbers")
        })
        startersCard.addView(UiKit.secondaryButton(context, context.getString(R.string.home_starter_3)) {
            engine.submitTextCommand("set alarm 07:30")
        })
        slot.addView(startersCard)

        // Command input card
        val cmdCard = UiKit.card(context)
        cmdCard.addView(UiKit.heading(context, context.getString(R.string.home_cmd_title)))
        cmdCard.addView(UiKit.caption(context, context.getString(R.string.home_cmd_caption)))
        val cmdInput = UiKit.inputField(context, context.getString(R.string.home_cmd_hint))
        cmdCard.addView(cmdInput)
        cmdCard.addView(UiKit.accentButton(context, context.getString(R.string.home_cmd_run)) {
            val txt = cmdInput.text.toString().trim()
            if (txt.isNotEmpty()) {
                cmdInput.setText("")
                engine.submitTextCommand(txt)
            }
        })
        slot.addView(cmdCard)

        // Live recent activity card
        val logCard = UiKit.card(context)
        logCard.addView(UiKit.heading(context, context.getString(R.string.home_log_title)))
        val logView = TextView(context).apply {
            textSize = DesignTokens.TextSizeSp.CAPTION
            setTextColor(DesignTokens.Color.TEXT_2)
            text = st.recentLog.ifEmpty { listOf(context.getString(R.string.home_log_empty)) }.joinToString("\n")
        }
        logText = logView
        logCard.addView(logView)
        slot.addView(logCard)

        bindLiveState(st)
    }

    fun refreshPermissions() {
        overlayBanner?.visibility = if (hasOverlayPermission()) View.GONE else View.VISIBLE
        accBanner?.visibility = if (hasAccessibilityPermission()) View.GONE else View.VISIBLE
    }

    fun updateVoiceLevel(active: Boolean, level: Float) {
        lastVoiceLevel = if (active) level else 0f
        waveView?.setVoiceState(active, lastVoiceLevel)
    }

    fun bindLiveState(st: EngineUiState) {
        val cfg = engine.configStore.get()
        whoHearsText?.text = context.getString(
            R.string.home_summary_fmt,
            cfg.provider.serviceName,
            cfg.activeModel(),
            cfg.whoHearsYou(),
            cfg.reviewMode.wire
        )
        statusLineText?.text = if (st.partialTranscript.isNotBlank() && st.mode == BarMode.LISTENING) {
            context.getString(R.string.home_hearing_fmt, st.partialTranscript)
        } else st.statusLine

        val listening = st.micActive && st.mode == BarMode.LISTENING
        waveView?.setVoiceState(listening, if (listening) lastVoiceLevel else 0f)
        primaryButton?.let { btn ->
            if (st.running) {
                btn.text = context.getString(R.string.home_btn_stop)
                (btn.background as? GradientDrawable)?.setColor(DesignTokens.Color.STOP)
            } else {
                btn.text = context.getString(R.string.home_btn_start)
                (btn.background as? GradientDrawable)?.setColor(DesignTokens.Color.PRIMARY)
            }
            btn.setTextColor(DesignTokens.Color.ON_LIGHT)
        }
        logText?.text = st.recentLog.ifEmpty { listOf(context.getString(R.string.home_log_empty)) }.joinToString("\n")
    }
}
