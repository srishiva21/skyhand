package io.opensky.android.providers

import io.opensky.android.commands.ActionStep
import io.opensky.android.commands.ActionValidator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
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
import okio.ByteString
import org.json.JSONObject
import java.io.IOException
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Full-duplex GeminiLiveClient supporting Google Gemini Live and OpenRouter Live WebSockets.
 */
class GeminiLiveClient(
    private val wire: LiveWireProtocol,
    private val callbacks: LiveClientCallbacks,
    private val speakRepliesProvider: () -> Boolean = { true },
    private val httpClient: OkHttpClient = SharedHttpPool.webSocketClient
) : LiveSessionClient {

    constructor(
        wire: LiveWireProtocol, callbacks: LiveClientCallbacks, speakReplies: Boolean,
        httpClient: OkHttpClient = SharedHttpPool.webSocketClient
    ) : this(wire, callbacks, { speakReplies }, httpClient)

    companion object {
        const val MAX_ROUNDS = 20
        const val CONNECT_TIMEOUT_MS = 15_000L
        const val TURN_DEADLINE_MS = 30_000L
        const val MAX_WS_QUEUE_BYTES = 128_000L
        const val BACKGROUND_FRAME_INTERVAL_MS = 1000L
        private val SILENT_FINISH_ACTIONS = setOf(
            "label", "box", "line", "set_alarm", "set_timer", "toggle_flashlight",
            "control_media", "go_back", "go_home", "recents", "notifications"
        )
        fun sharedWsClient(): OkHttpClient = SharedHttpPool.webSocketClient
    }

    private data class TurnState(
        val id: Long, @Volatile var preparing: Boolean = false, @Volatile var rounds: Int = 0,
        val heard: StringBuilder = StringBuilder(), val reply: StringBuilder = StringBuilder(),
        @Volatile var previousBatchKey: String? = null, @Volatile var skippedRepeat: Boolean = false,
        val pendingCallIds: MutableSet<String> = ConcurrentHashMap.newKeySet(),
        val seenCallIds: MutableSet<String> = ConcurrentHashMap.newKeySet(), @Volatile var toolTurn: Boolean = false
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectMutex = Mutex()
    private val toolMutex = Mutex()
    private val connectionGen = AtomicLong(0L)
    private val turnSeq = AtomicLong(0L)
    private val serviceLabel = if (wire.isDirectGoogle) "Gemini Live" else "OpenRouter Live"

    @Volatile private var socket: WebSocket? = null
    @Volatile private var ready = false
    @Volatile private var closed = false
    @Volatile private var streamingAudio = false
    @Volatile private var renewPending = false
    @Volatile private var resumptionHandle: String? = null
    @Volatile private var currentTurn: TurnState? = null
    @Volatile private var lastFrameHash: Int = 0

    @Volatile private var readyDeferred: CompletableDeferred<Unit>? = null
    private var deadlineJob: Job? = null
    private var videoJob: Job? = null

    override val inputSampleRate: Int get() = wire.inputSampleRate
    override val isConnected: Boolean get() = ready && !closed && socket != null

    override suspend fun connect() = withContext(Dispatchers.IO) {
        if (closed || (ready && socket != null)) return@withContext
        val deferred = connectMutex.withLock {
            if (closed || (ready && socket != null)) return@withContext
            val existing = readyDeferred
            if (existing != null && !existing.isCompleted) existing
            else CompletableDeferred<Unit>().also { d -> readyDeferred = d; openSocket(d, attempt = 0) }
        }
        try {
            withTimeout(CONNECT_TIMEOUT_MS) { deferred.await() }
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            connectionGen.incrementAndGet(); socket?.close(1000, "Connect timeout"); socket = null; ready = false
            throw IllegalStateException("$serviceLabel connection timed out. Check your network and API key.")
        }
    }

    private fun openSocket(deferred: CompletableDeferred<Unit>, attempt: Int) {
        if (closed) { deferred.complete(Unit); return }
        ready = false
        val gen = connectionGen.incrementAndGet()
        val socketFailed = AtomicBoolean(false)
        callbacks.onStatus("Connecting…")

        val reqBuilder = Request.Builder().url(wire.url)
        for ((k, v) in wire.headers) reqBuilder.header(k, v)

        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (connectionGen.get() != gen || closed || socketFailed.get()) {
                    webSocket.close(1000, "Superseded"); return
                }
                socket = webSocket
                if (wire.isDirectGoogle) webSocket.send(wire.setupMessage(resumptionHandle))
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (connectionGen.get() == gen && !closed) handleRawJson(text, webSocket, deferred)
            }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (connectionGen.get() == gen && !closed) handleRawJson(bytes.utf8(), webSocket, deferred)
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                socketFailed.set(true)
                if (connectionGen.get() != gen) return
                socket = null; ready = false
                if (closed) return
                val transient = !deferred.isCompleted && attempt == 0 &&
                    (response?.code == 503 || t is IOException && response == null)
                if (transient) {
                    scope.launch { delay(400); if (!closed && !deferred.isCompleted) openSocket(deferred, 1) }
                    return
                }
                val msg = when (response?.code) {
                    401 -> "Check your API key."
                    402 -> "OpenRouter needs more credits."
                    403 -> "Check your API key and access to this Live model."
                    429 -> "$serviceLabel rate limit reached. Try again shortly."
                    503 -> "$serviceLabel is temporarily unavailable. Try again shortly."
                    else -> "$serviceLabel connection failed. Check your network and API key."
                }
                failConnection(deferred, msg)
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                socketFailed.set(true)
                if (connectionGen.get() != gen) return
                socket = null; ready = false
                if (closed) return
                val msg = if (code == 1007 || code == 1008) "Check your API key and Live model access ($code)."
                else "Live session disconnected."
                failConnection(deferred, msg)
            }
        }
        val ws = httpClient.newWebSocket(reqBuilder.build(), listener)
        if (connectionGen.get() == gen && !closed && !socketFailed.get()) socket = ws
        else ws.close(1000, "Superseded")
    }

    private fun failConnection(deferred: CompletableDeferred<Unit>, msg: String) {
        if (!deferred.isCompleted) deferred.completeExceptionally(IllegalStateException(msg))
        else callbacks.onError(msg)
    }

    private fun handleRawJson(raw: String, ws: WebSocket, deferred: CompletableDeferred<Unit>) {
        val json = try { JSONObject(raw) } catch (_: Exception) { return }
        val ev = wire.parseEvent(json)
        if (ev.error) {
            val msg = ev.errorMessage?.take(140)?.ifBlank { null } ?: "$serviceLabel request failed. Check model access and quota."
            if (!deferred.isCompleted) {
                connectionGen.incrementAndGet(); socket = null; ready = false; ws.close(1000, "Error")
                deferred.completeExceptionally(IllegalStateException(msg))
            } else { currentTurn = null; deadlineJob?.cancel(); callbacks.onError(msg) }
            return
        }
        if (ev.needsSetup) { ws.send(wire.setupMessage(resumptionHandle)); return }
        if (ev.hasResumeUpdate) resumptionHandle = ev.resumableHandle
        if (ev.goAway) { renewPending = true; renewIfIdle(); return }
        if (ev.ready && !ready) {
            ready = true; if (!deferred.isCompleted) deferred.complete(Unit)
            callbacks.onStatus("Connected · Ready")
            if (streamingAudio) startBackgroundVideoLoop()
            return
        }
        if (!ready) return

        if (ev.speechStarted || ev.interrupted || ev.cancelledCallIds.any { currentTurn?.pendingCallIds?.contains(it) == true }) {
            callbacks.onAudioFlush()
            if (ev.speechStarted) { startNewTurn(armTimer = false); callbacks.onStatus("Listening…") }
            else { currentTurn = null; deadlineJob?.cancel() }
            return
        }
        if (ev.speechEnded) {
            val active = currentTurn ?: if (streamingAudio) startNewTurn(armTimer = true) else null
            if (active != null && !active.preparing) armDeadline(active)
        }
        val turn = currentTurn ?: return
        if (turn.preparing) return

        if (!ev.inputTranscript.isNullOrEmpty()) {
            synchronized(turn.heard) {
                if (wire.isDirectGoogle) turn.heard.append(ev.inputTranscript)
                else { turn.heard.setLength(0); turn.heard.append(ev.inputTranscript) }
                callbacks.onTranscript("You", turn.heard.toString().trim())
            }
        }
        if (!ev.outputTranscript.isNullOrEmpty()) {
            val replyText = synchronized(turn.reply) {
                turn.reply.append(ev.outputTranscript); turn.reply.toString().trim()
            }
            callbacks.onTranscript("Skyhand", replyText)
            armDeadline(turn)
        }
        if (speakRepliesProvider() && ev.audioPcmBase64.isNotEmpty()) {
            for (b64 in ev.audioPcmBase64) {
                try { callbacks.onAudioOutputPcm(Base64.getDecoder().decode(b64)) } catch (_: Exception) {}
            }
        }
        if (ev.calls.isNotEmpty()) {
            turn.toolTurn = wire.isDirectGoogle
            for (c in ev.calls) if (c.id.isNotBlank()) turn.pendingCallIds.add(c.id)
            dispatchToolCalls(turn, ev.calls)
            return
        }
        if (ev.turnDone) {
            if (turn.toolTurn) { turn.toolTurn = false; return }
            if (turn.pendingCallIds.isNotEmpty()) return
            deadlineJob?.cancel()
            val finalReply = synchronized(turn.reply) { turn.reply.toString().trim().ifEmpty { "Done" } }
            currentTurn = null
            callbacks.onReplyDone(finalReply)
            renewIfIdle()
        }
    }

    private fun startNewTurn(armTimer: Boolean = true, preparing: Boolean = false): TurnState =
        TurnState(id = turnSeq.incrementAndGet(), preparing = preparing).also {
            currentTurn = it
            if (armTimer) armDeadline(it) else deadlineJob?.cancel()
        }

    private fun armDeadline(turn: TurnState) {
        deadlineJob?.cancel()
        deadlineJob = scope.launch {
            delay(TURN_DEADLINE_MS)
            if (currentTurn?.id == turn.id && !closed) {
                currentTurn = null
                callbacks.onError("$serviceLabel timed out. Try again.")
            }
        }
    }

    private fun dispatchToolCalls(turn: TurnState, calls: List<LiveFunctionCall>) {
        scope.launch {
            toolMutex.withLock {
                if (closed || currentTurn?.id != turn.id || calls.all { it.id in turn.seenCallIds }) return@withLock
                if (turn.rounds + calls.size > MAX_ROUNDS) {
                    currentTurn = null; deadlineJob?.cancel()
                    callbacks.onError("Paused after $MAX_ROUNDS rounds. Ask to continue."); return@withLock
                }
                val batchIds = HashSet<String>()
                val parsedBatches = mutableListOf<Pair<LiveFunctionCall, List<ActionStep>>>()
                for (c in calls) {
                    if (c.name != ActionValidator.TOOL_NAME || c.id.isBlank() ||
                        c.id in turn.seenCallIds || !batchIds.add(c.id)
                    ) {
                        callbacks.onError("Invalid or duplicate Live tool call."); return@withLock
                    }
                    val steps = try { ActionValidator.parseStepsFromJson(c.args) } catch (e: Exception) {
                        callbacks.onError(e.message ?: "Invalid tool steps."); return@withLock
                    }
                    parsedBatches.add(c to steps)
                }

                val batchKey = parsedBatches.joinToString("|") { (_, steps) -> steps.toString() }
                val hasRealAction = parsedBatches.any { (_, steps) -> steps.any { it.action != "wait" } }
                val isRepeat = hasRealAction && turn.previousBatchKey == batchKey
                if (isRepeat && turn.skippedRepeat) {
                    currentTurn = null; deadlineJob?.cancel()
                    callbacks.onReplyDone("Paused a repeated action. Ask to continue.")
                    renewIfIdle(); return@withLock
                }
                turn.previousBatchKey = batchKey; turn.skippedRepeat = isRepeat
                turn.toolTurn = wire.isDirectGoogle; turn.rounds += calls.size
                for ((c, _) in parsedBatches) { turn.seenCallIds.add(c.id); turn.pendingCallIds.add(c.id) }

                // Pause watchdog while actions/approvals run so 24s user approval doesn't trigger timeout
                deadlineJob?.cancel()
                val results = mutableListOf<Triple<String, String, String>>()
                for ((c, steps) in parsedBatches) {
                    val out = if (isRepeat) "This action already ran. The duplicate was skipped."
                    else try { callbacks.executeSteps(steps) } catch (e: Exception) { "Stopped: ${e.message ?: "Action blocked"}" }
                    if (closed || currentTurn?.id != turn.id) return@withLock
                    results.add(Triple(c.id, c.name, out.ifBlank { "Executed" }))
                }

                val singleSilent = wire.isDirectGoogle && !isRepeat && parsedBatches.size == 1 &&
                    parsedBatches[0].second.size == 1 &&
                    parsedBatches[0].second[0].action in SILENT_FINISH_ACTIONS &&
                    !results[0].third.startsWith("Stopped")
                val freshJpeg = if (singleSilent) null else callbacks.captureFreshFrameBase64()
                if (!freshJpeg.isNullOrEmpty()) lastFrameHash = freshJpeg.hashCode()
                val hints = if (singleSilent) "" else callbacks.observeHints()
                if (closed || currentTurn?.id != turn.id) return@withLock
                val finalResults = if (hints.isNotEmpty() && results.isNotEmpty()) {
                    val last = results.last()
                    results.dropLast(1) + Triple(last.first, last.second, "${last.third}\n$hints")
                } else results

                turn.pendingCallIds.clear(); turn.toolTurn = false
                if (!singleSilent) armDeadline(turn)
                val ws = socket ?: return@withLock
                for (msg in wire.toolResultMessages(finalResults, freshJpeg, finishedSilent = singleSilent)) ws.send(msg)
                if (singleSilent) {
                    val reply = results[0].third
                    currentTurn = null
                    callbacks.onReplyDone(reply)
                    renewIfIdle()
                }
            }
        }
    }

    private fun startBackgroundVideoLoop() {
        videoJob?.cancel()
        videoJob = scope.launch {
            while (isActive && !closed && ready && streamingAudio) {
                val frame = callbacks.captureFreshFrameBase64(isBackground = true)
                val ws = socket
                if (!frame.isNullOrEmpty() && ws != null && ws.queueSize() < MAX_WS_QUEUE_BYTES) {
                    val h = frame.hashCode()
                    if (h != lastFrameHash) { lastFrameHash = h; ws.send(wire.imageMessage(frame)) }
                }
                delay(BACKGROUND_FRAME_INTERVAL_MS)
            }
        }
    }

    override fun sendAudioChunk(pcmBase64: String) {
        if (closed || !ready) return
        val ws = socket ?: return
        if (!streamingAudio) { streamingAudio = true; startBackgroundVideoLoop() }
        if (ws.queueSize() <= MAX_WS_QUEUE_BYTES) ws.send(wire.audioMessage(pcmBase64))
    }

    override suspend fun sendText(text: String) {
        if (closed) return
        if (!ready) connect()
        callbacks.onAudioFlush()
        val turn = startNewTurn(armTimer = false, preparing = true)
        callbacks.onStatus("Looking…")
        val freshJpeg = callbacks.captureFreshFrameBase64()
        if (!freshJpeg.isNullOrEmpty()) lastFrameHash = freshJpeg.hashCode()
        val hints = callbacks.observeHints()
        val rag = callbacks.ragContextFor(text)
        val combined = buildString {
            if (hints.isNotEmpty()) append(hints).append('\n')
            if (rag.isNotEmpty()) append("[Local Memory: ").append(rag).append("]\n")
            append(text)
        }
        if (closed || currentTurn?.id != turn.id) return
        turn.preparing = false
        armDeadline(turn)
        callbacks.onStatus("Thinking…")
        val ws = socket ?: return
        for (msg in wire.textMessages(combined, freshJpeg)) ws.send(msg)
    }

    private fun renewIfIdle() {
        if (!renewPending || currentTurn != null || closed) return
        renewPending = false
        // Increment connectionGen BEFORE closing oldWs so its async onClosed is ignored
        connectionGen.incrementAndGet()
        val oldWs = socket; socket = null; ready = false
        oldWs?.close(1000, "GoAway refresh")
        scope.launch {
            delay(250)
            if (!closed) { CompletableDeferred<Unit>().also { readyDeferred = it; openSocket(it, 0) } }
        }
    }

    override fun interrupt() { callbacks.onAudioFlush(); currentTurn = null; deadlineJob?.cancel() }

    override fun close() {
        closed = true; ready = false; streamingAudio = false; lastFrameHash = 0
        connectionGen.incrementAndGet()
        deadlineJob?.cancel(); videoJob?.cancel(); currentTurn = null
        socket?.close(1000, "User stopped"); socket = null
        readyDeferred?.cancel(); scope.cancel()
    }
}
