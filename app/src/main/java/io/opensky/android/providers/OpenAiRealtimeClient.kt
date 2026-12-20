package io.opensky.android.providers

import io.opensky.android.commands.ActionValidator
import io.opensky.android.commands.LanguagePhrases
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * OpenAI Realtime WebSocket session client (`gpt-realtime`) with generation guards,
 * serialized tool execution, 15s connect timeout, and 30s turn watchdog.
 */
class OpenAiRealtimeClient(
    private val apiKey: String,
    private val model: String = "gpt-realtime",
    private val language: String = "auto",
    private val preferences: String = "",
    private val callbacks: LiveClientCallbacks,
    private val httpClient: OkHttpClient = GeminiLiveClient.sharedWsClient(),
    private val overrideUrl: String? = null
) : LiveSessionClient {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val toolMutex = Mutex()
    private val generation = AtomicInteger(0)
    private val seenCallIds = HashSet<String>()

    @Volatile private var socket: WebSocket? = null
    @Volatile private var ready = false
    @Volatile private var closed = false
    @Volatile private var pendingResponse = false
    @Volatile private var currentResponseId: String? = null
    @Volatile private var rounds = 0
    @Volatile private var replyBuf = StringBuilder()
    private var deadlineJob: Job? = null

    override val inputSampleRate: Int = 24000
    override val isConnected: Boolean get() = ready && !closed && socket != null

    private fun armDeadline(gen: Int) {
        deadlineJob?.cancel()
        deadlineJob = scope.launch {
            delay(GeminiLiveClient.TURN_DEADLINE_MS)
            if (!closed && pendingResponse && generation.get() == gen) {
                pendingResponse = false
                socket?.send("""{"type":"response.cancel"}""")
                callbacks.onError("OpenAI Realtime timed out. Try again.")
            }
        }
    }

    override suspend fun connect() = withContext(Dispatchers.IO) {
        if (closed || (ready && socket != null)) return@withContext
        val deferred = CompletableDeferred<Unit>()
        val socketFailed = AtomicBoolean(false)
        val url = overrideUrl ?: ("wss://api.openai.com/v1/realtime?model=" + URLEncoder.encode(model, "UTF-8"))
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${apiKey.trim()}")
            .build()

        val ws = httpClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (closed || socketFailed.get()) {
                    webSocket.close(1000, "Closed")
                    return
                }
                socket = webSocket
                val toolObj = JSONObject()
                    .put("type", "function")
                    .put("name", ActionValidator.TOOL_NAME)
                    .put("description", ActionValidator.TOOL_DESCRIPTION)
                    .put("parameters", ActionValidator.desktopToolSchema())

                val sessionObj = JSONObject()
                    .put("type", "realtime")
                    .put("output_modalities", JSONArray().put("text"))
                    .put(
                        "instructions",
                        ChatCompletionsClient.BASE_INSTRUCTIONS + "\n" +
                            LanguagePhrases.languageInstructions(language) +
                            if (preferences.isNotBlank()) "\nUser preferences: $preferences" else ""
                    )
                    .put("tools", JSONArray().put(toolObj))
                    .put(
                        "audio",
                        JSONObject().put(
                            "input",
                            JSONObject()
                                .put("format", JSONObject().put("type", "audio/pcm").put("rate", 24000))
                                .put(
                                    "turn_detection",
                                    JSONObject()
                                        .put("type", "server_vad")
                                        .put("silence_duration_ms", 270)
                                        .put("prefix_padding_ms", 300)
                                        .put("create_response", false)
                                        .put("interrupt_response", false)
                                )
                        )
                    )
                webSocket.send(JSONObject().put("type", "session.update").put("session", sessionObj).toString())
                ready = true
                if (!deferred.isCompleted) deferred.complete(Unit)
                callbacks.onStatus("Connected · Ready")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!closed) handleMessage(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                socketFailed.set(true)
                socket = null
                ready = false
                if (closed) return
                val msg = when (response?.code) {
                    401 -> "Check your OpenAI API key."
                    403 -> "Check your OpenAI API key and Realtime model access."
                    429 -> "OpenAI rate limit or quota reached."
                    else -> "OpenAI Realtime connection failed."
                }
                if (!deferred.isCompleted) deferred.completeExceptionally(IllegalStateException(msg))
                callbacks.onError(msg)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                socketFailed.set(true)
                socket = null
                ready = false
                if (!closed) callbacks.onError("Disconnected. Try again.")
            }
        })
        if (!closed && !socketFailed.get()) {
            socket = ws
        } else {
            ws.close(1000, "Closed")
        }
        try {
            withTimeout(GeminiLiveClient.CONNECT_TIMEOUT_MS) { deferred.await() }
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            socketFailed.set(true)
            socket?.close(1000, "Connect timeout")
            socket = null
            ready = false
            throw IllegalStateException("OpenAI Realtime connection timed out. Check your network and API key.")
        }
    }

    private fun handleMessage(raw: String) {
        val e = try { JSONObject(raw) } catch (_: Exception) { return }
        when (e.optString("type")) {
            "error" -> {
                val code = e.optJSONObject("error")?.optString("code")
                if (code != "response_cancel_not_active") {
                    callbacks.onError(e.optJSONObject("error")?.optString("message") ?: "OpenAI Realtime error.")
                }
            }
            "input_audio_buffer.speech_started" -> {
                interrupt()
                callbacks.onStatus("Listening…")
            }
            "input_audio_buffer.committed" -> {
                val g = generation.get()
                rounds = 0
                scope.launch { respondWithFreshScreen(g, null) }
            }
            "response.created" -> {
                val resp = e.optJSONObject("response")
                if (resp?.optJSONObject("metadata")?.optString("turn") == generation.get().toString()) {
                    currentResponseId = resp.optString("id")
                }
            }
            "response.output_text.delta" -> {
                if (pendingResponse && currentResponseId == e.optString("response_id")) {
                    replyBuf.append(e.optString("delta"))
                    callbacks.onTranscript("Skyhand", replyBuf.toString())
                }
            }
            "response.done" -> {
                val g = generation.get()
                val resp = e.optJSONObject("response") ?: return
                if (resp.optJSONObject("metadata")?.optString("turn") != g.toString() || !pendingResponse) return
                pendingResponse = false
                if (resp.optString("status") != "completed") {
                    callbacks.onError("Response interrupted.")
                    return
                }
                val output = resp.optJSONArray("output") ?: JSONArray()
                val calls = mutableListOf<LiveFunctionCall>()
                for (i in 0 until output.length()) {
                    val item = output.optJSONObject(i) ?: continue
                    if (item.optString("type") == "function_call") {
                        val args = try { JSONObject(item.optString("arguments")) } catch (_: Exception) { JSONObject() }
                        calls.add(LiveFunctionCall(item.optString("call_id"), item.optString("name"), args))
                    }
                }
                if (calls.isEmpty()) {
                    deadlineJob?.cancel()
                    callbacks.onReplyDone(replyBuf.toString().trim().ifEmpty { "Done" })
                    return
                }
                if (++rounds > GeminiLiveClient.MAX_ROUNDS) {
                    deadlineJob?.cancel()
                    callbacks.onError("Paused after ${GeminiLiveClient.MAX_ROUNDS} steps. Ask to continue.")
                    return
                }
                deadlineJob?.cancel()
                scope.launch {
                    toolMutex.withLock {
                        for (c in calls) {
                            if (closed || generation.get() != g) return@withLock
                            if (c.name != ActionValidator.TOOL_NAME || c.id.isBlank() || !seenCallIds.add(c.id)) {
                                callbacks.onError("Invalid or duplicate Realtime tool call.")
                                return@withLock
                            }
                            val steps = try {
                                ActionValidator.parseStepsFromJson(c.args)
                            } catch (ex: Exception) {
                                callbacks.onError(ex.message ?: "Invalid tool steps from OpenAI Realtime.")
                                return@withLock
                            }
                            val out = try {
                                callbacks.executeSteps(steps)
                            } catch (ex: Exception) {
                                "Stopped: ${ex.message}"
                            }
                            if (closed || generation.get() != g) return@withLock
                            val itemObj = JSONObject()
                                .put("type", "function_call_output")
                                .put("call_id", c.id)
                                .put("output", out.ifBlank { "Executed" })
                            socket?.send(JSONObject().put("type", "conversation.item.create").put("item", itemObj).toString())
                        }
                        respondWithFreshScreen(g, null)
                    }
                }
            }
        }
    }

    private suspend fun respondWithFreshScreen(g: Int, text: String?) {
        callbacks.onStatus("Looking…")
        val jpeg = callbacks.captureFreshFrameBase64()
        if (closed || generation.get() != g) return
        val hint = callbacks.observeHints()
        if (closed || generation.get() != g) return
        val content = JSONArray()
        if (!jpeg.isNullOrEmpty()) {
            content.put(JSONObject().put("type", "input_image").put("image_url", "data:image/jpeg;base64,$jpeg"))
        }
        if (hint.isNotEmpty()) content.put(JSONObject().put("type", "input_text").put("text", hint))
        if (!text.isNullOrBlank()) {
            val rag = callbacks.ragContextFor(text)
            val full = if (rag.isNotEmpty()) "$text\n[Local Memory: $rag]" else text
            content.put(JSONObject().put("type", "input_text").put("text", full))
        }
        if (content.length() > 0) {
            val item = JSONObject().put("type", "message").put("role", "user").put("content", content)
            socket?.send(JSONObject().put("type", "conversation.item.create").put("item", item).toString())
        }
        if (rounds == 0) seenCallIds.clear()
        currentResponseId = null
        pendingResponse = true
        replyBuf = StringBuilder()
        val reqResp = JSONObject()
            .put("type", "response.create")
            .put("response", JSONObject().put("metadata", JSONObject().put("turn", g.toString())))
        socket?.send(reqResp.toString())
        armDeadline(g)
        callbacks.onStatus("Thinking…")
    }

    override fun sendAudioChunk(pcmBase64: String) {
        if (closed || !ready) return
        val ws = socket ?: return
        if (ws.queueSize() > GeminiLiveClient.MAX_WS_QUEUE_BYTES) return
        ws.send("""{"type":"input_audio_buffer.append","audio":"$pcmBase64"}""")
    }

    override suspend fun sendText(text: String) {
        if (closed) return
        if (!ready) connect()
        interrupt()
        rounds = 0
        respondWithFreshScreen(generation.get(), text)
    }

    override fun interrupt() {
        generation.incrementAndGet()
        deadlineJob?.cancel()
        if (pendingResponse) {
            socket?.send("""{"type":"response.cancel"}""")
            pendingResponse = false
        }
    }

    override fun close() {
        closed = true
        ready = false
        generation.incrementAndGet()
        deadlineJob?.cancel()
        socket?.close(1000, "User stopped")
        socket = null
        scope.cancel()
    }
}
