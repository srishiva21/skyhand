package io.opensky.android.providers

import io.opensky.android.commands.ActionStep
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * OpenAI Realtime WebSocket session client (`gpt-realtime`) with single-flight connect,
 * socket-generation guards, full batch validation before execution, barge-in flush,
 * and 30s turn watchdog paused during approvals.
 */
class OpenAiRealtimeClient(
    private val apiKey: String,
    private val model: String = "gpt-realtime",
    private val language: String = "auto",
    private val preferences: String = "",
    private val callbacks: LiveClientCallbacks,
    private val httpClient: OkHttpClient = SharedHttpPool.webSocketClient,
    private val overrideUrl: String? = null
) : LiveSessionClient {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectMutex = Mutex()
    private val toolMutex = Mutex()
    private val generation = AtomicInteger(0)
    private val socketGen = AtomicLong(0L)
    private val seenCallIds = ConcurrentHashMap.newKeySet<String>()
    private val replyLock = Any()
    private val replyBuf = StringBuilder()

    @Volatile private var socket: WebSocket? = null
    @Volatile private var ready = false
    @Volatile private var closed = false
    @Volatile private var pendingResponse = false
    @Volatile private var currentResponseId: String? = null
    @Volatile private var rounds = 0
    @Volatile private var readyDeferred: CompletableDeferred<Unit>? = null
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
        val deferred = connectMutex.withLock {
            if (closed || (ready && socket != null)) return@withContext
            val existing = readyDeferred
            if (existing != null && !existing.isCompleted) {
                existing
            } else {
                CompletableDeferred<Unit>().also { d ->
                    readyDeferred = d
                    openSocket(d)
                }
            }
        }
        try {
            withTimeout(GeminiLiveClient.CONNECT_TIMEOUT_MS) { deferred.await() }
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            socketGen.incrementAndGet()
            socket?.close(1000, "Connect timeout")
            socket = null; ready = false
            throw IllegalStateException("OpenAI Realtime connection timed out. Check your network and API key.")
        }
    }

    private fun openSocket(deferred: CompletableDeferred<Unit>) {
        val sGen = socketGen.incrementAndGet()
        val socketFailed = AtomicBoolean(false)
        val url = overrideUrl ?: ("wss://api.openai.com/v1/realtime?model=" + URLEncoder.encode(model, "UTF-8"))
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${ProviderCatalog.sanitizeKeyInput(apiKey)}")
            .build()

        val ws = httpClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (socketGen.get() != sGen || closed || socketFailed.get()) {
                    webSocket.close(1000, "Closed"); return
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
                if (model.startsWith("gpt-realtime-2.1")) {
                    sessionObj.put("reasoning", JSONObject().put("effort", "low"))
                }
                webSocket.send(JSONObject().put("type", "session.update").put("session", sessionObj).toString())
                ready = true
                if (!deferred.isCompleted) deferred.complete(Unit)
                callbacks.onStatus("Connected · Ready")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (socketGen.get() == sGen && !closed) handleMessage(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                socketFailed.set(true)
                if (socketGen.get() != sGen) return
                socket = null; ready = false
                if (closed) return
                val msg = when (response?.code) {
                    401 -> "Check your OpenAI API key."
                    403 -> "Check your OpenAI API key and Realtime model access."
                    429 -> "OpenAI rate limit or quota reached."
                    else -> "OpenAI Realtime connection failed."
                }
                if (!deferred.isCompleted) deferred.completeExceptionally(IllegalStateException(msg))
                else callbacks.onError(msg)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                socketFailed.set(true)
                if (socketGen.get() != sGen) return
                socket = null; ready = false
                if (closed) return
                val msg = "Disconnected. Try again."
                if (!deferred.isCompleted) deferred.completeExceptionally(IllegalStateException(msg))
                else callbacks.onError(msg)
            }
        })
        if (socketGen.get() == sGen && !closed && !socketFailed.get()) socket = ws
        else ws.close(1000, "Closed")
    }

    private fun handleMessage(raw: String) {
        val e = try { JSONObject(raw) } catch (_: Exception) { return }
        when (e.optStringOrNull("type")) {
            "error" -> {
                val errObj = e.optJSONObject("error")
                val code = errObj?.optStringOrNull("code")
                if (code != "response_cancel_not_active") {
                    pendingResponse = false; deadlineJob?.cancel()
                    callbacks.onError(errObj?.optStringOrNull("message") ?: "OpenAI Realtime error.")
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
                if (resp?.optJSONObject("metadata")?.optStringOrNull("turn") == generation.get().toString()) {
                    currentResponseId = resp.optStringOrNull("id")
                }
            }
            "response.output_text.delta" -> {
                if (pendingResponse && currentResponseId == e.optStringOrNull("response_id")) {
                    val delta = e.optStringSafe("delta")
                    if (delta.isNotEmpty()) {
                        val txt = synchronized(replyLock) { replyBuf.append(delta); replyBuf.toString() }
                        callbacks.onTranscript("Skyhand", txt)
                    }
                }
            }
            "response.done" -> {
                val g = generation.get()
                val resp = e.optJSONObject("response") ?: return
                val respId = resp.optStringOrNull("id")
                if (resp.optJSONObject("metadata")?.optStringOrNull("turn") != g.toString() || !pendingResponse) return
                if (currentResponseId != null && respId != null && respId != currentResponseId) return
                pendingResponse = false
                if (resp.optStringSafe("status") != "completed") {
                    deadlineJob?.cancel()
                    val detail = resp.optJSONObject("status_details")?.optJSONObject("error")?.optStringOrNull("message")
                    callbacks.onError(detail ?: "Response interrupted.")
                    return
                }
                val output = resp.optJSONArray("output") ?: JSONArray()
                val calls = mutableListOf<LiveFunctionCall>()
                for (i in 0 until output.length()) {
                    val item = output.optJSONObject(i) ?: continue
                    if (item.optStringOrNull("type") == "function_call") {
                        if (item.optStringSafe("status", "completed") != "completed") {
                            deadlineJob?.cancel()
                            callbacks.onError("Incomplete Realtime tool call.")
                            return
                        }
                        val args = try {
                            JSONObject(item.optStringSafe("arguments"))
                        } catch (_: Exception) {
                            deadlineJob?.cancel()
                            callbacks.onError("Invalid tool arguments from OpenAI Realtime.")
                            return
                        }
                        calls.add(LiveFunctionCall(item.optStringSafe("call_id"), item.optStringSafe("name"), args))
                    }
                }
                if (calls.isEmpty()) {
                    deadlineJob?.cancel()
                    val finalReply = synchronized(replyLock) { replyBuf.toString().trim().ifEmpty { "Done" } }
                    callbacks.onReplyDone(finalReply)
                    return
                }
                if (++rounds > GeminiLiveClient.MAX_ROUNDS) {
                    deadlineJob?.cancel()
                    callbacks.onError("Paused after ${GeminiLiveClient.MAX_ROUNDS} steps. Ask to continue.")
                    return
                }
                deadlineJob?.cancel()
                dispatchValidatedCalls(g, calls)
            }
        }
    }

    private fun dispatchValidatedCalls(g: Int, calls: List<LiveFunctionCall>) {
        scope.launch {
            toolMutex.withLock {
                if (closed || generation.get() != g) return@withLock
                // Validate EVERY call in the batch BEFORE executing call 0
                val batchIds = HashSet<String>()
                val parsed = mutableListOf<Pair<LiveFunctionCall, List<ActionStep>>>()
                for (c in calls) {
                    if (c.name != ActionValidator.TOOL_NAME || c.id.isBlank() ||
                        c.id in seenCallIds || !batchIds.add(c.id)
                    ) {
                        callbacks.onError("Invalid or duplicate Realtime tool call.")
                        return@withLock
                    }
                    val steps = try {
                        ActionValidator.parseStepsFromJson(c.args)
                    } catch (ex: Exception) {
                        callbacks.onError(ex.message ?: "Invalid tool steps from OpenAI Realtime.")
                        return@withLock
                    }
                    parsed.add(c to steps)
                }
                for ((c, _) in parsed) seenCallIds.add(c.id)

                for ((c, steps) in parsed) {
                    if (closed || generation.get() != g) return@withLock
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
        synchronized(replyLock) { replyBuf.setLength(0) }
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
        callbacks.onAudioFlush()
        if (pendingResponse) {
            socket?.send("""{"type":"response.cancel"}""")
            pendingResponse = false
        }
    }

    override fun close() {
        closed = true; ready = false
        generation.incrementAndGet()
        socketGen.incrementAndGet()
        deadlineJob?.cancel()
        socket?.close(1000, "User stopped")
        socket = null
        readyDeferred?.cancel()
        scope.cancel()
    }
}
