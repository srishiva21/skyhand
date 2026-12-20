package io.opensky.android.ui

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.opensky.android.R
import io.opensky.android.commands.ActionStep
import io.opensky.android.commands.CommandParser
import io.opensky.android.controls.CostClassifier
import io.opensky.android.core.OpenSkyEngine
import io.opensky.android.design.DesignTokens
import io.opensky.android.design.I18n
import io.opensky.android.overlay.WaveView
import io.opensky.android.providers.ConnectionTester
import io.opensky.android.ui.UiKit.dp
import io.opensky.android.voice.OnDeviceSpeechEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 6-step guided onboarding flow designed to take a new user from install to their first command
 * in under 3 minutes, with every step skippable and zero data sent before choice.
 */
class SetupWizardView(
    private val context: Context,
    private val engine: OpenSkyEngine,
    private val scope: CoroutineScope,
    private val actions: HostActions,
    private val tester: ConnectionTester = ConnectionTester()
) {
    interface HostActions {
        fun hasMicPermission(): Boolean
        fun requestMicPermission()
        fun hasOverlayPermission(): Boolean
        fun openOverlaySettings()
        fun hasAccessibilityPermission(): Boolean
        fun openAccessibilitySettings()
        fun hasScreenVision(): Boolean
        fun requestScreenVision()
        fun hasBatteryUnrestricted(): Boolean
        fun openBatterySettings()
        fun openAppInfoSettings()
        fun onSetupFinished(startImmediately: Boolean)
    }

    private var step: Int = engine.configStore.get().setupStep.coerceIn(0, 5)
    private val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private var voiceTrialPassed = false
    private var lastMicGranted = actions.hasMicPermission()
    private var voiceLevelJob: Job? = null

    fun view(): View { render(); return root }
    fun refresh() = render()

    /** Refreshes permission-only steps on onResume without wiping Step 3 AI key/server inputs. */
    fun refreshPermissionsOnly() {
        when (step) {
            1 -> {
                val nowMic = actions.hasMicPermission()
                if (nowMic != lastMicGranted) {
                    lastMicGranted = nowMic
                    render()
                }
            }
            3 -> render()
        }
    }

    fun cancelTrials() {
        voiceLevelJob?.cancel()
        voiceLevelJob = null
        try { engine.onDeviceSpeech.stop() } catch (_: Exception) {}
    }

    private fun goToStep(next: Int) {
        cancelTrials()
        step = next.coerceIn(0, 5)
        engine.configStore.updateSettings { it.copy(setupStep = step) }
        render()
    }

    private fun render() {
        root.removeAllViews()
        root.addView(
            UiKit.caption(
                context,
                context.getString(R.string.setup_step_fmt, step + 1),
                DesignTokens.Color.ICE
            ).apply { setPaddingRelative(0, 0, 0, context.dp(10)) }
        )
        when (step) {
            0 -> renderWelcome()
            1 -> renderMicrophoneTrial()
            2 -> root.addView(
                SetupAiStepView(
                    context = context,
                    engine = engine,
                    scope = scope,
                    tester = tester,
                    onConnected = { goToStep(3) },
                    onBack = { goToStep(1) }
                ).build()
            )
            3 -> renderPermissions()
            4 -> renderPractice()
            5 -> renderReady()
        }
    }

    private fun renderWelcome() {
        val card = UiKit.card(context)
        card.addView(TextView(context).apply {
            text = I18n.tr("setup.welcome.title")
            textSize = DesignTokens.TextSizeSp.DISPLAY
            setTextColor(DesignTokens.Color.TEXT)
            paint.isFakeBoldText = true
        })
        card.addView(UiKit.caption(context, I18n.tr("setup.welcome.lead")).apply {
            setPaddingRelative(0, context.dp(8), 0, context.dp(12))
        })

        val samples = listOf(
            context.getString(R.string.home_starter_1),
            context.getString(R.string.home_starter_2),
            context.getString(R.string.home_starter_3)
        )
        for (s in samples) {
            card.addView(UiKit.caption(context, "• $s", DesignTokens.Color.TEXT).apply {
                setPaddingRelative(context.dp(4), context.dp(4), 0, context.dp(4))
            })
        }

        card.addView(UiKit.caption(
            context,
            context.getString(R.string.setup_nothing_sent),
            DesignTokens.Color.TEXT_3
        ).apply { setPaddingRelative(0, context.dp(12), 0, context.dp(4)) })

        card.addView(UiKit.primaryButton(context, context.getString(R.string.setup_get_started)) { goToStep(1) })
        card.addView(UiKit.secondaryButton(context, context.getString(R.string.setup_skip_all)) {
            finishSetup(startImmediately = false)
        })
        root.addView(card)
    }

    private fun renderMicrophoneTrial() {
        val card = UiKit.card(context)
        card.addView(UiKit.heading(context, I18n.tr("setup.mic.title")))
        card.addView(UiKit.caption(context, I18n.tr("setup.mic.lead")).apply {
            setPaddingRelative(0, context.dp(4), 0, context.dp(10))
        })

        val hasMic = actions.hasMicPermission()
        lastMicGranted = hasMic
        val trialStatus = UiKit.caption(
            context,
            if (voiceTrialPassed) "✓ Heard “Scroll down” — local voice is ready."
            else context.getString(R.string.setup_mic_try),
            if (voiceTrialPassed) DesignTokens.Color.OK else DesignTokens.Color.ICE
        )
        card.addView(trialStatus)

        val wave = WaveView(context).apply {
            contentDescription = context.getString(R.string.cd_voice_waveform)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, context.dp(34)
            ).apply { topMargin = context.dp(8); bottomMargin = context.dp(8) }
        }
        card.addView(wave)

        @SuppressLint("ClickableViewAccessibility")
        val demoList = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, context.dp(104)
            ).apply { bottomMargin = context.dp(10) }
            setBackgroundColor(DesignTokens.Color.WELL)
            setOnTouchListener { v, ev ->
                if (ev.action == MotionEvent.ACTION_DOWN || ev.action == MotionEvent.ACTION_MOVE) {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                }
                false
            }
            val inner = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPaddingRelative(context.dp(12), context.dp(10), context.dp(12), context.dp(10))
            }
            for (i in 1..10) {
                inner.addView(UiKit.caption(context, "Practice row $i", DesignTokens.Color.TEXT).apply {
                    setPaddingRelative(0, context.dp(5), 0, context.dp(5))
                })
            }
            addView(inner)
        }
        card.addView(demoList)

        if (!hasMic) {
            card.addView(UiKit.primaryButton(context, context.getString(R.string.setup_mic_enable)) {
                actions.requestMicPermission()
            })
        } else {
            card.addView(UiKit.accentButton(context, context.getString(R.string.setup_mic_try)) {
                if (engine.uiState.value.running) engine.stopSession()
                voiceLevelJob?.cancel()
                voiceLevelJob = scope.launch(Dispatchers.Main) {
                    engine.onDeviceSpeech.voiceLevel.collect { lvl ->
                        wave.setVoiceState(engine.onDeviceSpeech.isListening, lvl)
                    }
                }
                trialStatus.text = I18n.tr("status.listening")
                engine.onDeviceSpeech.start(
                    language = "auto",
                    continuous = false,
                    isFastComplete = { p -> CommandParser.parseLocal(p)?.action == "scroll" },
                    listener = object : OnDeviceSpeechEngine.Listener {
                        override fun onReady() = wave.setVoiceState(true, 0.25f)
                        override fun onPartial(text: String) {
                            trialStatus.text = context.getString(R.string.home_hearing_fmt, text)
                        }
                        override fun onFinal(text: String) {
                            voiceLevelJob?.cancel(); voiceLevelJob = null
                            wave.setVoiceState(false, 0f)
                            if (CommandParser.parseLocal(text)?.action == "scroll") {
                                demoList.smoothScrollBy(0, context.dp(150))
                                voiceTrialPassed = true
                                trialStatus.setTextColor(DesignTokens.Color.OK)
                                trialStatus.text = "✓ Scrolled locally."
                            } else trialStatus.text = "Heard “$text”. Try “Scroll down”."
                        }
                        override fun onMissed() {
                            voiceLevelJob?.cancel(); voiceLevelJob = null
                            wave.setVoiceState(false, 0f)
                        }
                        override fun onError(message: String) {
                            voiceLevelJob?.cancel(); voiceLevelJob = null
                            wave.setVoiceState(false, 0f); trialStatus.text = message
                        }
                    }
                )
            })
            card.addView(UiKit.primaryButton(context, context.getString(R.string.btn_continue)) { goToStep(2) })
        }

        card.addView(UiKit.secondaryButton(context, context.getString(R.string.setup_mic_skip)) { goToStep(2) })
        card.addView(UiKit.secondaryButton(context, context.getString(R.string.btn_back)) { goToStep(0) })
        root.addView(card)
    }

    private fun renderPermissions() {
        val card = UiKit.card(context)
        card.addView(UiKit.heading(context, I18n.tr("setup.access.title")))
        card.addView(UiKit.caption(context, I18n.tr("setup.access.lead")).apply {
            setPaddingRelative(0, context.dp(4), 0, context.dp(10))
        })

        fun badge(ok: Boolean, optional: Boolean = false) = if (ok) "✅" else if (optional) "○" else "!"

        card.addView(UiKit.secondaryButton(
            context, "${badge(actions.hasOverlayPermission())}  ${context.getString(R.string.safety_perm_overlay)}"
        ) { actions.openOverlaySettings() })

        card.addView(UiKit.secondaryButton(
            context, "${badge(actions.hasAccessibilityPermission())}  ${context.getString(R.string.safety_perm_acc)}"
        ) { actions.openAccessibilitySettings() })

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !actions.hasAccessibilityPermission()) {
            card.addView(UiKit.secondaryButton(context, "🔓  ${context.getString(R.string.safety_perm_restricted)}") {
                actions.openAppInfoSettings()
            })
        }

        card.addView(UiKit.secondaryButton(
            context, "${badge(actions.hasScreenVision(), true)}  ${context.getString(R.string.safety_perm_screen)}"
        ) { actions.requestScreenVision() })

        card.addView(UiKit.secondaryButton(
            context, "${badge(actions.hasBatteryUnrestricted(), true)}  ${context.getString(R.string.safety_perm_battery)}"
        ) { actions.openBatterySettings() })

        card.addView(UiKit.primaryButton(context, context.getString(R.string.btn_continue)) { goToStep(4) })
        card.addView(UiKit.secondaryButton(context, context.getString(R.string.btn_back)) { goToStep(2) })
        root.addView(card)
    }

    private fun renderPractice() {
        val card = UiKit.card(context)
        card.addView(UiKit.heading(context, I18n.tr("setup.practice.title")))
        val feedback = UiKit.caption(context, "", DesignTokens.Color.ICE)
        card.addView(feedback)

        card.addView(UiKit.secondaryButton(context, "1. Point out a button · “label Hello Skyhand”") {
            val parsed = CommandParser.parseLocal("label Hello Skyhand")
            feedback.setTextColor(DesignTokens.Color.OK)
            feedback.text = "✓ Instant local marker → ${parsed?.text}"
        })
        card.addView(UiKit.secondaryButton(context, "2. Hands-free scroll · “scroll down a little”") {
            val parsed = CommandParser.parseLocal("scroll down a little")
            feedback.setTextColor(DesignTokens.Color.OK)
            feedback.text = "✓ Instant local scroll (${parsed?.dy} px)"
        })
        card.addView(UiKit.secondaryButton(context, "3. Safety check · “Pay now” button") {
            val step = ActionStep("click", x = 500, y = 500, text = "Pay now")
            val risk = CostClassifier.classify(step)
            val hand = CostClassifier.needsPhysicalTap(step, risk, null)
            feedback.setTextColor(DesignTokens.Color.WARN)
            feedback.text = if (hand) "✓ Flagged as payment — physical finger tap required."
            else "✓ Flagged as payment."
        })

        card.addView(UiKit.primaryButton(context, context.getString(R.string.btn_continue)) { goToStep(5) })
        card.addView(UiKit.secondaryButton(context, context.getString(R.string.btn_back)) { goToStep(3) })
        root.addView(card)
    }

    private fun renderReady() {
        val cfg = engine.configStore.get()
        val card = UiKit.card(context)
        card.addView(TextView(context).apply {
            text = I18n.tr("setup.ready.title")
            textSize = DesignTokens.TextSizeSp.DISPLAY
            setTextColor(DesignTokens.Color.OK)
            paint.isFakeBoldText = true
        })
        card.addView(UiKit.caption(
            context,
            context.getString(R.string.home_summary_fmt, cfg.provider.serviceName, cfg.activeModel(), cfg.whoHearsYou(), cfg.reviewMode.wire),
            DesignTokens.Color.TEXT
        ).apply { setPaddingRelative(0, context.dp(10), 0, context.dp(14)) })

        card.addView(UiKit.primaryButton(context, context.getString(R.string.setup_finish_start)) { finishSetup(true) })
        card.addView(UiKit.secondaryButton(context, context.getString(R.string.setup_finish_settings)) { finishSetup(false) })
        root.addView(card)
    }

    private fun finishSetup(startImmediately: Boolean) {
        cancelTrials()
        engine.configStore.updateSettings { it.copy(setupDone = true, setupStep = 5) }
        actions.onSetupFinished(startImmediately)
    }
}
