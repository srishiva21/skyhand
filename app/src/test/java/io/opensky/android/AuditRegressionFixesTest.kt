package io.opensky.android

import io.opensky.android.commands.ActionStep
import io.opensky.android.commands.CommandParser
import io.opensky.android.commands.LocalCommands
import io.opensky.android.controls.ActionGuard
import io.opensky.android.controls.ApprovalOutcome
import io.opensky.android.controls.ApprovalProposal
import io.opensky.android.controls.ControlMap
import io.opensky.android.controls.CostClassifier
import io.opensky.android.controls.HardwareKillSwitch
import io.opensky.android.controls.PrivacyShield
import io.opensky.android.controls.ReviewMode
import io.opensky.android.controls.RiskKind
import io.opensky.android.design.I18n
import io.opensky.android.providers.ChatPayloadBuilder
import io.opensky.android.providers.GatewayUrlValidator
import io.opensky.android.providers.ProviderId
import io.opensky.android.providers.SseStreamParser
import io.opensky.android.providers.optStringOrNull
import io.opensky.android.providers.optStringSafe
import io.opensky.android.rag.RagBm25Engine
import io.opensky.android.system.PowerToolParsers
import io.opensky.android.ui.screens.MemoryScreen
import kotlinx.coroutines.test.runTest
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression suite locking in every critical real-device bug uncovered during the full audit:
 * AOSP JSON null coercion, OpenAI Responses reasoning compatibility, PrivacyShield / CostClassifier
 * precision, Unicode/CJK BM25, PowerTool overflow/case handling, HardwareKillSwitch edge cases,
 * MemoryScreen comma preservation, and multi-locale I18n coverage.
 */
class AuditRegressionFixesTest {

    private fun uiBtn(id: Int, name: String, x: Int, y: Int, pkg: String = "com.example.app") =
        ControlMap.UiControl(
            indexId = id, nativeId = "n$id", window = "Main", packageName = pkg,
            role = "button", name = name, left = (x - 40).toDouble(), top = (y - 20).toDouble(),
            w = 80.0, h = 40.0, x = x, y = y
        )

    @Test
    fun aospJsonNullCoercionDoesNotBreakSseOrAccessors() {
        val obj = JSONObject("""{"refusal": null, "content": "ok"}""")
        assertNull(obj.optStringOrNull("refusal"))
        assertEquals("", obj.optStringSafe("refusal"))
        assertEquals("ok", obj.optStringOrNull("content"))

        // Explicit JSONObject.NULL refusal in SSE must NOT throw a fake refusal error
        val sse = """
            data: {"id":"c1","choices":[{"index":0,"delta":{"role":"assistant","content":"Hi","refusal":null}}]}

            data: {"id":"c1","choices":[{"index":0,"delta":{"refusal":null},"finish_reason":"stop"}]}

            data: [DONE]

        """.trimIndent() + "\n"
        val parsed = SseStreamParser.parseChatCompletionsStream(Buffer().writeUtf8(sse))
        assertEquals("Hi", parsed.content)
    }

    @Test
    fun openAiResponsesOnlyAttachesReasoningForReasoningModels() {
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", "Be concise."))
            .put(JSONObject().put("role", "user").put("content", "Hello"))
        val gpt4Body = ChatPayloadBuilder.buildOpenAiResponsesPayload(
            model = "gpt-4.1-mini",
            messages = messages,
            isDialogue = true
        )
        assertFalse("gpt-4.1-mini rejects reasoning param", gpt4Body.has("reasoning"))

        val reasoningBody = ChatPayloadBuilder.buildOpenAiResponsesPayload(
            model = "gpt-6.1-terra",
            messages = messages,
            isDialogue = false
        )
        assertEquals("low", reasoningBody.getJSONObject("reasoning").getString("effort"))
    }

