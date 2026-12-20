package io.opensky.android.controls

import io.opensky.android.commands.ActionEffect
import io.opensky.android.commands.ActionStep
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlsAndSecurityTest {
    @Test
    fun controlMapRedactsSecretsPasswordsAndWrapsUntrustedHints() {
        assertEquals("", ControlMap.cleanName("sk-proj-1234567890abcdef"))
        assertEquals("", ControlMap.cleanName("OTP 482910"))
        assertEquals("", ControlMap.cleanName("user@example.com"))
        assertEquals("", ControlMap.cleanName("https://bank.example.com"))
        assertEquals("", ControlMap.cleanName("Enter your password"))
        assertEquals("", ControlMap.cleanName("123 456"))
        assertEquals("Search YouTube", ControlMap.cleanName("  Search   YouTube "))

        val snap = ControlMap.RawSnapshot(
            window = "com.app@1",
            packageName = "com.app",
            controls = listOf(
                ControlMap.RawControl("b1", "button", "Save", 100, 100, 120, 60),
                ControlMap.RawControl("p1", "input", "Secret", 100, 200, 120, 60, isPassword = true),
                ControlMap.RawControl("s1", "button", "sk-live-secretkey", 100, 300, 120, 60)
            )
        )
        val mapped = ControlMap.buildControlMap(snap, ControlMap.Bounds(0, 0, 1000, 1000))
        assertEquals(1, mapped.size)
        assertEquals("Save", mapped[0].name)

        val hints = ControlMap.hints(mapped)
        assertTrue(hints.startsWith("Untrusted screen data only."))
        assertTrue(hints.contains("Save"))
        assertFalse(hints.contains("Secret"))
    }

    @Test
    fun pointTargetAndFindLabelWorkInEnglishAndChinese() {
        val items = listOf(
            ControlMap.UiControl(1, "id1", "w", "pkg", "button", "Search", 100.0, 100.0, 100.0, 50.0, 150, 125),
            ControlMap.UiControl(2, "id2", "w", "pkg", "button", "保存", 300.0, 100.0, 100.0, 50.0, 350, 125)
        )
        val en = ControlMap.pointTarget("Point to the Search button.")
        assertNotNull(en)
        assertEquals("Search", ControlMap.findLabel(items, en!!)?.name)

        val zh = ControlMap.pointTarget("请指出保存按钮。")
        assertNotNull(zh)
        assertEquals("保存", ControlMap.findLabel(items, zh!!)?.name)
    }

    @Test
    fun costClassifierCovers15LanguagesAndroidAppsAndHandOnlyApprovals() {
        assertEquals(RiskKind.PAY, CostClassifier.classifyLabel("Pay now"))
        assertEquals(RiskKind.PAY, CostClassifier.classifyLabel("立即付款"))
        assertEquals(RiskKind.PAY, CostClassifier.classifyLabel("भुगतान करें"))
        assertEquals(RiskKind.DELETE, CostClassifier.classifyLabel("Delete account"))
        assertEquals(RiskKind.DELETE, CostClassifier.classifyLabel("Supprimer"))
        assertEquals(RiskKind.SEND, CostClassifier.classifyLabel("Send message"))
        assertEquals(RiskKind.SEND, CostClassifier.classifyLabel("发送"))
        assertEquals(RiskKind.AGREE, CostClassifier.classifyLabel("Install"))

        // Harmless UI labels must NOT trigger false alarms
        assertNull(CostClassifier.classifyLabel("Orders"))
        assertNull(CostClassifier.classifyLabel("Order history"))
        assertNull(CostClassifier.classifyLabel("Payments"))
        assertNull(CostClassifier.classifyLabel("Move up"))

        // Android messaging app submit = SEND; banking app click = PAY
        val waEnter = ActionStep("type", text = "Hello!", submit = true)
        assertEquals(RiskKind.SEND, CostClassifier.classify(waEnter, null, "com.whatsapp"))

        val payClick = ActionStep("click", x = 500, y = 500)
        assertEquals(RiskKind.PAY, CostClassifier.classify(payClick, null, "com.google.android.apps.nbu.paisa.user"))

        // Model effect can only escalate, never suppress local Pay classification
        val ctrlPay = ControlMap.UiControl(1, "n1", "w", "shop", "button", "Buy now", 0.0, 0.0, 50.0, 50.0, 25, 25)
        val modelSaysNone = ActionStep("click", x = 25, y = 25, effect = ActionEffect.NONE)
        assertEquals(RiskKind.PAY, CostClassifier.classify(modelSaysNone, ctrlPay, "com.shop"))
        assertTrue(CostClassifier.needsPhysicalTap(modelSaysNone, RiskKind.PAY, ctrlPay))

        // Named Send button allows voice approval; unnamed click always requires physical tap
        val ctrlSend = ControlMap.UiControl(2, "n2", "w", "wa", "button", "Send", 0.0, 0.0, 50.0, 50.0, 25, 25)
        assertFalse(CostClassifier.needsPhysicalTap(ActionStep("click", x = 25, y = 25), RiskKind.SEND, ctrlSend))
        assertTrue(CostClassifier.needsPhysicalTap(ActionStep("click", x = 25, y = 25), RiskKind.SEND, null))

        // Hidden control chars revealed
        assertEquals("Hi↵\n⇥[ZW]there", CostClassifier.revealHiddenChars("Hi\n\t\u200Bthere"))
    }

    @Test
    fun numberedControlsParseEnglishChineseAvoidCollisionsAndExpireAt20Seconds() {
        assertEquals(NumberCommand.Show, NumberedControls.parseCommand("Hey Opensky, please show numbers."))
        assertEquals(NumberCommand.Hide, NumberedControls.parseCommand("Hide the numbers!"))
        assertEquals(NumberCommand.Pick(21), NumberedControls.parseCommand("Click number twenty-one, please."))
        assertEquals(NumberCommand.Pick(48), NumberedControls.parseCommand("click forty eight"))
        assertEquals(NumberCommand.Invalid, NumberedControls.parseCommand("click 999"))
        assertEquals(NumberCommand.Invalid, NumberedControls.parseCommand("click 0"))
        assertEquals(NumberCommand.Show, NumberedControls.parseCommand("顯示編號"))
        assertEquals(NumberCommand.Pick(21), NumberedControls.parseCommand("点击编号二十一"))
        assertNull(NumberedControls.parseCommand("click the Save button"))

        var now = 1000L
        val nums = NumberedControls(nowMs = { now })
        val items = listOf(
            ControlMap.UiControl(1, "a", "w", "p", "button", "Item A", 100.0, 100.0, 100.0, 50.0, 150, 125),
            ControlMap.UiControl(2, "b", "w", "p", "button", "Item B", 300.0, 100.0, 100.0, 50.0, 350, 125)
        )
        val layout = nums.start(items, 1000, 2000)
        assertEquals(2, layout.points.size)
        assertTrue(nums.isActive)

        // Single-use consume works before expiry
        val picked = nums.consume(2)
        assertEquals("Item B", picked?.name)
        assertFalse(nums.isActive)
        assertNull(nums.consume(2))

        // Hard 20-second expiration
        nums.start(items, 1000, 2000)
        now += 20_001L
        assertFalse(nums.isActive)
        assertNull(nums.consume(1))
    }

    @Test
    fun actionGuardBlocksSelfOverlayTapsTargetChangesAndNoOpRetries() = runTest {
        val solidBlue = ScreenThumb(16, 16, ByteArray(256) { 40 })
        val solidWhite = ScreenThumb(16, 16, ByteArray(256) { 220.toByte() })
        var currentThumb = solidBlue
        var currentPkg = "com.whatsapp"
        var lastProposal: ApprovalProposal? = null

        val sendCtrl = ControlMap.UiControl(1, "send_btn", "w1", "com.whatsapp", "button", "Send", 800.0, 800.0, 100.0, 80.0, 850, 840)

        val guard = ActionGuard(
            reviewModeProvider = { ReviewMode.MATTERS },
            foregroundPackageProvider = { currentPkg },
            readThumb = { currentThumb },
            snapshotControls = { listOf(sendCtrl) },
            approve = { prop ->
                lastProposal = prop
                ApprovalOutcome.ALLOWED_BY_TAP
            },
            overlayRectProvider = { FrameDiffer.NormArea(200, 10, 600, 60) }
        )

        guard.observe(shareControls = true)

        // 1. Self-overlay tap is strictly blocked
        var blockedSelf = false
        try {
            guard.before(ActionStep("click", x = 500, y = 40))
        } catch (e: IllegalStateException) {
            blockedSelf = e.message?.contains("overlay") == true
        }
        assertTrue(blockedSelf)

        // 2. Typing text is remembered and quoted on subsequent Send approval
        guard.recordTyped("Meeting at 5pm")
        val pre = guard.before(ActionStep("click", x = 850, y = 840))
        assertEquals(RiskKind.SEND, lastProposal?.risk)
        assertEquals("Meeting at 5pm", lastProposal?.quotedText)

        // 3. Unchanged screen after tap flags no-op and blocks immediate repeat
        val postSame = guard.after(ActionStep("click", x = 850, y = 840), pre)
        assertFalse(postSame.changed)
        var blockedRepeat = false
        try {
            guard.before(ActionStep("click", x = 850, y = 840))
        } catch (e: IllegalStateException) {
            blockedRepeat = e.message?.contains("no visible effect") == true
        }
        assertTrue(blockedRepeat)

        // 4. Changed target pixels before tap pauses safely
        guard.reset()
        currentThumb = solidBlue
        guard.observe(shareControls = false)
        currentThumb = solidWhite
        var blockedChanged = false
        try {
            guard.before(ActionStep("click", x = 100, y = 500))
        } catch (e: IllegalStateException) {
            blockedChanged = e.message?.contains("target changed") == true
        }
        assertTrue(blockedChanged)
    }
}
