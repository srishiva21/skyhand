package io.opensky.android.controls

import io.opensky.android.commands.ActionStep
import kotlinx.coroutines.delay
import kotlin.math.abs

/**
 * Port of opensky-main/app/controls/guard.js for Android:
 * - Pre-action checks: self-overlay exclusion, duplicate no-op blocking, foreground app verification,
 *   local risk classification + user approval request (including remembered typed text for Send),
 *   and pre-tap target patch visual match.
 * - Post-action checks: verifies visual change or control state toggle (checkbox/switch/tab),
 *   prevents blind auto-retries, and signals whether subsequent batch steps should pause.
 */
data class ApprovalProposal(
    val step: ActionStep,
    val control: ControlMap.UiControl?,
    val risk: RiskKind?,
    val appPackage: String?,
    val quotedText: String?,
    val requiresPhysicalTap: Boolean,
    val numberBadge: Int? = null
)

enum class ApprovalOutcome {
    ALLOWED_BY_TAP,
    ALLOWED_BY_VOICE,
    DENIED,
    TIMED_OUT
}

class ActionGuard(
    private val reviewModeProvider: () -> ReviewMode,
    private val foregroundPackageProvider: () -> String?,
    private val readThumb: suspend () -> ScreenThumb?,
    private val snapshotControls: suspend () -> List<ControlMap.UiControl>,
    private val approve: suspend (ApprovalProposal) -> ApprovalOutcome,
    private val overlayRectProvider: () -> FrameDiffer.NormArea? = { null },
    private val userTouchTimestampProvider: () -> Long = { 0L },
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val refreshThumbAfterApproval: (suspend () -> ScreenThumb?)? = null
) {
    data class Observation(
        val thumb: ScreenThumb?,
        val packageName: String?,
        val controls: List<ControlMap.UiControl>,
        val userTouchBaselineMs: Long = 0L
    )

    data class TypedRecord(
        val packageName: String,
        val text: String,
        val atMs: Long
    )

    data class PreCheckResult(
        val control: ControlMap.UiControl?,
        val thumbBefore: ScreenThumb?,
        val expectedNextState: Boolean?,
        val approvedBy: ApprovalOutcome?
    )

    data class PostCheckResult(
        val changed: Boolean,
        val warningNote: String? = null
    )

    @Volatile
    var currentObservation: Observation? = null
        private set

    @Volatile
    private var lastNoOpSignature: String? = null

    @Volatile
    private var lastNoOpPoint: Pair<Int, Int>? = null

    @Volatile
    private var lastTyped: TypedRecord? = null

    @Volatile
    private var typedMultipleTimes: Boolean = false

    fun reset() {
        currentObservation = null
        lastNoOpSignature = null
        lastNoOpPoint = null
        lastTyped = null
        typedMultipleTimes = false
    }

    fun invalidateTypedOnWindowChange() {
        lastTyped = null
        typedMultipleTimes = false
    }

    fun recordTyped(text: String) {
        val pkg = foregroundPackageProvider()
        val again = typedMultipleTimes
        typedMultipleTimes = true
        lastTyped = if (!pkg.isNullOrBlank() && !again) {
            TypedRecord(pkg, text, nowMs())
        } else {
            null
        }
    }

    private fun quotedTypedFor(pkg: String?): String? {
        val rec = lastTyped ?: return null
        if (pkg.isNullOrBlank() || rec.packageName != pkg) return null
        if (nowMs() - rec.atMs >= 300_000L) return null
        return rec.text
    }

    suspend fun observe(shareControls: Boolean): String {
        val thumb = readThumb()
        val pkg = foregroundPackageProvider()
        val controls = snapshotControls()
        currentObservation = Observation(thumb, pkg, controls, userTouchTimestampProvider())
        return if (shareControls) ControlMap.hints(controls) else ""
    }

    private fun signature(step: ActionStep, control: ControlMap.UiControl?): String {
        return when {
            step.isClickLike() && control != null -> "${step.action}:${control.window}:${control.nativeId}"
            step.isClickLike() -> "${step.action}:${step.x}:${step.y}:${step.text ?: step.id}"
            step.action == "scroll" -> "scroll:${step.dy}"
            else -> "${step.action}:${step.text}"
        }
    }

    private fun expectedToggleState(step: ActionStep, control: ControlMap.UiControl?): Boolean? {
        if (step.action != "click" && step.action != "click_id") return null
        val state = control?.state ?: return null
        return when (control.role) {
            "radio", "tab" -> true
            "checkbox", "switch", "menuitem" -> !state
            else -> null
        }
    }

    private fun isInsideOverlay(nx: Int, ny: Int): Boolean {
        val rect = overlayRectProvider() ?: return false
        return nx >= rect.x && nx <= rect.x + rect.w && ny >= rect.y && ny <= rect.y + rect.h
    }

    suspend fun before(
        step: ActionStep,
        forceReview: Boolean = false,
        pinnedControl: ControlMap.UiControl? = null
    ): PreCheckResult {
        val obs = currentObservation
        val controls = obs?.controls ?: emptyList()

        // Resolve target control for click_id, type with id, tap_text, or click coordinates
        val control: ControlMap.UiControl? = pinnedControl ?: when {
            (step.action == "click_id" || step.action == "type") && step.id != null ->
                controls.firstOrNull { it.indexId == step.id }
            step.action == "tap_text" && !step.text.isNullOrBlank() -> {
                val pool = controls.ifEmpty { snapshotControls() }
                val needle = step.text.trim().lowercase()
                val exact = pool.filter { it.name.trim().lowercase() == needle }
                if (exact.size > 1) {
                    throw IllegalStateException("Paused · Multiple buttons match “${step.text}”. Use coordinates or button numbers.")
                }
                exact.singleOrNull()
            }
            step.isClickLike() && step.x != null && step.y != null ->
                ControlMap.hit(controls, step.x, step.y)
            else -> null
        }

        // Self-tap protection: never let the model tap Skyhand's own overlay pill or Stop button
        val tapX = control?.x ?: step.x
        val tapY = control?.y ?: step.y
        if (step.isClickLike() && tapX != null && tapY != null && isInsideOverlay(tapX, tapY)) {
            throw IllegalStateException("Paused · Blocked tap inside Skyhand’s own overlay.")
        }

        // Duplicate failed action protection (ACT-1: never silently repeat an unverified click)
        if (step.isMutating()) {
            val sig = signature(step, control)
            if (sig == lastNoOpSignature) {
                throw IllegalStateException("Paused · That action had no visible effect.")
            }
            if (step.isClickLike() && tapX != null && tapY != null) {
                val prevPt = lastNoOpPoint
                if (prevPt != null && abs(prevPt.first - tapX) < 5 && abs(prevPt.second - tapY) < 5) {
                    throw IllegalStateException("Paused · The target changed. Ask again.")
                }
            }
        }

        // User touch takeover check (pauses automation immediately when user touches the screen)
        val baselineTouch = obs?.userTouchBaselineMs ?: 0L
        val currentTouch = userTouchTimestampProvider()
        if (baselineTouch > 0L && currentTouch > baselineTouch && step.isMutating()) {
            throw IllegalStateException("Paused · You took control.")
        }

        val currentPkg = foregroundPackageProvider() ?: obs?.packageName
        // Ensure foreground app didn't switch since observation before mutating input
        if (obs?.packageName != null && currentPkg != null && obs.packageName != currentPkg &&
            (step.isClickLike() || step.action in setOf("type", "press"))
        ) {
            throw IllegalStateException("Paused · The target app changed. Ask again.")
        }

        val risk = CostClassifier.classify(step, control, currentPkg)
        val mode = reviewModeProvider()
        var approvedBy: ApprovalOutcome? = null

        if (CostClassifier.shouldAsk(step, control, risk, mode, forceReview)) {
            val quoted = when {
                step.action == "type" -> step.text
                risk == RiskKind.SEND || risk == RiskKind.RUN -> quotedTypedFor(currentPkg)
                else -> null
            }
            val proposal = ApprovalProposal(
                step = step,
                control = control,
                risk = risk,
                appPackage = currentPkg,
                quotedText = quoted,
                requiresPhysicalTap = CostClassifier.needsPhysicalTap(step, risk, control),
                numberBadge = control?.number
            )
            val outcome = approve(proposal)
            if (outcome != ApprovalOutcome.ALLOWED_BY_TAP && outcome != ApprovalOutcome.ALLOWED_BY_VOICE) {
                throw IllegalStateException(
                    if (outcome == ApprovalOutcome.TIMED_OUT) "Action timed out and was cancelled."
                    else "Action cancelled."
                )
            }
            if (proposal.requiresPhysicalTap && outcome == ApprovalOutcome.ALLOWED_BY_VOICE) {
                throw IllegalStateException("Tap required to approve this action.")
            }
            approvedBy = outcome
            // Clicking Allow on the approval sheet does not count as taking over control
            currentObservation = currentObservation?.copy(userTouchBaselineMs = userTouchTimestampProvider())

            // Re-verify foreground app after user answered the approval prompt
            val pkgAfterApproval = foregroundPackageProvider()
            if (currentPkg != null && pkgAfterApproval != null && currentPkg != pkgAfterApproval) {
                throw IllegalStateException("Paused · The app changed during approval.")
            }
        }

        // Pre-action target visual stability check (ACT-2)
        val refThumb = obs?.thumb
        var nowThumb = if (approvedBy != null && refreshThumbAfterApproval != null) {
            // Wait briefly for ApprovalOverlay dim scrim to finish dismissing before comparing patches
            delay(95L)
            refreshThumbAfterApproval()
        } else {
            readThumb()
        }
        if (refThumb != null && nowThumb != null && step.isClickLike() && tapX != null && tapY != null) {
            val patch = FrameDiffer.patchAroundPoint(tapX, tapY)
            var matched = FrameDiffer.patchMatches(refThumb, nowThumb, patch, minChangedPixels = 6)
            if (!matched && approvedBy != null && refreshThumbAfterApproval != null) {
                var retries = 0
                while (!matched && retries < 3) {
                    retries++
                    delay(90L)
                    nowThumb = refreshThumbAfterApproval() ?: break
                    if (FrameDiffer.patchMatches(refThumb, nowThumb, patch, minChangedPixels = 6)) {
                        matched = true
                    }
                }
            }
            if (!matched) {
                throw IllegalStateException("Paused · The target changed before tapping. Ask again.")
            }
        }

        return PreCheckResult(
            control = control,
            thumbBefore = nowThumb ?: refThumb,
            expectedNextState = expectedToggleState(step, control),
            approvedBy = approvedBy
        )
    }

    suspend fun after(
        step: ActionStep,
        pre: PreCheckResult
    ): PostCheckResult {
        if (!step.isMutating()) return PostCheckResult(changed = true)
        if (step.action !in setOf("type", "scroll")) {
            lastTyped = null
            typedMultipleTimes = false
        }
        if (step.action == "type" && !step.text.isNullOrEmpty()) {
            recordTyped(step.text)
        }

        val afterThumb = readThumb()
        val beforeThumb = pre.thumbBefore
        val tapX = pre.control?.x ?: step.x
        val tapY = pre.control?.y ?: step.y

        // Verify expected checkbox/switch/tab state flip when available (0.9.6 rule)
        if (pre.expectedNextState != null && pre.control != null) {
            val freshControls = snapshotControls()
            val refreshed = freshControls.firstOrNull {
                it.nativeId == pre.control.nativeId && it.window == pre.control.window
            }
            if (refreshed?.state != null && refreshed.state != pre.expectedNextState) {
                lastNoOpSignature = signature(step, pre.control)
                if (tapX != null && tapY != null) lastNoOpPoint = tapX to tapY
                return PostCheckResult(
                    changed = false,
                    warningNote = "Control state did not change as expected. Inspect the new screen before continuing. Do not repeat the tap blindly."
                )
            }
        }

        // Visual verification via frame differ when thumbnails are available
        if (beforeThumb != null && afterThumb != null) {
            val unchanged = if (step.isClickLike() && tapX != null && tapY != null) {
                val area = FrameDiffer.patchAroundPoint(tapX, tapY)
                FrameDiffer.patchMatches(beforeThumb, afterThumb, area, minChangedPixels = 6) &&
                    FrameDiffer.patchMatches(beforeThumb, afterThumb, null, maxChangedRatio = 0.004)
            } else {
                FrameDiffer.patchMatches(beforeThumb, afterThumb, null, maxChangedRatio = 0.003)
            }
            if (unchanged) {
                lastNoOpSignature = signature(step, pre.control)
                if (tapX != null && tapY != null) lastNoOpPoint = tapX to tapY
                return PostCheckResult(
                    changed = false,
                    warningNote = if (step.isClickLike()) {
                        "No visible change near the tap. Inspect the new screen for effects elsewhere. Do not repeat the tap or assume it worked."
                    } else {
                        "No visible change. Inspect the next screen. Do not repeat this input or assume it worked."
                    }
                )
            }
        }

        // Advance observation after a verified step so step 2+ in a batch sees the updated frame/app
        val nextPkg = foregroundPackageProvider() ?: currentObservation?.packageName
        currentObservation = Observation(
            thumb = afterThumb ?: currentObservation?.thumb,
            packageName = nextPkg,
            controls = emptyList(),
            userTouchBaselineMs = userTouchTimestampProvider()
        )
        lastNoOpSignature = null
        lastNoOpPoint = null
        return PostCheckResult(changed = true)
    }
}