    @Test
    fun providerDefaultsAndLoopbackValidationStayAligned() {
        assertEquals("deepseek-flash", ProviderId.DEEPSEEK.defaultModel)
        assertEquals("google/gemini-3.8-live", ProviderId.OPENROUTER_LIVE.defaultModel)
        assertTrue(GatewayUrlValidator.isLoopback("127.0.0.1"))
        assertTrue(GatewayUrlValidator.isLoopback("localhost"))
        assertFalse("IPv6 loopback must align with network_security_config", GatewayUrlValidator.isLoopback("::1"))
        assertFalse(GatewayUrlValidator.isLoopback("[::1]"))
    }

    @Test
    fun privacyShieldBlocksNewAuthAndWalletAppsWithoutFalsePositives() {
        for (pkg in listOf(
            "com.azure.authenticator",
            "com.duosecurity.duomobile",
            "app.phantom",
            "com.squareup.cash",
            "com.google.android.apps.walletnfcrel",
            "com.samsung.android.spay"
        )) {
            assertTrue("Expected Privacy Shield to block $pkg", PrivacyShield.evaluate(pkg, false, true).blocked)
        }
        for (pkg in listOf("com.okcupid.okcupid", "com.clockwise.app", "com.purchase.tracker")) {
            assertFalse("False positive on $pkg", PrivacyShield.evaluate(pkg, false, true).blocked)
        }
    }

    @Test
    fun costClassifierAvoidsPackageFalsePositivesAndEscalatesUnresolvedTapText() {
        val enter = ActionStep("press", text = "enter")
        assertNull(CostClassifier.classify(enter, null, "com.online.app"))
        assertNull(CostClassifier.classify(enter, null, "com.adblock.app"))
        assertNull(CostClassifier.classify(enter, null, "com.credit.app"))

        val harmlessCallHistory = uiBtn(1, "Call history", 500, 500, "com.dialer")
        assertNull(CostClassifier.classify(ActionStep("click", x = 500, y = 500), harmlessCallHistory, "com.dialer"))

        // Unresolved tap_text (control == null) must NOT return null
        val unresolvedTap = CostClassifier.classify(ActionStep("tap_text", text = "Continue"), null, "com.example.app")
        assertTrue(unresolvedTap == RiskKind.UNKNOWN || unresolvedTap == RiskKind.AGREE)
    }

    @Test
    fun actionGuardQuotesLastTypedForRunAndBlocksAmbiguousTapText() = runTest {
        var capturedProposal: ApprovalProposal? = null
        val controls = listOf(
            uiBtn(1, "Submit", 200, 200, "com.termux"),
            uiBtn(2, "Submit", 200, 400, "com.termux"),
            uiBtn(3, "Run", 500, 500, "com.termux")
        )
        val guard = ActionGuard(
            reviewModeProvider = { ReviewMode.MATTERS },
            foregroundPackageProvider = { "com.termux" },
            readThumb = { null },
            snapshotControls = { controls },
            approve = { p -> capturedProposal = p; ApprovalOutcome.ALLOWED_BY_TAP }
        )
        guard.observe(shareControls = true)
        guard.recordTyped("rm -rf /tmp/demo")
        guard.before(ActionStep("press", text = "enter"))
        assertEquals(RiskKind.RUN, capturedProposal?.risk)
        assertEquals("rm -rf /tmp/demo", capturedProposal?.quotedText)

        // Ambiguous tap_text ("Submit" appears twice) must fail closed before tapping
        var blocked = false
        try {
            guard.before(ActionStep("tap_text", text = "Submit"))
        } catch (e: IllegalStateException) {
            blocked = e.message?.contains("Multiple buttons") == true
        }
        assertTrue("Expected ambiguous tap_text to be blocked", blocked)
    }

    @Test
    fun ragTokenizesHindiWithCombiningMarksAndCjkBigrams() {
        val hindiChunks = listOf(
            RagBm25Engine.buildChunk(1L, "notes.txt", "नमस्ते आज का बजट बैठक तीन बजे है")
        )
        val hindiHits = RagBm25Engine.search(hindiChunks, "बजट बैठक", topK = 2)
        assertTrue("Hindi combining marks must be preserved", hindiHits.isNotEmpty())

        val cjkChunks = listOf(
            RagBm25Engine.buildChunk(2L, "plan.md", "季度财务预算会议在周三下午举行")
        )
        val cjkHits = RagBm25Engine.search(cjkChunks, "预算会议", topK = 2)
        assertTrue("CJK bigram search must match", cjkHits.isNotEmpty())
    }

