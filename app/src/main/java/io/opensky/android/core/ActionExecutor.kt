package io.opensky.android.core

import io.opensky.android.commands.ActionStep
import io.opensky.android.commands.ActionValidator
import io.opensky.android.commands.WorkflowStore
import io.opensky.android.controls.ActionGuard
import io.opensky.android.controls.ControlMap
import io.opensky.android.controls.NumberCommand
import io.opensky.android.controls.NumberedControls
import io.opensky.android.rag.LocalRagStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.net.URLEncoder

/**
 * Executes validated ActionSteps, saved Shortcuts/Workflows, and Numbered Control picks
 * purely through hexagonal ports (`UiController`, `ScreenSource`, `SystemLauncher`, `OverlayBridge`).
 */
class ActionExecutor(
    private val uiController: UiController,
    private val screenSource: ScreenSource,
    private val systemLauncher: SystemLauncher,
    private val captureCoordinator: CaptureCoordinator,
    private val actionGuard: ActionGuard,
    private val numberedControls: NumberedControls,
    private val ragStoreProvider: () -> LocalRagStore?,
    private val overlayBridgeProvider: () -> OverlayBridge?,
    private val timerScope: CoroutineScope? = null
) {
    private var numbersHideJob: Job? = null

    suspend fun handleNumberCommand(cmd: NumberCommand): String {
        if (!uiController.isConnected) {
            return "Turn on Accessibility to use numbered buttons."
        }
        return when (cmd) {
            NumberCommand.Show -> {
                val (w, h) = uiController.screenSize()
                val controls = uiController.captureControlList()
                val layout = numberedControls.start(controls, w, h, uiController.screenDensity())
                if (layout.points.isEmpty()) {
                    "No supported buttons found on this screen."
                } else {
                    overlayBridgeProvider()?.dispatchVisual(VisualOverlayCommand.ShowNumbers(layout.points))
                    numbersHideJob?.cancel()
                    numbersHideJob = timerScope?.launch {
                        delay(NumberedControls.LIFETIME_MS)
                        if (!numberedControls.isActive) {
                            overlayBridgeProvider()?.dispatchVisual(VisualOverlayCommand.HideNumbers)
                        }
                    }
                    "Say or type “click 1” or “hide numbers”."
                }
            }
            NumberCommand.Hide -> {
                numbersHideJob?.cancel()
                numberedControls.clear()
                overlayBridgeProvider()?.dispatchVisual(VisualOverlayCommand.HideNumbers)
                "Numbers hidden."
            }
            NumberCommand.Invalid -> {
                numbersHideJob?.cancel()
                numberedControls.clear()
                overlayBridgeProvider()?.dispatchVisual(VisualOverlayCommand.HideNumbers)
                "No matching number. Try “show numbers”."
            }
            is NumberCommand.Pick -> {
                numbersHideJob?.cancel()
                val chosen = numberedControls.consume(cmd.number)
                overlayBridgeProvider()?.dispatchVisual(VisualOverlayCommand.HideNumbers)
                if (chosen == null) return "No matching number. Try “show numbers”."
                actionGuard.observe(shareControls = false)
                val step = ActionStep(action = "click", x = chosen.x, y = chosen.y)
                val pre = actionGuard.before(step, forceReview = true, pinnedControl = chosen)
                overlayBridgeProvider()?.dispatchVisual(VisualOverlayCommand.MovePointer(chosen.x, chosen.y))
                val ok = uiController.clickNativeControl(chosen.nativeId) || uiController.tap(chosen.x, chosen.y)
                delay(110)
                screenSource.captureFreshJpeg(160L)
                actionGuard.after(step, pre)
                if (ok) "Clicked #${cmd.number} (${chosen.name})" else "Couldn’t click #${cmd.number}"
            }
        }
    }

    suspend fun executeWorkflow(steps: List<WorkflowStore.WorkflowStep>): String {
        var expectedPkg: String? = null
        for (ws in steps) {
            when (ws.kind) {
                "wait" -> delay(400)
                "wait_for", "expect" -> {
                    val label = ws.label ?: throw IllegalStateException("Missing control label.")
                    val deadline = System.currentTimeMillis() + if (ws.kind == "wait_for") 4000L else 250L
                    var found: ControlMap.UiControl? = null
                    while (System.currentTimeMillis() <= deadline) {
                        val curPkg = uiController.currentPackageName()
                        if (expectedPkg != null && curPkg != null && curPkg != expectedPkg) {
                            throw IllegalStateException("Paused · The target app changed during shortcut.")
                        }
                        val list = uiController.captureControlList(namedSearch = true)
                        found = ControlMap.findLabel(list, ControlMap.PointQuery(label))
                        if (found != null) {
                            if (expectedPkg == null) expectedPkg = curPkg
                            break
                        }
                        delay(150)
                    }
                    if (found == null) throw IllegalStateException("Expected “$label” on screen.")
                }
                "click_label" -> {
                    val label = ws.label ?: throw IllegalStateException("Missing control label.")
                    val curPkg = uiController.currentPackageName()
                    if (expectedPkg != null && curPkg != null && curPkg != expectedPkg) {
                        throw IllegalStateException("Paused · The target app changed during shortcut.")
                    }
                    actionGuard.observe(shareControls = false)
                    val list = uiController.captureControlList(namedSearch = true)
                    val match = ControlMap.findLabel(list, ControlMap.PointQuery(label))
                        ?: throw IllegalStateException("Expected one matching button “$label”.")
                    val clickStep = ActionStep(action = "click", x = match.x, y = match.y)
                    val pre = actionGuard.before(clickStep, pinnedControl = match)
                    overlayBridgeProvider()?.dispatchVisual(VisualOverlayCommand.MovePointer(match.x, match.y))
                    if (!uiController.clickNativeControl(match.nativeId)) uiController.tap(match.x, match.y)
                    delay(120)
                    screenSource.captureFreshJpeg(160L)
                    val post = actionGuard.after(clickStep, pre)
                    if (!post.changed) return "Couldn’t confirm the result. Shortcut paused."
                    expectedPkg = uiController.currentPackageName() ?: expectedPkg
                }
                "local" -> {
                    val s = ws.step ?: continue
                    actionGuard.observe(shareControls = false)
                    val pre = actionGuard.before(s)
                    val prevPkg = if (s.action in APP_SWITCH_ACTIONS) uiController.currentPackageName() else null
                    executeSingleStep(s, bypassApproval = true, preControl = pre.control)
                    if (s.action in APP_SWITCH_ACTIONS) {
                        uiController.awaitPackageChange(prevPkg, timeoutMs = 1500L)
                        expectedPkg = uiController.currentPackageName()
                    } else {
                        delay(110)
                    }
                    screenSource.captureFreshJpeg(160L)
                    val post = actionGuard.after(s, pre)
                    if (!post.changed) return "Couldn’t confirm the result. Shortcut paused."
                }
            }
        }
        return "Shortcut complete"
    }

    suspend fun executeValidatedSteps(steps: List<ActionStep>): String {
        val validated = ActionValidator.validate(steps)
        val outputs = mutableListOf<String>()
        for ((idx, step) in validated.withIndex()) {
            val pre = actionGuard.before(step)
            val prevPkg = if (step.action in APP_SWITCH_ACTIONS) uiController.currentPackageName() else null
            val result = executeSingleStep(step, bypassApproval = true, preControl = pre.control)
            outputs.add(result)

            if (step.isMutating()) {
                if (step.action in APP_SWITCH_ACTIONS) {
                    uiController.awaitPackageChange(prevPkg, timeoutMs = 1500L)
                } else {
                    delay(110)
                }
                screenSource.captureFreshJpeg(160L)
                val post = actionGuard.after(step, pre)
                if (!post.changed && !post.warningNote.isNullOrBlank()) {
                    outputs.add(post.warningNote)
                    if (idx < validated.lastIndex) {
                        outputs.add("Skipped remaining ${validated.size - idx - 1} dependent step(s).")
                    }
                    break
                }
            }
        }
        return outputs.filter { it.isNotBlank() }.joinToString("\n").ifBlank { "Executed" }
    }

    suspend fun executeSingleStep(
        step: ActionStep,
        bypassApproval: Boolean,
        preControl: ControlMap.UiControl? = null
    ): String {
        val pre = if (!bypassApproval) {
            actionGuard.observe(shareControls = false)
            actionGuard.before(step)
        } else null
        val resolvedControl = preControl ?: pre?.control

        val result = when (step.action) {
            "wait" -> { delay(400); "Waited" }
            "move" -> {
                overlayBridgeProvider()?.dispatchVisual(VisualOverlayCommand.MovePointer(step.x ?: 500, step.y ?: 500))
                "Moved pointer"
            }
            "label" -> {
                overlayBridgeProvider()?.dispatchVisual(
                    VisualOverlayCommand.ShowLabel(step.text.orEmpty(), step.x ?: 500, step.y ?: 400)
                )
                "Marked · ${step.text}"
            }
            "box" -> {
                overlayBridgeProvider()?.dispatchVisual(
                    VisualOverlayCommand.ShowBox(step.x ?: 0, step.y ?: 0, step.w ?: 100, step.h ?: 100, step.text)
                )
                "Highlighted area"
            }
            "line" -> {
                overlayBridgeProvider()?.dispatchVisual(
                    VisualOverlayCommand.ShowLine(step.x ?: 0, step.y ?: 0, step.w ?: 100, step.h ?: 10)
                )
                "Underlined"
            }
            "rag_search" -> {
                val hits = ragStoreProvider()?.search(step.text.orEmpty(), topK = 4).orEmpty()
                if (hits.isEmpty()) "No saved notes matched."
                else hits.joinToString(" | ") { "(${it.source}) ${it.content}" }
            }
            "rag_save" -> {
                val title = step.title?.ifBlank { null } ?: "Voice Note"
                val added = ragStoreProvider()?.addDocument(title, step.text.orEmpty()) ?: 0
                "Saved $added section(s) to $title"
            }
            "open" -> systemLauncher.launchApp(step.text.orEmpty())
            "open_url" -> systemLauncher.openUrl(step.text.orEmpty())
            "youtube_search" -> {
                val q = URLEncoder.encode(step.text.orEmpty().trim(), "UTF-8")
                systemLauncher.openUrl("https://www.youtube.com/results?search_query=$q")
            }
            "control_media" -> systemLauncher.controlMedia(step.text.orEmpty())
            "set_alarm" -> systemLauncher.setAlarm(step.text.orEmpty(), step.title)
            "set_timer" -> systemLauncher.setTimer(step.seconds ?: 60, step.title)
            "toggle_flashlight" -> systemLauncher.toggleFlashlight(step.text.orEmpty())
            "calendar_event" -> systemLauncher.createCalendarEvent(step.text.orEmpty())
            "dial_contact" -> systemLauncher.dialNumber(step.text.orEmpty())
            "copy_region" -> captureCoordinator.copyRegion(
                step.x ?: 0, step.y ?: 0, step.w ?: 1000, step.h ?: 1000
            )
            "record" -> captureCoordinator.recordClip(step.seconds ?: 3)
            else -> {
                if (!uiController.isConnected) {
                    throw IllegalStateException("Turn on Skyhand in Android Accessibility settings.")
                }
                when (step.action) {
                    "go_home" -> if (uiController.goHome()) "Home" else "Failed"
                    "go_back" -> if (uiController.goBack()) "Back" else "Failed"
                    "open_recents" -> if (uiController.openRecents()) "Recents" else "Failed"
                    "open_notifications" -> if (uiController.openNotifications()) "Notifications" else "Failed"
                    "scroll" -> if (uiController.scrollBy(step.dy ?: 600)) "Scrolled" else "Scroll failed"
                    "swipe" -> if (uiController.swipe(step.x ?: 500, step.y ?: 700, step.x2 ?: 500, step.y2 ?: 300)) "Swiped" else "Swipe failed"
                    "press" -> if (uiController.pressChord(step.text.orEmpty())) "Pressed ${step.text}" else "Shortcut unsupported on this view"
                    "tap_text" -> {
                        val ok = if (resolvedControl != null) {
                            overlayBridgeProvider()?.dispatchVisual(VisualOverlayCommand.MovePointer(resolvedControl.x, resolvedControl.y))
                            uiController.clickNativeControl(resolvedControl.nativeId) || uiController.tap(resolvedControl.x, resolvedControl.y)
                        } else {
                            uiController.tapText(step.text.orEmpty())
                        }
                        if (ok) "Tapped ${step.text}" else "Couldn’t find ${step.text}"
                    }
                    "click", "click_id" -> {
                        val tx = resolvedControl?.x ?: step.x ?: 500
                        val ty = resolvedControl?.y ?: step.y ?: 500
                        overlayBridgeProvider()?.dispatchVisual(VisualOverlayCommand.MovePointer(tx, ty))
                        val ok = (resolvedControl != null && uiController.clickNativeControl(resolvedControl.nativeId)) ||
                            uiController.tap(tx, ty)
                        if (ok) "Tapped" else "Tap failed"
                    }
                    "double_click" -> {
                        val tx = resolvedControl?.x ?: step.x ?: 500
                        val ty = resolvedControl?.y ?: step.y ?: 500
                        overlayBridgeProvider()?.dispatchVisual(VisualOverlayCommand.MovePointer(tx, ty))
                        if (uiController.doubleTap(tx, ty)) "Double-tapped" else "Double-tap failed"
                    }
                    "long_press" -> {
                        val tx = resolvedControl?.x ?: step.x ?: 500
                        val ty = resolvedControl?.y ?: step.y ?: 500
                        overlayBridgeProvider()?.dispatchVisual(VisualOverlayCommand.MovePointer(tx, ty))
                        if (uiController.longPress(tx, ty)) "Long-pressed" else "Long-press failed"
                    }
                    "type" -> {
                        val ok = uiController.typeText(step.text.orEmpty(), resolvedControl, step.submit)
                        if (ok) "Typed text" else "No editable text field focused."
                    }
                    else -> "Unsupported action"
                }
            }
        }
        // Record typed text when running standalone single-step (outside executeValidatedSteps)
        if (pre != null && step.isMutating()) {
            if (step.action == "type" && result == "Typed text" && !step.text.isNullOrEmpty()) {
                actionGuard.recordTyped(step.text)
            }
        }
        return result
    }

    private companion object {
        val APP_SWITCH_ACTIONS = setOf("open", "open_url", "youtube_search", "set_alarm", "set_timer", "calendar_event", "dial_contact")
    }
}
