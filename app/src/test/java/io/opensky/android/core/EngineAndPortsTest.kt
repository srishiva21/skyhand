package io.opensky.android.core

import io.opensky.android.commands.WorkflowStore
import io.opensky.android.controls.ApprovalOutcome
import io.opensky.android.controls.ApprovalProposal
import io.opensky.android.controls.ControlMap
import io.opensky.android.controls.FrameDiffer
import io.opensky.android.controls.ReviewMode
import io.opensky.android.controls.ScreenThumb
import io.opensky.android.providers.AesGcmCrypto
import io.opensky.android.providers.ConfigPersistence
import io.opensky.android.providers.ConfigStore
import io.opensky.android.providers.ProviderId
import io.opensky.android.providers.SecretStorage
import io.opensky.android.providers.SecureKeyVault
import io.opensky.android.ui.screens.MemoryScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import javax.crypto.KeyGenerator

class EngineAndPortsTest {

    private class FakeUiController : UiController {
        override var isConnected: Boolean = true
        var activePkg: String? = "com.example.reader"
        var scrolledDy: Int = 0
        var tappedPoint: Pair<Int, Int>? = null
        var controls: List<ControlMap.UiControl> = listOf(
            ControlMap.UiControl(1, "n1", "com.example.reader@1", "com.example.reader", "button", "Submit", 440.0, 576.0, 120.0, 48.0, 500, 600),
            ControlMap.UiControl(2, "n2", "com.example.reader@1", "com.example.reader", "button", "Pay now", 430.0, 776.0, 140.0, 48.0, 500, 800)
        )

