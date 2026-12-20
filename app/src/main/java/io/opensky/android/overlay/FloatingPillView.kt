package io.opensky.android.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import io.opensky.android.R
import io.opensky.android.accessibility.SkyAccessibilityService
import io.opensky.android.core.BarMode
import io.opensky.android.core.EngineUiState
import io.opensky.android.design.DesignTokens
import kotlin.math.abs

/**
 * Floating Night-Sky Dynamic Island view builder with >=48dp accessible touch targets,
 * haptic feedback, TalkBack contentDescriptions, and first-run tip banner.
 */
class FloatingPillView(
    private val context: Context,
    private val windowManager: WindowManager,
    val params: WindowManager.LayoutParams,
    showFirstRunTip: Boolean,
    onDismissFirstRunTip: () -> Unit,
    onMicClick: () -> Unit,
    onStopClick: () -> Unit,
    onTapBody: () -> Unit,
    onSubmitQuickCommand: (String) -> Unit
) {
    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()

    val rootContainer: LinearLayout
    private val statusDot: View
    private val waveView: WaveView
    private val statusText: TextView
    private val micButton: TextView
    private val drawerLayout: LinearLayout
    private val replyTextView: TextView
    private val tipTextView: TextView
    private val quickInput: EditText
    private var drawerExpanded = false

    init {
        val surfaceBg = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(DesignTokens.Color.SURFACE_TOP, DesignTokens.Color.SURFACE_BOTTOM)
        ).apply {
            cornerRadius = dp(DesignTokens.RadiusDp.SHEET).toFloat()
            setStroke(dp(1), DesignTokens.Color.LINE)
        }

        rootContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = surfaceBg
            setPaddingRelative(dp(12), dp(6), dp(10), dp(6))
            elevation = dp(12).toFloat()
        }

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        statusDot = View(context).apply {
            contentDescription = context.getString(R.string.cd_status_indicator)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(DesignTokens.Color.ICE)
            }
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(8) }
        }

        waveView = WaveView(context).apply {
            contentDescription = context.getString(R.string.cd_voice_waveform)
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(22)).apply { marginEnd = dp(8) }
        }

        statusText = TextView(context).apply {
            text = context.getString(R.string.pill_ready)
            textSize = DesignTokens.TextSizeSp.CAPTION
            setTextColor(DesignTokens.Color.TEXT)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(156)
            minimumHeight = dp(48)
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6) }
        }

        micButton = TextView(context).apply {
            text = context.getString(R.string.pill_mic)
            contentDescription = context.getString(R.string.cd_toggle_mic)
            textSize = DesignTokens.TextSizeSp.CAPTION
            gravity = Gravity.CENTER
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            setTextColor(DesignTokens.Color.ON_LIGHT)
            setPaddingRelative(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(DesignTokens.RadiusDp.PILL).toFloat()
                setColor(DesignTokens.Color.ICE)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(4) }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                SkyAccessibilityService.markOwnUiInteraction()
                onMicClick()
            }
        }

        val expandBtn = TextView(context).apply {
            text = "⌨"
            contentDescription = context.getString(R.string.cd_toggle_keyboard)
            textSize = DesignTokens.TextSizeSp.LABEL
            gravity = Gravity.CENTER
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            setTextColor(DesignTokens.Color.TEXT_2)
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(4) }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                SkyAccessibilityService.markOwnUiInteraction()
                toggleDrawer()
            }
        }

        val stopBtn = TextView(context).apply {
            text = "■"
            contentDescription = context.getString(R.string.cd_stop_button)
            textSize = DesignTokens.TextSizeSp.CAPTION
            gravity = Gravity.CENTER
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            setTextColor(DesignTokens.Color.ON_LIGHT)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(DesignTokens.Color.PRIMARY)
            }
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                SkyAccessibilityService.markOwnUiInteraction()
                onStopClick()
            }
        }

        topRow.addView(statusDot)
        topRow.addView(waveView)
        topRow.addView(statusText)
        topRow.addView(micButton)
        topRow.addView(expandBtn)
        topRow.addView(stopBtn)
        rootContainer.addView(topRow)

        drawerLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (showFirstRunTip) View.VISIBLE else View.GONE
            setPaddingRelative(0, dp(6), 0, dp(2))
        }

        tipTextView = TextView(context).apply {
            text = context.getString(R.string.pill_first_tip)
            textSize = DesignTokens.TextSizeSp.CAPTION
            setTextColor(DesignTokens.Color.ICE)
            maxWidth = dp(280)
            setPaddingRelative(dp(4), 0, dp(4), dp(4))
            visibility = if (showFirstRunTip) View.VISIBLE else View.GONE
            setOnClickListener {
                visibility = View.GONE
                onDismissFirstRunTip()
                if (!drawerExpanded && replyTextView.visibility != View.VISIBLE) {
                    drawerLayout.visibility = View.GONE
                }
            }
        }

        replyTextView = TextView(context).apply {
            textSize = DesignTokens.TextSizeSp.CAPTION
            setTextColor(DesignTokens.Color.TEXT_2)
            maxLines = 4
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(280)
            setPaddingRelative(dp(4), 0, dp(4), dp(6))
            visibility = View.GONE
        }

        quickInput = EditText(context).apply {
            hint = context.getString(R.string.pill_quick_hint)
            textSize = DesignTokens.TextSizeSp.CAPTION
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_SEND
            setTextColor(DesignTokens.Color.TEXT)
            setHintTextColor(DesignTokens.Color.TEXT_3)
            visibility = View.GONE
            minimumHeight = dp(48)
            background = GradientDrawable().apply {
                cornerRadius = dp(DesignTokens.RadiusDp.TILE).toFloat()
                setColor(DesignTokens.Color.WELL)
            }
            setPaddingRelative(dp(12), dp(10), dp(12), dp(10))
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                    val cmd = text.toString().trim()
                    if (cmd.isNotEmpty()) {
                        setText("")
                        toggleDrawer(forceOpen = false)
                        onSubmitQuickCommand(cmd)
                    }
                    true
                } else false
            }
        }

        drawerLayout.addView(tipTextView)
        drawerLayout.addView(replyTextView)
        drawerLayout.addView(quickInput)
        rootContainer.addView(drawerLayout)

        attachDragGesture(onTapBody)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragGesture(onTapBody: () -> Unit) {
        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        statusText.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    SkyAccessibilityService.markOwnUiInteraction()
                    startX = params.x
                    startY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > dp(4) || abs(dy) > dp(4)) moved = true
                    val maxHalfW = (context.resources.displayMetrics.widthPixels / 2).coerceAtLeast(dp(60))
                    val maxY = (context.resources.displayMetrics.heightPixels - dp(80)).coerceAtLeast(dp(8))
                    params.x = (startX + dx).coerceIn(-maxHalfW, maxHalfW)
                    params.y = (startY + dy).coerceIn(dp(8), maxY)
                    try { windowManager.updateViewLayout(rootContainer, params) } catch (_: Exception) {}
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) onTapBody()
                    true
                }
                else -> false
            }
        }
    }

    fun toggleDrawer(forceOpen: Boolean? = null) {
        val next = forceOpen ?: !drawerExpanded
        drawerExpanded = next
        quickInput.visibility = if (next) View.VISIBLE else View.GONE
        val hasExtra = replyTextView.visibility == View.VISIBLE || tipTextView.visibility == View.VISIBLE
        drawerLayout.visibility = if (next || hasExtra) View.VISIBLE else View.GONE
        if (next) {
            params.flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            params.width = (context.resources.displayMetrics.widthPixels * 0.90f).toInt().coerceAtMost(dp(360))
        } else {
            params.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            params.width = WindowManager.LayoutParams.WRAP_CONTENT
        }
        try { windowManager.updateViewLayout(rootContainer, params) } catch (_: Exception) {}
        if (next) quickInput.requestFocus()
    }

    fun clampToScreen() {
        val w = context.resources.displayMetrics.widthPixels
        val h = context.resources.displayMetrics.heightPixels
        params.x = params.x.coerceIn(-(w / 2), w / 2)
        params.y = params.y.coerceIn(dp(8), (h - dp(80)).coerceAtLeast(dp(8)))
        try { windowManager.updateViewLayout(rootContainer, params) } catch (_: Exception) {}
    }

    fun render(st: EngineUiState) {
        statusText.text = if (st.partialTranscript.isNotBlank() && st.mode == BarMode.LISTENING) {
            st.partialTranscript
        } else st.statusLine

        val dotColor = when (st.mode) {
            BarMode.LISTENING -> DesignTokens.Color.ICE
            BarMode.DONE -> DesignTokens.Color.OK
            BarMode.WORKING, BarMode.CONNECTING -> DesignTokens.Color.SKY
            BarMode.ASKING, BarMode.PAUSED -> DesignTokens.Color.WARN
            BarMode.ERROR -> DesignTokens.Color.STOP
            else -> DesignTokens.Color.OUTLINE
        }
        (statusDot.background as? GradientDrawable)?.setColor(dotColor)
        waveView.setVoiceState(st.micActive && st.mode == BarMode.LISTENING, st.voiceLevel)

        micButton.text = if (st.micActive) {
            if (st.isLiveMode) context.getString(R.string.pill_mic_live) else context.getString(R.string.pill_mic_on)
        } else context.getString(R.string.pill_mic)
        (micButton.background as? GradientDrawable)?.setColor(
            if (st.micActive) DesignTokens.Color.OK else DesignTokens.Color.FILL
        )
        micButton.setTextColor(if (st.micActive) DesignTokens.Color.ON_LIGHT else DesignTokens.Color.TEXT)

        if (st.lastReply.isNotBlank() && st.mode == BarMode.REPLY) {
            replyTextView.text = st.lastReply
            replyTextView.visibility = View.VISIBLE
            quickInput.visibility = if (drawerExpanded) View.VISIBLE else View.GONE
            drawerLayout.visibility = View.VISIBLE
        } else if (!drawerExpanded) {
            replyTextView.visibility = View.GONE
            quickInput.visibility = View.GONE
            if (tipTextView.visibility != View.VISIBLE) drawerLayout.visibility = View.GONE
        }
    }
}
