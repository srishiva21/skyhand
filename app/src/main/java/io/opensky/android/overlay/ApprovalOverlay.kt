package io.opensky.android.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.CountDownTimer
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import io.opensky.android.R
import io.opensky.android.accessibility.SkyAccessibilityService
import io.opensky.android.controls.ApprovalOutcome
import io.opensky.android.controls.ApprovalProposal
import io.opensky.android.controls.CostClassifier
import io.opensky.android.controls.RiskKind
import io.opensky.android.design.DesignTokens
import io.opensky.android.design.I18n
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

/**
 * Separate floating Approval Window replicating opensky-main's approval security model (BAR-5 & SECURITY.md):
 * - Separate WindowManager surface so the Dynamic Island bar can NEVER approve its own actions.
 * - Shows action, app, control name / badge number, and exact text with hidden characters revealed.
 * - 400 ms click-jacking guard (Allow button ignored during first 400 ms).
 * - Scroll-to-end lock for long text (>160 chars).
 * - 24-second fail-closed countdown timer (silence = NO).
 * - Voice "Allow" accepted ONLY when `!proposal.requiresPhysicalTap` (paying, deleting, running,
 *   unknown risk, and unnamed taps strictly require a physical tap!).
 */
class ApprovalOverlay(private val context: Context) {
    companion object {
        const val TIMEOUT_MS = 24_000L
        const val CLICK_GUARD_MS = 400L
        private const val LONG_TEXT_THRESHOLD = 160
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null
    private var activeView: View? = null
    private var activeTimer: CountDownTimer? = null
    private var pendingDeferred: CompletableDeferred<ApprovalOutcome>? = null
    @Volatile private var activeProposal: ApprovalProposal? = null
    @Volatile private var readyToAllowAtMs: Long = 0L
    @Volatile private var scrolledToBottom: Boolean = true

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()

    suspend fun requestApproval(proposal: ApprovalProposal): ApprovalOutcome {
        if (!Settings.canDrawOverlays(context)) {
            return ApprovalOutcome.DENIED
        }
        val deferred = CompletableDeferred<ApprovalOutcome>()
        mainHandler.post {
            dismissInternal(ApprovalOutcome.DENIED)
            pendingDeferred = deferred
            activeProposal = proposal
            showWindow(proposal)
        }
        return try {
            deferred.await()
        } catch (e: CancellationException) {
            mainHandler.post {
                if (pendingDeferred === deferred) {
                    dismissInternal(ApprovalOutcome.DENIED)
                }
            }
            throw e
        }
    }

    /**
     * Called by on-device speech engine while an approval sheet is open.
     * Never allows voice approval on pay/delete/run/unknown/unnamed taps!
     */
    fun submitVoiceDecision(spokenWord: String): Boolean {
        val prop = activeProposal ?: return false
        val w = spokenWord.trim().lowercase().replace(Regex("[.!?。]+$"), "")
        val isAllow = w in setOf("allow", "允许", "允許", "허용", "permitir", "अनुमति दें", "izinkan")
        val isDeny = w in setOf(
            "don't allow", "dont allow", "deny", "cancel", "stop", "no",
            "不允许", "不允許", "取消", "停止",
            "no permitir", "não permitir", "अनुमति न दें", "jangan izinkan", "허용 안 함",
            "não", "नहीं", "tidak", "batal", "detener", "parar", "रोकें"
        )
        if (isDeny) {
            mainHandler.post { dismissInternal(ApprovalOutcome.DENIED) }
            return true
        }
        if (isAllow && !prop.requiresPhysicalTap && scrolledToBottom && System.currentTimeMillis() >= readyToAllowAtMs) {
            mainHandler.post { dismissInternal(ApprovalOutcome.ALLOWED_BY_VOICE) }
            return true
        }
        return false
    }

    fun cancelActive() {
        mainHandler.post { dismissInternal(ApprovalOutcome.DENIED) }
    }

    private fun showWindow(proposal: ApprovalProposal) {
        val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        wm = windowManager
        readyToAllowAtMs = System.currentTimeMillis() + CLICK_GUARD_MS

        val cardBg = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(DesignTokens.Color.SURFACE_TOP, DesignTokens.Color.SURFACE_BOTTOM)
        ).apply {
            cornerRadius = dp(DesignTokens.RadiusDp.SHEET).toFloat()
            setStroke(dp(1), DesignTokens.Color.LINE)
        }

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg
            setPadding(dp(20), dp(18), dp(20), dp(18))
            elevation = dp(16).toFloat()
            filterTouchesWhenObscured = true
            isFocusableInTouchMode = true
            setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    dismissInternal(ApprovalOutcome.DENIED)
                    true
                } else false
            }
        }

        val riskKey = when (proposal.risk) {
            RiskKind.PAY -> "ask.pay"
            RiskKind.DELETE -> "ask.delete"
            RiskKind.SEND -> "ask.send"
            RiskKind.RUN -> "ask.run"
            RiskKind.MOVE -> "ask.move"
            RiskKind.AGREE -> "ask.agree"
            RiskKind.RECORD -> "ask.record"
            else -> "ask.unknown"
        }

        val badgeColor = when (proposal.risk) {
            RiskKind.PAY, RiskKind.DELETE, RiskKind.RUN -> DesignTokens.Color.STOP
            RiskKind.SEND, RiskKind.AGREE, RiskKind.MOVE -> DesignTokens.Color.WARN
            else -> DesignTokens.Color.ICE
        }

        val heading = TextView(context).apply {
            text = I18n.tr(riskKey)
            textSize = DesignTokens.TextSizeSp.HEADING
            setTextColor(badgeColor)
            paint.isFakeBoldText = true
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }

        val appLabel = proposal.appPackage?.substringAfterLast('.')?.replaceFirstChar { it.uppercase() } ?: "Current screen"
        val targetDetail = buildString {
            append("App: ").append(appLabel)
            append(" · Action: ").append(proposal.step.action)
            if (proposal.numberBadge != null) append(" (#${proposal.numberBadge})")
            if (!proposal.control?.name.isNullOrBlank()) {
                append("\nTarget: “").append(proposal.control?.name).append("”")
            } else if (proposal.step.x != null && proposal.step.y != null) {
                append("\nPosition: [${proposal.step.x}, ${proposal.step.y}]")
            }
        }

        val detailView = TextView(context).apply {
            text = targetDetail
            textSize = DesignTokens.TextSizeSp.LABEL
            setTextColor(DesignTokens.Color.TEXT_2)
            setPadding(0, dp(8), 0, dp(8))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }

        root.addView(heading)
        root.addView(detailView)

        val allowBtn = Button(context).apply {
            text = I18n.tr("btn.allow")
            isAllCaps = false
            textSize = DesignTokens.TextSizeSp.LABEL
            setTextColor(DesignTokens.Color.ON_LIGHT)
            background = GradientDrawable().apply {
                cornerRadius = dp(DesignTokens.RadiusDp.PILL).toFloat()
                setColor(DesignTokens.Color.PRIMARY)
            }
            alpha = 0.45f
            isEnabled = false
            filterTouchesWhenObscured = true
        }

        val rawQuoted = proposal.quotedText
        scrolledToBottom = rawQuoted == null || rawQuoted.length <= LONG_TEXT_THRESHOLD

        val hintText = TextView(context).apply {
            text = when {
                !scrolledToBottom -> context.getString(R.string.approval_scroll_hint)
                proposal.requiresPhysicalTap -> I18n.tr("ask.hand_required")
                else -> I18n.tr("ask.voice_or_tap")
            }
            textSize = DesignTokens.TextSizeSp.CAPTION
            setTextColor(DesignTokens.Color.TEXT_3)
            setPadding(0, 0, 0, dp(10))
        }

        fun unlockAfterScroll() {
            if (!scrolledToBottom) {
                scrolledToBottom = true
                hintText.text = if (proposal.requiresPhysicalTap) {
                    I18n.tr("ask.hand_required")
                } else {
                    I18n.tr("ask.voice_or_tap")
                }
                if (System.currentTimeMillis() >= readyToAllowAtMs) {
                    allowBtn.isEnabled = true
                    allowBtn.alpha = 1f
                }
            }
        }

        if (!rawQuoted.isNullOrEmpty()) {
            val revealed = CostClassifier.revealHiddenChars(rawQuoted)
            val textView = TextView(context).apply {
                text = revealed
                textSize = DesignTokens.TextSizeSp.CAPTION
                setTextColor(DesignTokens.Color.TEXT)
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }
            val scrollBox = ScrollView(context).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(DesignTokens.RadiusDp.TILE).toFloat()
                    setColor(DesignTokens.Color.WELL)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(if (rawQuoted.length > LONG_TEXT_THRESHOLD) 120 else 72)
                ).apply { bottomMargin = dp(10) }
                addView(textView)
            }
            if (!scrolledToBottom) {
                scrollBox.viewTreeObserver.addOnScrollChangedListener {
                    val child = scrollBox.getChildAt(0) ?: return@addOnScrollChangedListener
                    if (child.bottom <= scrollBox.height + scrollBox.scrollY + dp(8)) {
                        unlockAfterScroll()
                    }
                }
                // Guard against large screens/small fonts where >160 chars fits without overflowing
                scrollBox.post {
                    val child = scrollBox.getChildAt(0) ?: return@post
                    if (child.measuredHeight <= scrollBox.height + dp(2)) {
                        unlockAfterScroll()
                    }
                }
            }
            root.addView(scrollBox)
        }
        root.addView(hintText)

        val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            contentDescription = context.getString(R.string.cd_approval_countdown)
            max = TIMEOUT_MS.toInt()
            this.progress = TIMEOUT_MS.toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(4)
            ).apply { bottomMargin = dp(14) }
        }
        root.addView(progress)

        val denyBtn = Button(context).apply {
            text = I18n.tr("btn.dont_allow")
            isAllCaps = false
            textSize = DesignTokens.TextSizeSp.LABEL
            setTextColor(DesignTokens.Color.TEXT)
            background = GradientDrawable().apply {
                cornerRadius = dp(DesignTokens.RadiusDp.PILL).toFloat()
                setColor(DesignTokens.Color.FILL)
            }
            setOnClickListener {
                SkyAccessibilityService.markOwnUiInteraction()
                dismissInternal(ApprovalOutcome.DENIED)
            }
        }

        allowBtn.setOnClickListener {
            SkyAccessibilityService.markOwnUiInteraction()
            if (scrolledToBottom && System.currentTimeMillis() >= readyToAllowAtMs) {
                dismissInternal(ApprovalOutcome.ALLOWED_BY_TAP)
            }
        }

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            addView(
                denyBtn,
                LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(10) }
            )
            addView(
                allowBtn,
                LinearLayout.LayoutParams(0, dp(48), 1f)
            )
        }
        root.addView(row)

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val widthPx = (context.resources.displayMetrics.widthPixels * 0.90f).toInt()
            .coerceAtMost(dp(380))
        val params = WindowManager.LayoutParams(
            widthPx,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_DIM_BEHIND,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
            dimAmount = 0.45f
        }

        try {
            windowManager.addView(root, params)
            activeView = root
            root.requestFocus()
        } catch (_: Exception) {
            dismissInternal(ApprovalOutcome.DENIED)
            return
        }

        // Enable Allow after 400ms click-jacking guard (if scrolled)
        mainHandler.postDelayed({
            if (activeView === root && scrolledToBottom) {
                allowBtn.isEnabled = true
                allowBtn.alpha = 1f
            }
        }, CLICK_GUARD_MS)

        // 24-second fail-closed countdown
        activeTimer = object : CountDownTimer(TIMEOUT_MS, 100L) {
            override fun onTick(millisUntilFinished: Long) {
                progress.progress = millisUntilFinished.toInt()
            }

            override fun onFinish() {
                dismissInternal(ApprovalOutcome.TIMED_OUT)
            }
        }.start()
    }

    private fun dismissInternal(outcome: ApprovalOutcome) {
        activeTimer?.cancel()
        activeTimer = null
        activeView?.let { v ->
            try { wm?.removeView(v) } catch (_: Exception) {}
        }
        activeView = null
        activeProposal = null
        val d = pendingDeferred
        pendingDeferred = null
        d?.complete(outcome)
    }
}