    @Test
    fun commandParserPreservesUrlCaseAndBlocksAmbiguousSingleWordFastCommit() {
        val urlStep = CommandParser.parseLocal("open url https://youtu.be/dQw4w9WgXcQ")
        assertNotNull(urlStep)
        assertEquals("open_url", urlStep?.action)
        assertEquals("https://youtu.be/dQw4w9WgXcQ", urlStep?.text)

        val local = LocalCommands()
        for (ambiguous in listOf("play", "pause", "next", "previous", "back", "home", "resume")) {
            assertFalse("'$ambiguous' must not fast-commit prematurely", CommandParser.isCompleteFastCommand(ambiguous, local))
        }
        assertTrue(CommandParser.isCompleteFastCommand("scroll down", local))
    }

    @Test
    fun powerToolParsersRejectInvalidClockAndTimerOverflow() {
        assertNull(PowerToolParsers.parseAlarm("set alarm 15:00 pm"))
        val dotAm = PowerToolParsers.parseAlarm("set alarm 7:30 a.m. wake up")
        assertNotNull(dotAm)
        assertEquals(7, dotAm?.hour)
        assertEquals(30, dotAm?.minute)
        assertEquals("wake up", dotAm?.label)

        assertNull("Overflow timer hours must be rejected", PowerToolParsers.parseTimer("set timer 999999999 hours"))
        assertEquals(300, PowerToolParsers.parseTimer("set timer 5 minutes")?.seconds)
    }

    @Test
    fun memoryScreenPreservesCommasInsideShortcutSteps() {
        val json = MemoryScreen.normalizeStepsToJsonArray("type hello, world\nscroll down")
        val arr = JSONArray(json)
        assertEquals(2, arr.length())
        assertEquals("type hello, world", arr.getString(0))
        assertEquals("scroll down", arr.getString(1))
    }

    @Test
    fun hardwareKillSwitchHandlesZeroMsDoublePressAndExpiresStuckHold() {
        var clock = 1000L
        val ks = HardwareKillSwitch(doublePressWindowMs = 400L, nowMs = { clock })
        assertFalse(ks.onKeyEvent(HardwareKillSwitch.KEYCODE_VOLUME_DOWN, HardwareKillSwitch.ACTION_DOWN, 0, true))
        assertTrue(ks.onKeyEvent(HardwareKillSwitch.KEYCODE_VOLUME_DOWN, HardwareKillSwitch.ACTION_DOWN, 0, true))

        clock = 5000L
        assertFalse(ks.onKeyEvent(HardwareKillSwitch.KEYCODE_VOLUME_UP, HardwareKillSwitch.ACTION_DOWN, 0, true))
        clock = 8000L
        assertFalse(ks.onKeyEvent(HardwareKillSwitch.KEYCODE_VOLUME_DOWN, HardwareKillSwitch.ACTION_DOWN, 0, true))
    }

    @Test
    fun i18nProvidesCompleteSetupAndApprovalKeysAcrossLocales() {
        val locales = listOf("en", "hi", "es", "pt-BR", "id", "zh-Hans", "zh-Hant", "ko")
        val keys = listOf("setup.welcome.title", "status.connecting", "ask.run", "ask.move", "ask.agree", "ask.record", "ask.unknown", "ask.voice_or_tap")
        for (loc in locales) {
            for (k in keys) {
                val value = I18n.tr(k, localeTag = loc)
                assertTrue("Missing translation for $loc:$k", value.isNotBlank() && value != k)
                if (loc != "en") {
                    assertFalse("Locale $loc fell back to English for $k", value == I18n.tr(k, localeTag = "en"))
                }
            }
        }
    }
}
