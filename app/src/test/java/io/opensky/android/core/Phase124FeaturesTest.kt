package io.opensky.android.core

import io.opensky.android.capture.RegionCropMath
import io.opensky.android.commands.ActionStep
import io.opensky.android.commands.ActionValidator
import io.opensky.android.commands.CommandParser
import io.opensky.android.controls.ActionGuard
import io.opensky.android.controls.ApprovalOutcome
import io.opensky.android.controls.CostClassifier
import io.opensky.android.controls.HardwareKillSwitch
import io.opensky.android.controls.PrivacyShield
import io.opensky.android.controls.ReviewMode
import io.opensky.android.controls.RiskKind
import io.opensky.android.providers.ModelCatalogFetcher
import io.opensky.android.providers.ProviderId
import io.opensky.android.system.PowerToolParsers
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase124FeaturesTest {
    @Test
    fun speculativePrefetcherHonorsTtlSingleConsumeAndFrameDedupe() = runTest {
        var now = 10_000L
        val prefetcher = SpeculativePrefetcher(maxAgeMs = 650L, nowMs = { now })

        prefetcher.triggerPrefetch(this, captureJpeg = { "JPEG_FRAME_1" }, captureHints = { "[1, btn, Save]" })
        testScheduler.advanceUntilIdle()

        now += 300L
        val hot = prefetcher.takeFreshIfAvailable()
        assertNotNull(hot)
        assertEquals("JPEG_FRAME_1", hot?.jpegBase64)
        assertEquals("[1, btn, Save]", hot?.hints)
        // Single-use consumption
        assertNull(prefetcher.takeFreshIfAvailable())

        // Stale prefetch beyond TTL is discarded
        prefetcher.triggerPrefetch(this, captureJpeg = { "JPEG_OLD" }, captureHints = { "" })
        testScheduler.advanceUntilIdle()
        now += 700L
        assertNull(prefetcher.takeFreshIfAvailable())

        // Identical frame deduplication
        assertTrue(prefetcher.shouldUploadFrame("FRAME_A"))
        assertFalse(prefetcher.shouldUploadFrame("FRAME_A"))
        assertTrue(prefetcher.shouldUploadFrame("FRAME_B"))
    }

    @Test
    fun hardwareKillSwitchDetectsChordAndDoubleVolumeDownWithoutStealingIdlePresses() {
        var now = 1_000L
        val ks = HardwareKillSwitch(doublePressWindowMs = 400L, nowMs = { now })

        // Single volume down does NOT trigger
        assertFalse(ks.onKeyEvent(HardwareKillSwitch.KEYCODE_VOLUME_DOWN, HardwareKillSwitch.ACTION_DOWN, 0, true))
        assertFalse(ks.onKeyEvent(HardwareKillSwitch.KEYCODE_VOLUME_DOWN, HardwareKillSwitch.ACTION_UP, 0, true))

        // Second volume down within 400ms DOES trigger kill switch!
        now += 220L
        assertTrue(ks.onKeyEvent(HardwareKillSwitch.KEYCODE_VOLUME_DOWN, HardwareKillSwitch.ACTION_DOWN, 0, true))

        // Volume Up + Volume Down chord triggers immediately
        now += 1000L
        assertFalse(ks.onKeyEvent(HardwareKillSwitch.KEYCODE_VOLUME_UP, HardwareKillSwitch.ACTION_DOWN, 0, true))
        assertTrue(ks.onKeyEvent(HardwareKillSwitch.KEYCODE_VOLUME_DOWN, HardwareKillSwitch.ACTION_DOWN, 0, true))

        // When agent is idle, double-press never steals volume keys
        now += 1000L
        assertFalse(ks.onKeyEvent(HardwareKillSwitch.KEYCODE_VOLUME_DOWN, HardwareKillSwitch.ACTION_DOWN, 0, false))
        now += 150L
        assertFalse(ks.onKeyEvent(HardwareKillSwitch.KEYCODE_VOLUME_DOWN, HardwareKillSwitch.ACTION_DOWN, 0, false))
    }

    @Test
    fun actionGuardPausesImmediatelyOnUserTouchTakeover() = runTest {
        var lastUserTouch = 500L
        val guard = ActionGuard(
            reviewModeProvider = { ReviewMode.NEVER },
            foregroundPackageProvider = { "com.android.chrome" },
            readThumb = { null },
            snapshotControls = { emptyList() },
            approve = { ApprovalOutcome.ALLOWED_BY_TAP },
            userTouchTimestampProvider = { lastUserTouch }
        )

        guard.observe(shareControls = false)
        // User physically touches the screen mid-task
        lastUserTouch = 650L
        var paused = false
        try {
            guard.before(ActionStep("scroll", dy = 400))
        } catch (e: IllegalStateException) {
            paused = e.message?.contains("You took control") == true
        }
        assertTrue("Expected ActionGuard to pause on user touch takeover", paused)

        // Clicking Allow on the approval sheet updates baseline and must NOT trigger false takeover on next step!
        var touchTs = 100L
        val approvalGuard = ActionGuard(
            reviewModeProvider = { ReviewMode.ALL },
            foregroundPackageProvider = { "com.android.chrome" },
            readThumb = { null },
            snapshotControls = { emptyList() },
            approve = {
                touchTs = 250L // Simulates user physically tapping Allow on ApprovalOverlay
                ApprovalOutcome.ALLOWED_BY_TAP
            },
            userTouchTimestampProvider = { touchTs }
        )
        approvalGuard.observe(shareControls = false)
        val firstPre = approvalGuard.before(ActionStep("type", text = "hello"))
        assertEquals(ApprovalOutcome.ALLOWED_BY_TAP, firstPre.approvedBy)
        // Subsequent step in batch must NOT throw "You took control" because touchTs was the Allow tap
        val secondPre = approvalGuard.before(ActionStep("scroll", dy = 300))
        assertNotNull(secondPre)
    }

    @Test
    fun regionCropMathComputesExactClampedPixelRectangles() {
        val full = RegionCropMath.computeCropRect(1080, 2400, 0, 0, 1000, 1000)
        assertEquals(RegionCropMath.PixelRect(0, 0, 1080, 2400), full)

        val quarter = RegionCropMath.computeCropRect(1000, 2000, 250, 500, 500, 250)
        assertEquals(RegionCropMath.PixelRect(250, 1000, 500, 500), quarter)

        // Clamps safely at far right/bottom edges
        val edge = RegionCropMath.computeCropRect(400, 800, 999, 999, 50, 50)
        assertEquals(1, edge.width)
        assertEquals(1, edge.height)
    }

    @Test
    fun privacyShieldBlocksLockScreenPasswordManagersAuthenticatorsAndBankingApps() {
        assertTrue(PrivacyShield.evaluate("com.android.chrome", isDeviceLocked = true).blocked)
        assertTrue(PrivacyShield.evaluate("com.x8bit.bitwarden", isDeviceLocked = false).blocked)
        assertTrue(PrivacyShield.evaluate("com.agilebits.onepassword", isDeviceLocked = false).blocked)
        assertTrue(PrivacyShield.evaluate("com.authy.authy", isDeviceLocked = false).blocked)
        assertTrue(PrivacyShield.evaluate("com.google.android.apps.nbu.paisa.user", isDeviceLocked = false).blocked)
        assertTrue(PrivacyShield.evaluate("com.phonepe.app", isDeviceLocked = false).blocked)
        assertTrue(PrivacyShield.evaluate("io.metamask", isDeviceLocked = false).blocked)

        assertFalse(PrivacyShield.evaluate("com.android.chrome", isDeviceLocked = false).blocked)
        assertFalse(PrivacyShield.evaluate("com.google.android.youtube", isDeviceLocked = false).blocked)

        // Respects custom user denylist and shield toggle
        assertTrue(PrivacyShield.evaluate("com.custom.secret", false, true, setOf("com.custom.secret")).blocked)
        assertFalse(PrivacyShield.evaluate("com.x8bit.bitwarden", isDeviceLocked = true, shieldEnabled = false).blocked)
    }

    @Test
    fun androidPowerToolsParseLocallyValidateAndGateDialingAsSendRisk() {
        val alarm = PowerToolParsers.parseAlarm("set alarm for 6:45 pm gym")
        assertEquals(PowerToolParsers.AlarmSpec(18, 45, "gym"), alarm)
        assertEquals(PowerToolParsers.AlarmSpec(0, 0, ""), PowerToolParsers.parseAlarm("alarm 12 am"))

        val timer = PowerToolParsers.parseTimer("set timer for 5 minutes tea")
        assertEquals(PowerToolParsers.TimerSpec(300, "tea"), timer)

        val torchOn = CommandParser.parseLocal("turn flashlight on")
        assertEquals("toggle_flashlight", torchOn?.action)
        assertEquals("on", torchOn?.text)

        val event = CommandParser.parseLocal("create calendar event Sprint Demo")
        assertEquals("calendar_event", event?.action)
        assertEquals("Sprint Demo", event?.text)

        val dial = CommandParser.parseLocal("dial +1 (555) 123-4567")
        assertEquals("dial_contact", dial?.action)
        assertEquals("+15551234567", dial?.text)
        assertEquals(RiskKind.SEND, CostClassifier.classify(dial!!))
        assertTrue(CostClassifier.shouldAsk(dial, null, RiskKind.SEND, ReviewMode.MATTERS))

        // Validator accepts all new power tool actions
        val batch = ActionValidator.validate(listOf(torchOn!!, event!!, dial))
        assertEquals(3, batch.size)
    }

    @Test
    fun modelCatalogFetcherFiltersVisionAndToolsAcrossProviders() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val fetcher = ModelCatalogFetcher()

            // OpenRouter catalog: audio+image+tools sorted before image+tools, text-only & :batch filtered out
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {"data":[
                      {"id":"openai/gpt-4.1-mini","architecture":{"input_modalities":["text","image"]},"supported_parameters":["tools"]},
                      {"id":"google/gemini-2.5-flash","architecture":{"input_modalities":["text","image","audio"]},"supported_parameters":["tools"]},
                      {"id":"google/gemini-2.5-flash:batch","architecture":{"input_modalities":["text","image"]},"supported_parameters":["tools"]},
                      {"id":"text/only-model","architecture":{"input_modalities":["text"]},"supported_parameters":["tools"]}
                    ]}
                    """.trimIndent()
                )
            )
            val orModels = fetcher.fetchModels(ProviderId.OPENROUTER, overrideUrl = server.url("/or/models").toString())
            assertEquals(2, orModels.size)
            assertEquals("google/gemini-2.5-flash", orModels[0].id)
            assertTrue(orModels[0].supportsAudio)
            assertEquals("openai/gpt-4.1-mini", orModels[1].id)

            // Vercel AI Gateway catalog
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {"data":[
                      {"id":"anthropic/claude-haiku-4.5","type":"language","modalities":{"input":["text","image"],"output":["text"]},"tags":["tool-use"]},
                      {"id":"openai/text-embedding-3","type":"embedding","modalities":{"input":["text"],"output":["embedding"]},"tags":[]}
                    ]}
                    """.trimIndent()
                )
            )
            val vModels = fetcher.fetchModels(ProviderId.VERCEL, overrideUrl = server.url("/vercel/models").toString())
            assertEquals(1, vModels.size)
            assertEquals("anthropic/claude-haiku-4.5", vModels[0].id)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun latencyBenchmarkRunsAllLocalHotPathsCleanly() {
        val metrics = LatencyBenchmark.runAll()
        assertEquals(5, metrics.size)
        for (m in metrics) {
            assertTrue("${m.name} p50 should be >= 0", m.p50Ms >= 0.0)
            assertTrue("${m.name} p95 should be >= p50", m.p95Ms >= m.p50Ms)
        }
        val report = LatencyBenchmark.formatReport(metrics)
        assertTrue(report.contains("Local command parse"))
        assertTrue(report.contains("Unicode BM25 RAG"))
    }
}
