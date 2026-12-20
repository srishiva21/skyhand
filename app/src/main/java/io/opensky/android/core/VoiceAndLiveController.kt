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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Manages full-duplex Live WebSocket sessions, microphone streaming, on-device speech recognition,
 * speculative speech-onset prefetching, and 90s idle disconnect.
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

    fun startLiveClient(cfg: AppConfig, autoStartMic: Boolean) {
        val key = vault.readKey(cfg.provider)
        if (key.isEmpty()) {
            onPushLog("Add your ${cfg.provider.serviceName} API key in Your AI.", BarMode.ERROR, null)
            onUpdateState { it.copy(running = false, micActive = false) }
            return
        }
        val cb = object : LiveClientCallbacks {
            override fun onStatus(status: String) {
                val m = when {
                    status.startsWith("Listening") -> BarMode.LISTENING
                    status.startsWith("Connecting") -> BarMode.CONNECTING
                    status.startsWith("Looking") || status.startsWith("Thinking") -> BarMode.WORKING
                    else -> BarMode.IDLE
                }
                onPushLog(status, m, null)
            }
            override fun onTranscript(speaker: String, accumulatedText: String) {
                if (speaker == "You") onUpdateState { it.copy(partialTranscript = accumulatedText.take(120)) }
                else onPushLog("$speaker: ${accumulatedText.take(120)}", BarMode.REPLY, accumulatedText)
            }
            override fun onReplyDone(reply: String) {
                onTaskCompleted()
                onPushLog(reply.take(120), BarMode.REPLY, reply)
                onUpdateState { it.copy(partialTranscript = "") }
                if (cfg.provider == ProviderId.OPENAI_REALTIME && configStore.get().speakReplies) {
                    speechOutput.speak(reply, cfg.language)
                }
                scheduleIdleDisconnect()
            }
            override fun onAudioOutputPcm(pcmBytes: ByteArray) {
                if (configStore.get().speakReplies) audioEngine?.enqueueOutputPcm(pcmBytes)
            }
            override fun onAudioFlush() { audioEngine?.flushOutput() }
            override fun onError(message: String) {
                audioEngine?.stopMic()
                onPushLog(message, BarMode.ERROR, null)
                onUpdateState { it.copy(micActive = false, running = false) }
            }
            override suspend fun captureFreshFrameBase64(isBackground: Boolean): String? =
                captureCoordinator.captureJpegBase64(usePrefetch = !isBackground, hideOverlay = !isBackground)
            override suspend fun observeHints(): String = actionGuard.observe(configStore.get().shareControls)
            override suspend fun executeSteps(steps: List<ActionStep>): String = actionExecutor.executeValidatedSteps(steps)
            override fun ragContextFor(text: String): String = lookupRagSnippet(text)
        }

        val client: LiveSessionClient = when (cfg.provider) {
            ProviderId.GOOGLE_LIVE -> GeminiLiveClient(
                GeminiLiveWire.googleDirect(key, cfg.activeModel(), cfg.language, cfg.customInstructions, cfg.speakReplies),
                cb, speakReplies = true
            )
            ProviderId.OPENROUTER_LIVE -> GeminiLiveClient(
                GeminiLiveWire.openRouterLive(key, cfg.activeModel(), cfg.language, cfg.customInstructions),
                cb, speakReplies = true
            )
            ProviderId.OPENAI_REALTIME -> OpenAiRealtimeClient(key, cfg.activeModel(), cfg.language, cfg.customInstructions, cb)
            else -> return
        }
        liveClient = client
        scope.launch {
            try {
                client.connect()
                if (autoStartMic && currentState().running) startLiveMic(client)
            } catch (e: Exception) {
                cb.onError(e.message ?: "Live connection failed.")
            }
        }
    }

    fun startLiveMic(client: LiveSessionClient) {
        cancelIdleTimer()
        val ok = audioEngine?.startMic(
            sampleRate = client.inputSampleRate,
            onChunkBase64 = { b64 ->
                if (!isApprovalOpen() && !captureCoordinator.isPrivacyShieldBlocked()) client.sendAudioChunk(b64)
            },
            onMicError = { err ->
                onPushLog(err, BarMode.ERROR, null)
                onUpdateState { it.copy(micActive = false) }
            }
        ) ?: false
        if (ok) onUpdateState { it.copy(micActive = true, mode = BarMode.LISTENING, statusLine = "Listening…") }
    }

    fun startOnDeviceListening() {
        val sr = speechRecognizer ?: return
        cancelIdleTimer()
        val cfg = configStore.get()
        sr.start(
            language = cfg.language,
            continuous = true,
            isFastComplete = { partial ->
                !isApprovalOpen() && CommandParser.isCompleteFastCommand(partial, localCommands, cfg.language) { appIndex.hasApp(it) }
            },
            listener = object : OnDeviceSpeechEngine.Listener {
                override fun onReady() {
                    onUpdateState { it.copy(micActive = true, mode = BarMode.LISTENING, statusLine = "Listening…") }
                }
                override fun onPartial(text: String) {
                    if (isApprovalOpen()) { overlayBridgeProvider()?.deliverVoiceApprovalWord(text); return }
                    speechOutput.stop()
                    if (text.length in 3..40 && currentState().partialTranscript.isEmpty() &&
                        !cfg.provider.isLive && cfg.provider != ProviderId.LOCAL_ONLY
                    ) {
                        captureCoordinator.prefetcher.triggerPrefetch(
                            scope = scope,
                            captureJpeg = { captureCoordinator.captureJpegBase64(usePrefetch = false) },
                            captureHints = { actionGuard.observe(cfg.shareControls) }
                        )
                    }
                    onUpdateState { it.copy(partialTranscript = text) }
                }
                override fun onFinal(text: String) {
                    onUpdateState { it.copy(partialTranscript = "") }
                    if (isApprovalOpen()) { overlayBridgeProvider()?.deliverVoiceApprovalWord(text); return }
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
                if (c != null && c.isConnected) startLiveMic(c) else startLiveClient(cfg, autoStartMic = true)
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
            if (audioEngine?.isMicRunning != true && speechRecognizer?.isListening != true) {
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
