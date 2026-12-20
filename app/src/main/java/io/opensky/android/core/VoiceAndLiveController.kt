package io.opensky.android.core

import io.opensky.android.commands.ActionStep
import io.opensky.android.commands.CommandParser
import io.opensky.android.commands.LocalCommands
import io.opensky.android.controls.ActionGuard
import io.opensky.android.providers.AppConfig
import io.opensky.android.providers.ConfigStore
import io.opensky.android.providers.GeminiLiveClient
import io.opensky.android.providers.GeminiLiveWire
import io.opensky.android.providers.LiveClientCallbacks
import io.opensky.android.providers.LiveSessionClient
import io.opensky.android.providers.OpenAiRealtimeClient
import io.opensky.android.providers.ProviderId
import io.opensky.android.providers.SecureKeyVault
import io.opensky.android.voice.AudioEngine
import io.opensky.android.voice.OnDeviceSpeechEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Manages full-duplex Live WebSocket sessions, microphone streaming, on-device speech recognition,
 * speculative speech-onset prefetching, TTS echo gating, and 90s idle disconnect.
 */
class VoiceAndLiveController(
    private val scope: CoroutineScope,
    private val vault: SecureKeyVault,
    private val configStore: ConfigStore,
    private val appIndex: AppIndex,
    private val localCommands: LocalCommands,
    private val captureCoordinator: CaptureCoordinator,
    private val actionGuard: ActionGuard,
    private val actionExecutor: ActionExecutor,
    private val speechOutput: SpeechOutput,
    private val audioEngine: AudioEngine?,
    private val speechRecognizer: OnDeviceSpeechEngine?,
    private val isApprovalOpen: () -> Boolean,
    private val overlayBridgeProvider: () -> OverlayBridge?,
    private val lookupRagSnippet: (String) -> String,
    private val onTaskCompleted: () -> Unit,
    private val onSpokenCommand: (String) -> Unit,
    private val onPushLog: (String, BarMode?, String?) -> Unit,
    private val onUpdateState: ((EngineUiState) -> EngineUiState) -> Unit,
    private val currentState: () -> EngineUiState
) {
    companion object {
        private const val IDLE_DISCONNECT_MS = 90_000L
    }

    @Volatile var liveClient: LiveSessionClient? = null
        private set
    private var idleTimerJob: Job? = null

    private fun buildLiveClient(cfg: AppConfig, key: String): LiveSessionClient? {
        lateinit var clientRef: LiveSessionClient
        val cb = object : LiveClientCallbacks {
            private fun isCurrent(): Boolean = liveClient === clientRef

            override fun onStatus(status: String) {
                if (!isCurrent()) return
                val m = when {
                    status.startsWith("Listening") -> BarMode.LISTENING
                    status.startsWith("Connecting") -> BarMode.CONNECTING
                    status.startsWith("Looking") || status.startsWith("Thinking") -> BarMode.WORKING
                    else -> BarMode.IDLE
                }
                onPushLog(status, m, null)
            }
            override fun onTranscript(speaker: String, accumulatedText: String) {
                if (!isCurrent()) return
                if (speaker == "You") onUpdateState { it.copy(partialTranscript = accumulatedText.take(120)) }
                else onPushLog("$speaker: ${accumulatedText.take(120)}", BarMode.REPLY, accumulatedText)
            }
            override fun onReplyDone(reply: String) {
                if (!isCurrent()) return
                val paused = reply.startsWith("Paused") || reply.startsWith("Stopped")
                if (!paused) onTaskCompleted()
                onPushLog(reply.take(120), if (paused) BarMode.PAUSED else BarMode.REPLY, reply)
                onUpdateState { it.copy(partialTranscript = "") }
                val liveCfg = configStore.get()
                if (!paused && liveCfg.provider == ProviderId.OPENAI_REALTIME && liveCfg.speakReplies) {
                    speechOutput.speak(reply, liveCfg.language)
                }
                scheduleIdleDisconnect()
            }
            override fun onAudioOutputPcm(pcmBytes: ByteArray) {
                if (isCurrent() && configStore.get().speakReplies) audioEngine?.enqueueOutputPcm(pcmBytes)
            }
            override fun onAudioFlush() {
                audioEngine?.flushOutput()
                speechOutput.stop()
            }
            override fun onError(message: String) {
                if (!isCurrent()) return
                audioEngine?.stopMic()
                clientRef.close()
                if (liveClient === clientRef) liveClient = null
                onPushLog(message, BarMode.ERROR, null)
                onUpdateState { it.copy(micActive = false, running = false) }
            }
            override suspend fun captureFreshFrameBase64(isBackground: Boolean): String? {
                if (captureCoordinator.isPrivacyShieldBlocked()) return null
                return captureCoordinator.captureJpegBase64(usePrefetch = !isBackground, hideOverlay = !isBackground)
            }
            override suspend fun observeHints(): String {
                if (captureCoordinator.isPrivacyShieldBlocked()) return ""
                return actionGuard.observe(configStore.get().shareControls)
            }
            override suspend fun executeSteps(steps: List<ActionStep>): String = actionExecutor.executeValidatedSteps(steps)
            override fun ragContextFor(text: String): String = lookupRagSnippet(text)
        }

        val built: LiveSessionClient = when (cfg.provider) {
            ProviderId.GOOGLE_LIVE -> GeminiLiveClient(
                GeminiLiveWire.googleDirect(key, cfg.activeModel(), cfg.language, cfg.customInstructions, cfg.speakReplies),
                cb,
                speakRepliesProvider = { configStore.get().speakReplies }
            )
            ProviderId.OPENROUTER_LIVE -> GeminiLiveClient(
                GeminiLiveWire.openRouterLive(key, cfg.activeModel(), cfg.language, cfg.customInstructions, cfg.speakReplies),
                cb,
                speakRepliesProvider = { configStore.get().speakReplies }
            )
            ProviderId.OPENAI_REALTIME -> OpenAiRealtimeClient(key, cfg.activeModel(), cfg.language, cfg.customInstructions, cb)
            else -> return null
        }
        clientRef = built
        return built
    }

    fun startLiveClient(cfg: AppConfig, autoStartMic: Boolean) {
        val key = vault.readKey(cfg.provider)
        if (key.isEmpty()) {
            onPushLog("Add your ${cfg.provider.serviceName} API key in Your AI.", BarMode.ERROR, null)
            onUpdateState { it.copy(running = false, micActive = false) }
            return
        }
        val client = buildLiveClient(cfg, key) ?: return
        liveClient?.close()
        liveClient = client
        scope.launch {
            try {
                client.connect()
                if (liveClient === client && autoStartMic && currentState().running) startLiveMic(client)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (liveClient === client) {
                    audioEngine?.stopMic()
                    client.close()
                    liveClient = null
                    onPushLog(e.message ?: "Live connection failed.", BarMode.ERROR, null)
                    onUpdateState { it.copy(micActive = false, running = false) }
                }
            }
        }
    }

    /**
     * Single-flight connect helper for typed commands in Live mode (zero arbitrary delay).
     */
    suspend fun ensureLiveClientConnected(cfg: AppConfig): LiveSessionClient? {
        val existing = liveClient
        if (existing != null) {
            existing.connect()
            return if (liveClient === existing) existing else null
        }
        val key = vault.readKey(cfg.provider)
        if (key.isEmpty()) {
            onPushLog("Add your ${cfg.provider.serviceName} API key in Your AI.", BarMode.ERROR, null)
            return null
        }
        val client = buildLiveClient(cfg, key) ?: return null
        liveClient = client
        client.connect()
        return if (liveClient === client) client else null
    }

    fun startLiveMic(client: LiveSessionClient) {
        cancelIdleTimer()
        val ok = audioEngine?.startMic(
            sampleRate = client.inputSampleRate,
            onChunkBase64 = { b64 ->
                if (liveClient === client && !isApprovalOpen() && !captureCoordinator.isPrivacyShieldBlocked(useCache = true)) {
                    client.sendAudioChunk(b64)
                }
            },
            onMicError = { err ->
                audioEngine?.stopMic()
                onPushLog(err, BarMode.ERROR, null)
                onUpdateState { it.copy(micActive = false) }
            }
        ) ?: false
        if (ok) onUpdateState { it.copy(micActive = true, mode = BarMode.LISTENING, statusLine = "Listening…") }
    }

    fun startOnDeviceListening() {
        val sr = speechRecognizer ?: return
        cancelIdleTimer()
        val initialLang = configStore.get().language
        sr.start(
            language = initialLang,
            continuous = true,
            isFastComplete = { partial ->
                val liveCfg = configStore.get()
                !isApprovalOpen() && !speechOutput.isSpeaking &&
                    CommandParser.isCompleteFastCommand(partial, localCommands, liveCfg.language) { appIndex.hasApp(it) }
            },
            listener = object : OnDeviceSpeechEngine.Listener {
                override fun onReady() {
                    onUpdateState { it.copy(micActive = true, mode = BarMode.LISTENING, statusLine = "Listening…") }
                }
                override fun onPartial(text: String) {
                    if (isApprovalOpen()) {
                        if (overlayBridgeProvider()?.deliverVoiceApprovalWord(text) == true) {
                            sr.discardCurrentUtterance()
                        }
                        return
                    }
                    // Gate STT while TTS speaks aloud so Skyhand doesn't interrupt/echo itself
                    if (speechOutput.isSpeaking) {
                        if (CommandParser.spoken(text) == "stop") {
                            speechOutput.stop()
                            sr.discardCurrentUtterance()
                        }
                        return
                    }
                    val liveCfg = configStore.get()
                    if (text.length >= 3 && !liveCfg.provider.isLive && liveCfg.provider != ProviderId.LOCAL_ONLY) {
                        captureCoordinator.prefetcher.triggerRefreshIfStale(
                            scope = scope,
                            minIntervalMs = 350L,
                            captureJpeg = { captureCoordinator.captureJpegBase64(usePrefetch = false, hideOverlay = false) },
                            captureHints = {
                                if (captureCoordinator.isPrivacyShieldBlocked()) "" else actionGuard.observe(liveCfg.shareControls)
                            }
                        )
                    }
                    onUpdateState { it.copy(partialTranscript = text) }
                }
                override fun onFinal(text: String) {
                    onUpdateState { it.copy(partialTranscript = "") }
                    if (isApprovalOpen()) {
                        if (overlayBridgeProvider()?.deliverVoiceApprovalWord(text) == true) {
                            sr.discardCurrentUtterance()
                        }
                        return
                    }
                    if (speechOutput.isSpeaking) {
                        if (CommandParser.spoken(text) == "stop") speechOutput.stop()
                        return
                    }
                    onSpokenCommand(text)
                }
                override fun onMissed() { onUpdateState { it.copy(partialTranscript = "") } }
                override fun onError(message: String) {
                    onPushLog(message, BarMode.PAUSED, null)
                    onUpdateState { it.copy(micActive = false) }
                }
            }
        )
    }

    fun toggleActiveMic() {
        val cfg = configStore.get()
        if (cfg.provider.isLive) {
            if (audioEngine?.isMicRunning == true) {
                audioEngine.stopMic()
                onUpdateState { it.copy(micActive = false, mode = BarMode.IDLE, statusLine = "Mic muted") }
                scheduleIdleDisconnect()
            } else {
                val c = liveClient
                if (c != null) {
                    if (c.isConnected) {
                        startLiveMic(c)
                    } else {
                        scope.launch {
                            try {
                                c.connect()
                                if (liveClient === c && currentState().running) startLiveMic(c)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                if (liveClient === c) {
                                    onPushLog(e.message ?: "Live connection failed.", BarMode.ERROR, null)
                                    onUpdateState { it.copy(micActive = false, running = false) }
                                }
                            }
                        }
                    }
                } else {
                    startLiveClient(cfg, autoStartMic = true)
                }
            }
        } else {
            if (speechRecognizer?.isListening == true) {
                speechRecognizer.stop()
                onUpdateState { it.copy(micActive = false, mode = BarMode.IDLE, statusLine = "Mic off") }
            } else startOnDeviceListening()
        }
    }

    fun scheduleIdleDisconnect() {
        idleTimerJob?.cancel()
        idleTimerJob = scope.launch {
            delay(IDLE_DISCONNECT_MS)
            val mode = currentState().mode
            if (audioEngine?.isMicRunning != true &&
                speechRecognizer?.isListening != true &&
                mode != BarMode.WORKING &&
                !isApprovalOpen()
            ) {
                liveClient?.close(); liveClient = null
            }
        }
    }

    fun cancelIdleTimer() { idleTimerJob?.cancel() }

    fun interruptLive() {
        liveClient?.interrupt()
        audioEngine?.flushOutput()
    }

    fun stopAll() {
        idleTimerJob?.cancel()
        audioEngine?.stopMic()
        speechRecognizer?.stop()
        liveClient?.close()
        liveClient = null
    }
}