        override fun currentPackageName(): String? = activePkg
        override fun screenSize(): Pair<Int, Int> = 1080 to 2400
        override fun captureControlList(namedSearch: Boolean): List<ControlMap.UiControl> = controls
        override suspend fun awaitPackageChange(prevPkg: String?, timeoutMs: Long): Boolean = true
        override fun clickNativeControl(nativeId: String): Boolean {
            val c = controls.firstOrNull { it.nativeId == nativeId } ?: return false
            tappedPoint = c.x to c.y
            // Simulate UI change after click
            controls = controls.filterNot { it.nativeId == nativeId }
            return true
        }
        override suspend fun tap(nx: Int, ny: Int): Boolean { tappedPoint = nx to ny; return true }
        override suspend fun doubleTap(nx: Int, ny: Int): Boolean = true
        override suspend fun longPress(nx: Int, ny: Int): Boolean = true
        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int): Boolean = true
        override suspend fun tapText(query: String): Boolean = true
        override suspend fun typeText(text: String, targetControl: ControlMap.UiControl?, submit: Boolean): Boolean = true
        override suspend fun scrollBy(dy: Int): Boolean { scrolledDy += dy; return true }
        override suspend fun pressChord(chord: String): Boolean = true
        override fun goHome(): Boolean = true
        override fun goBack(): Boolean = true
        override fun openRecents(): Boolean = true
        override fun openNotifications(): Boolean = true
        override fun lastUserTouchMs(): Long = 0L
    }

    private class FakeScreenSource : ScreenSource {
        override var isActive: Boolean = true
        override fun latestThumb(): ScreenThumb? = null
        override suspend fun captureFreshJpeg(timeoutMs: Long): ByteArray? = byteArrayOf(1, 2, 3, 4)
        override suspend fun copyRegionToClipboard(nx: Int, ny: Int, nw: Int, nh: Int): String = "Copied"
        override suspend fun recordSilentClip(seconds: Int): String = "Recorded ${seconds}s"
    }

    private class FakeSystemLauncher : SystemLauncher {
        var locked = false
        val launched = mutableListOf<String>()
        var lastAlarm: String? = null
        override fun launchApp(name: String): String { launched += name; return "Opened $name" }
        override fun openUrl(rawUrl: String): String = "Opened $rawUrl"
        override fun controlMedia(action: String): String = "Media: $action"
        override fun setAlarm(spec: String, title: String?): String { lastAlarm = spec; return "Alarm $spec" }
        override fun setTimer(seconds: Int, title: String?): String = "Timer ${seconds}s"
        override fun toggleFlashlight(mode: String): String = "Flashlight $mode"
        override fun createCalendarEvent(title: String): String = "Event $title"
        override fun dialNumber(number: String): String = "Dial $number"
        override fun isDeviceLocked(): Boolean = locked
    }

    private class FakeOverlayBridge(var nextOutcome: ApprovalOutcome = ApprovalOutcome.ALLOWED_BY_TAP) : OverlayBridge {
        val visuals = mutableListOf<VisualOverlayCommand>()
        var approvalCount = 0
        var hiddenDuringCapture = false
        override fun currentPillNormRect(): FrameDiffer.NormArea? = null
        override fun setOverlayVisibleForCapture(visible: Boolean) {
            if (!visible) hiddenDuringCapture = true
        }
        override fun dispatchVisual(cmd: VisualOverlayCommand) { visuals += cmd }
        override suspend fun requestApproval(proposal: ApprovalProposal): ApprovalOutcome {
            approvalCount++
            return nextOutcome
        }
        override fun deliverVoiceApprovalWord(word: String): Boolean = false
    }

    private fun buildTestEngine(): Triple<OpenSkyEngine, FakeUiController, FakeOverlayBridge> {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val vault = SecureKeyVault(
            object : SecretStorage {
                private val m = mutableMapOf<String, String>()
                override fun getString(key: String) = m[key]
                override fun putString(key: String, value: String) { m[key] = value }
                override fun remove(key: String) { m.remove(key) }
            },
            AesGcmCrypto { key }
        )
        val configStore = ConfigStore(
            object : ConfigPersistence {
                private var raw: String? = null
                override fun loadRaw() = raw
                override fun saveRaw(json: String) { raw = json }
            },
            vault
        )
        val wfFile = Files.createTempFile("skyhand_wf", ".json").toFile().apply { deleteOnExit() }
        val ui = FakeUiController()
        val bridge = FakeOverlayBridge()
        val appIdx = AppIndex(
            listOf(IndexedApp("Calculator", "calculator", "com.android.calculator2", "com.android.calculator2", listOf("com", "android", "calculator2")))
        )
        val engine = OpenSkyEngine(
            vault = vault,
            configStore = configStore,
            workflowStore = WorkflowStore(wfFile),
            appIndex = appIdx,
            uiController = ui,
            screenSource = FakeScreenSource(),
            systemLauncher = FakeSystemLauncher(),
            speechOutput = object : SpeechOutput {
                override fun speak(text: String, language: String) {}
                override fun stop() {}
            },
            ragStoreProvider = { null }
        )
        engine.attachOverlayBridge(bridge)
        return Triple(engine, ui, bridge)
    }

    @Test
    fun engineExecutesLocalFastPathNumberedControlsShortcutsAndEnforcesNewUserGuard() = runTest {
        val (engine, ui, bridge) = buildTestEngine()

        // 1. Local fast-path scroll + tracks lastLocalCommand + increments completedTasksCount
        val out1 = engine.runCommandAndAwait("scroll down")
        assertEquals("Scrolled", out1)
        assertTrue(ui.scrolledDy > 0)
        assertEquals("scroll down", engine.lastLocalCommand)
        assertEquals(1, engine.configStore.get().completedTasksCount)

        // 2. Local "point to Submit" dispatches ShowLabel without cloud AI
        val out2 = engine.runCommandAndAwait("point to Submit")
        assertTrue(out2.contains("Submit"))
        assertTrue(bridge.visuals.any { it is VisualOverlayCommand.ShowLabel })

        // 3. Numbered controls: show numbers -> click 1 MUST trigger mandatory approval even if user sets NEVER!
        engine.configStore.updateSettings { it.copy(reviewMode = ReviewMode.NEVER) }
        assertTrue("New-user guard must remain active under 20 tasks", engine.configStore.get().isNewUserGuardActive())
        engine.runCommandAndAwait("show numbers")
        assertTrue(engine.numberedControls.isActive)
        val clickOut = engine.runCommandAndAwait("click 1")
        assertTrue(clickOut.contains("Clicked #1"))
        assertEquals("Numbered pick must always request approval", 1, bridge.approvalCount)

        // 4. Plain-text multi-line shortcut normalization & execution
        val jsonArr = MemoryScreen.normalizeStepsToJsonArray("open calculator\nscroll down")
        assertEquals("""["open calculator","scroll down"]""", jsonArr)
        engine.runCommandAndAwait("save workflow quick-calc $jsonArr")
        val wfOut = engine.runCommandAndAwait("run workflow quick-calc")
        assertEquals("Shortcut complete", wfOut)
    }

    @Test
    fun captureCoordinatorHonorsPrivacyShieldAndDiagnosticsRedactsSecrets() = runTest {
        val (engine, ui, bridge) = buildTestEngine()

        // Normal capture hides overlay (SEE-6) and returns base64 frame
        val frame = engine.captureCoordinator.captureJpegBase64(usePrefetch = false, hideOverlay = true)
        assertTrue(!frame.isNullOrEmpty())
        assertTrue(bridge.hiddenDuringCapture)

        // Banking foreground package triggers Privacy Shield -> returns null frame
        ui.activePkg = "com.chase.sig.android"
        val blockedFrame = engine.captureCoordinator.captureJpegBase64(usePrefetch = false)
        assertEquals(null, blockedFrame)

        // Cloud provider turn while on banking app pauses with Privacy Shield notice
        engine.vault.saveKey(ProviderId.GOOGLE, "AIzaSyTestSecretKeyForUnitCheck123")
        engine.configStore.switchProvider(ProviderId.GOOGLE, ProviderId.GOOGLE.defaultModel)
        val pausedMsg = engine.runCommandAndAwait("Read my balance")
        assertTrue(pausedMsg.contains("Privacy Shield active"))

        // DiagnosticsLog scrubs raw API keys
        DiagnosticsLog.clear()
        DiagnosticsLog.record("AUTH", "Failed with key AIzaSySuperSecret123456 and sk-proj-9876543210abcdef")
        val exported = DiagnosticsLog.exportReport("1.2.0", "Google Gemini")
        assertFalse(exported.contains("AIzaSySuperSecret"))
        assertFalse(exported.contains("sk-proj-9876543210"))
        assertTrue(exported.contains("[REDACTED]"))
    }
}
