package io.opensky.android.providers

import io.opensky.android.commands.ActionStep
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingAndLiveWireTest {
    @Test
    fun sseParserHandlesStreamingTextToolCallsAndRejectsTruncatedStreams() {
        val sse = """
            data: {"id":"g1","choices":[{"index":0,"delta":{"role":"assistant","content":"Hello "}}]}

            data: {"id":"g1","choices":[{"index":0,"delta":{"content":"world"}}]}

            data: {"id":"g1","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}

            data: [DONE]

        """.trimIndent() + "\n"
        val deltas = mutableListOf<String>()
        val msg = SseStreamParser.parseChatCompletionsStream(
            Buffer().writeUtf8(sse),
            onTextDelta = { deltas.add(it) }
        )
        assertEquals("Hello world", msg.content)
        assertEquals(listOf("Hello ", "Hello world"), deltas)

        // Truncated stream without finish_reason MUST throw IncompleteResponseException
        val truncated = """
            data: {"id":"g2","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"c1","type":"function","function":{"name":"desktop","arguments":"{\"steps\":[{\"action\":\"wait\""}}]}}]}

        """.trimIndent() + "\n"
        var threwIncomplete = false
        try {
            SseStreamParser.parseChatCompletionsStream(Buffer().writeUtf8(truncated))
        } catch (_: IncompleteResponseException) {
            threwIncomplete = true
        }
        assertTrue(threwIncomplete)

        // OpenAI Responses API SSE parsing
        val responsesSse = """
            data: {"type":"response.output_text.delta","delta":"Done."}

            data: {"type":"response.completed","response":{"status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":"Done."}]}]}}

        """.trimIndent() + "\n"
        val rMsg = SseStreamParser.parseOpenAiResponsesStream(Buffer().writeUtf8(responsesSse))
        assertEquals("Done.", rMsg.content)
    }

    @Test
    fun chatCompletionsClientRunsToolLoopAndFollowUpsAndDetectsDesktopAsText() = runTest {
        assertTrue(ChatCompletionsClient.desktopAsText("""{"steps":[{"action":"scroll","dy":600,"effect":"none"}]}"""))
        assertFalse(ChatCompletionsClient.desktopAsText("Just scrolled down for you."))

        val server = MockWebServer()
        server.start()
        try {
            // Round 1: tool call
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody(
                        """{"choices":[{"index":0,"finish_reason":"tool_calls","message":{"role":"assistant","content":null,"tool_calls":[{"id":"call_1","type":"function","function":{"name":"desktop","arguments":"{\"steps\":[{\"action\":\"scroll\",\"dy\":400,\"effect\":\"none\"}]}"}}]}}]}"""
                    )
            )
            // Round 2: final answer
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody(
                        """{"choices":[{"index":0,"finish_reason":"stop","message":{"role":"assistant","content":"Scrolled down."}}]}"""
                    )
            )
            // Follow-up conversation turn (zero screenshot)
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody(
                        """{"choices":[{"index":0,"finish_reason":"stop","message":{"role":"assistant","content":"I said I scrolled down."}}]}"""
                    )
            )

            val client = ChatCompletionsClient(
                provider = ProviderId.CUSTOM,
                model = "qwen3-vl:2b",
                apiKey = "test-key",
                customBaseUrl = server.url("/v1").toString()
            )

            var captureCount = 0
            val executed = mutableListOf<ActionStep>()
            val cb = object : ChatCompletionsClient.Callbacks {
                override fun onStatus(status: String) {}
                override suspend fun captureFrameBase64(): String {
                    captureCount++
                    return "AAAA"
                }
                override suspend fun observeHints(): String = ""
                override suspend fun executeSteps(steps: List<ActionStep>): String {
                    executed.addAll(steps)
                    return "Scrolled"
                }
                override fun ragContextFor(text: String): String = ""
            }

            val answer = client.ask("Scroll the list", cb)
            assertEquals("Scrolled down.", answer)
            assertEquals(1, executed.size)
            assertEquals(400, executed[0].dy)
            assertEquals(2, captureCount)

            // Pure follow-up skips screen capture completely
            val follow = client.ask("Can you repeat your last answer?", cb)
            assertEquals("I said I scrolled down.", follow)
            assertEquals(2, captureCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun geminiLiveWireUsesQueryKeyAuthOrderedTurnsAndInlineToolJpeg() {
        val wire = GeminiLiveWire.googleDirect(
            apiKey = "AIzaSyTestLiveKey1234",
            model = "gemini-2.5-flash-native-audio-preview-12-2025"
        )
        assertTrue("Google Live BidiGenerateContent WS requires ?key= auth", wire.url.contains("?key=AIzaSyTestLiveKey1234"))
        assertTrue("Google Live WS must not send unsupported x-goog-api-key header", wire.headers.isEmpty())

        val setupJson = JSONObject(wire.setupMessage("handle_1"))
        val setup = setupJson.getJSONObject("setup")
        assertEquals("handle_1", setup.getJSONObject("sessionResumption").getString("handle"))
        val fn = setup.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations").getJSONObject(0)
        assertEquals("NON_BLOCKING", fn.getString("behavior"))

        // Ordered text + image turn
        val turnMsg = JSONObject(wire.textMessages("Open settings", "JPEGDATA").single())
        val parts = turnMsg.getJSONObject("clientContent").getJSONArray("turns").getJSONObject(0).getJSONArray("parts")
        assertEquals("JPEGDATA", parts.getJSONObject(0).getJSONObject("inlineData").getString("data"))
        assertEquals("Open settings", parts.getJSONObject(1).getString("text"))

        // Inline JPEG inside final functionResponse.parts
        val toolResp = JSONObject(
            wire.toolResultMessages(listOf(Triple("id1", "desktop", "Tapped")), "FRESHJPEG", finishedSilent = false).single()
        )
        val fr = toolResp.getJSONObject("toolResponse").getJSONArray("functionResponses").getJSONObject(0)
        assertEquals("FRESHJPEG", fr.getJSONArray("parts").getJSONObject(0).getJSONObject("inlineData").getString("data"))

        // Tool cancellation & goAway parsing
        val ev = wire.parseEvent(JSONObject("""{"toolCallCancellation":{"ids":["id1"]},"goAway":{}}"""))
        assertTrue(ev.goAway)
        assertEquals(listOf("id1"), ev.cancelledCallIds)
    }

    @Test
    fun geminiLiveClientExecutesToolCallAndAttachesInlineJpegOverWebSocket() = runTest {
        val server = MockWebServer()
        val toolResponseReceived = CompletableDeferred<String>()
        val replyDone = CompletableDeferred<String>()

        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val obj = JSONObject(text)
                    when {
                        obj.has("setup") -> {
                            webSocket.send("""{"setupComplete":{}}""")
                        }
                        obj.has("clientContent") -> {
                            webSocket.send(
                                """{"toolCall":{"functionCalls":[{"id":"fc_1","name":"desktop","args":{"steps":[{"action":"scroll","dy":300,"effect":"none"}]}}]}}"""
                            )
                        }
                        obj.has("toolResponse") -> {
                            toolResponseReceived.complete(text)
                            webSocket.send(
                                """{"serverContent":{"outputTranscription":{"text":"All done."},"turnComplete":true}}"""
                            )
                        }
                    }
                }
            })
        )
        server.start()
        try {
            val wsUrl = server.url("/ws").toString().replaceFirst("http://", "ws://")
            val wire = GeminiLiveWire.googleDirect(
                apiKey = "AIzaSyLiveMockKey1234",
                model = "gemini-4-live",
                overrideUrl = wsUrl
            )
            val ranSteps = mutableListOf<ActionStep>()
            val client = GeminiLiveClient(
                wire = wire,
                callbacks = object : LiveClientCallbacks {
                    override fun onStatus(status: String) {}
                    override fun onTranscript(speaker: String, accumulatedText: String) {}
                    override fun onReplyDone(reply: String) { replyDone.complete(reply) }
                    override fun onAudioOutputPcm(pcmBytes: ByteArray) {}
                    override fun onAudioFlush() {}
                    override fun onError(message: String) { replyDone.completeExceptionally(IllegalStateException(message)) }
                    override suspend fun captureFreshFrameBase64(isBackground: Boolean): String = "MOCKJPEG"
                    override suspend fun observeHints(): String = ""
                    override suspend fun executeSteps(steps: List<ActionStep>): String {
                        ranSteps.addAll(steps)
                        return "Scrolled"
                    }
                    override fun ragContextFor(text: String): String = ""
                }
            )

            client.connect()
            client.sendText("Scroll a bit")

            val rawToolResp = toolResponseReceived.await()
            assertTrue(rawToolResp.contains("MOCKJPEG"))
            assertEquals("All done.", replyDone.await())
            assertEquals(1, ranSteps.size)
            assertEquals(300, ranSteps[0].dy)
            client.close()
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun geminiLiveClientHandlesNonBlockingIntermediateTurnCompleteAndOpenAiRealtimeWorks() = runTest {
        val server = MockWebServer()
        val done = CompletableDeferred<String>()
        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val obj = JSONObject(text)
                    when {
                        obj.has("setup") -> webSocket.send("""{"setupComplete":{}}""")
                        obj.has("clientContent") -> {
                            // Emit NON_BLOCKING toolCall immediately followed by originating turnComplete
                            webSocket.send(
                                """{"toolCall":{"functionCalls":[{"id":"fc_nb","name":"desktop","args":{"steps":[{"action":"wait","effect":"none"}]}}]}}"""
                            )
                            webSocket.send("""{"serverContent":{"turnComplete":true}}""")
                        }
                        obj.has("toolResponse") -> {
                            webSocket.send(
                                """{"serverContent":{"outputTranscription":{"text":"Completed non-blocking."},"turnComplete":true}}"""
                            )
                        }
                    }
                }
            })
        )
        server.start()
        try {
            val wsUrl = server.url("/ws-nb").toString().replaceFirst("http://", "ws://")
            val wire = GeminiLiveWire.googleDirect("AIzaSyLiveMockKey9999", "gemini-4-live", overrideUrl = wsUrl)
            val client = GeminiLiveClient(
                wire = wire,
                callbacks = object : LiveClientCallbacks {
                    override fun onStatus(status: String) {}
                    override fun onTranscript(speaker: String, accumulatedText: String) {}
                    override fun onReplyDone(reply: String) { done.complete(reply) }
                    override fun onAudioOutputPcm(pcmBytes: ByteArray) {}
                    override fun onAudioFlush() {}
                    override fun onError(message: String) { done.completeExceptionally(IllegalStateException(message)) }
                    override suspend fun captureFreshFrameBase64(isBackground: Boolean): String = "JPEG2"
                    override suspend fun observeHints(): String = ""
                    override suspend fun executeSteps(steps: List<ActionStep>): String {
                        kotlinx.coroutines.delay(50)
                        return "Waited"
                    }
                    override fun ragContextFor(text: String): String = ""
                }
            )
            client.connect()
            client.sendText("Wait once")
            assertEquals("Completed non-blocking.", done.await())
            client.close()
        } finally {
            server.shutdown()
        }

        // OpenAI Realtime WebSocket handshake + text reply verification
        val oaServer = MockWebServer()
        val oaDone = CompletableDeferred<String>()
        oaServer.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val obj = JSONObject(text)
                    if (obj.optString("type") == "response.create") {
                        val turn = obj.getJSONObject("response").getJSONObject("metadata").getString("turn")
                        webSocket.send("""{"type":"response.created","response":{"id":"r1","metadata":{"turn":"$turn"}}}""")
                        webSocket.send("""{"type":"response.output_text.delta","response_id":"r1","delta":"Hi from Realtime."}""")
                        webSocket.send("""{"type":"response.done","response":{"id":"r1","status":"completed","metadata":{"turn":"$turn"},"output":[]}}""")
                    }
                }
            })
        )
        oaServer.start()
        try {
            val wsUrl = oaServer.url("/v1/realtime").toString().replaceFirst("http://", "ws://")
            val oaClient = OpenAiRealtimeClient(
                apiKey = "sk-proj-mockrealtime1234",
                model = "gpt-realtime-2.1",
                callbacks = object : LiveClientCallbacks {
                    override fun onStatus(status: String) {}
                    override fun onTranscript(speaker: String, accumulatedText: String) {}
                    override fun onReplyDone(reply: String) { oaDone.complete(reply) }
                    override fun onAudioOutputPcm(pcmBytes: ByteArray) {}
                    override fun onAudioFlush() {}
                    override fun onError(message: String) { oaDone.completeExceptionally(IllegalStateException(message)) }
                    override suspend fun captureFreshFrameBase64(isBackground: Boolean): String = "OA_JPEG"
                    override suspend fun observeHints(): String = ""
                    override suspend fun executeSteps(steps: List<ActionStep>): String = "Executed"
                    override fun ragContextFor(text: String): String = ""
                },
                overrideUrl = wsUrl
            )
            oaClient.connect()
            oaClient.sendText("Say hi")
            assertEquals("Hi from Realtime.", oaDone.await())
            oaClient.close()
        } finally {
            oaServer.shutdown()
        }
    }

    @Test
    fun baseInstructionsExposeAndroidPowerToolsAndLiveBackgroundCaptureDoesNotFlickerOverlay() = runTest {
        // Verify LLM instructions expose all Android 1-step power tools & capture actions
        for (tool in listOf("set_alarm", "set_timer", "toggle_flashlight", "dial_contact", "calendar_event", "copy_region", "record")) {
            assertTrue("BASE_INSTRUCTIONS missing $tool", ChatCompletionsClient.BASE_INSTRUCTIONS.contains(tool))
        }

        // Verify GeminiLiveClient background video ticks pass isBackground=true (preventing pill flicker)
        val server = MockWebServer()
        val bgCaptureFlag = CompletableDeferred<Boolean>()
        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (JSONObject(text).has("setup")) {
                        webSocket.send("""{"setupComplete":{}}""")
                    }
                }
            })
        )
        server.start()
        try {
            val wsUrl = server.url("/ws-bg").toString().replaceFirst("http://", "ws://")
            val wire = GeminiLiveWire.googleDirect("AIzaSyBgCheck123456", "gemini-2.5-flash", overrideUrl = wsUrl)
            val client = GeminiLiveClient(
                wire = wire,
                callbacks = object : LiveClientCallbacks {
                    override fun onStatus(status: String) {}
                    override fun onTranscript(speaker: String, accumulatedText: String) {}
                    override fun onReplyDone(reply: String) {}
                    override fun onAudioOutputPcm(pcmBytes: ByteArray) {}
                    override fun onAudioFlush() {}
                    override fun onError(message: String) {}
                    override suspend fun captureFreshFrameBase64(isBackground: Boolean): String {
                        if (!bgCaptureFlag.isCompleted) bgCaptureFlag.complete(isBackground)
                        return "BG_FRAME"
                    }
                    override suspend fun observeHints(): String = ""
                    override suspend fun executeSteps(steps: List<ActionStep>): String = "OK"
                    override fun ragContextFor(text: String): String = ""
                }
            )
            client.connect()
            client.sendAudioChunk("AAAA")
            assertTrue("Background video loop must pass isBackground=true", bgCaptureFlag.await())
            client.close()
        } finally {
            server.shutdown()
        }

        // Verify OpenAiRealtimeClient reports invalid tool args via onError instead of crashing coroutine
        val badToolServer = MockWebServer()
        val errReceived = CompletableDeferred<String>()
        badToolServer.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val obj = JSONObject(text)
                    if (obj.optString("type") == "response.create") {
                        val turn = obj.getJSONObject("response").getJSONObject("metadata").getString("turn")
                        webSocket.send(
                            """{"type":"response.done","response":{"id":"r_bad","status":"completed","metadata":{"turn":"$turn"},"output":[{"type":"function_call","call_id":"bad_1","name":"desktop","arguments":"{\"steps\":[{\"action\":\"nonexistent_action\"}]}"}]}}"""
                        )
                    }
                }
            })
        )
        badToolServer.start()
        try {
            val wsUrl = badToolServer.url("/v1/realtime").toString().replaceFirst("http://", "ws://")
            val oaClient = OpenAiRealtimeClient(
                apiKey = "sk-proj-badtooltest123",
                model = "gpt-realtime",
                callbacks = object : LiveClientCallbacks {
                    override fun onStatus(status: String) {}
                    override fun onTranscript(speaker: String, accumulatedText: String) {}
                    override fun onReplyDone(reply: String) {}
                    override fun onAudioOutputPcm(pcmBytes: ByteArray) {}
                    override fun onAudioFlush() {}
                    override fun onError(message: String) {
                        if (!errReceived.isCompleted) errReceived.complete(message)
                    }
                    override suspend fun captureFreshFrameBase64(isBackground: Boolean): String = "FRAME"
                    override suspend fun observeHints(): String = ""
                    override suspend fun executeSteps(steps: List<ActionStep>): String = "OK"
                    override fun ragContextFor(text: String): String = ""
                },
                overrideUrl = wsUrl
            )
            oaClient.connect()
            oaClient.sendText("Trigger malformed tool")
            val errMsg = errReceived.await()
            assertTrue("Expected error reported gracefully, got: $errMsg", errMsg.isNotBlank())
            oaClient.close()
        } finally {
            badToolServer.shutdown()
        }
    }
}
