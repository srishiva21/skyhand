package io.opensky.android.core

import android.content.Context
import io.opensky.android.commands.ActionStep
import io.opensky.android.commands.ActionValidator
import io.opensky.android.commands.CommandParser
import io.opensky.android.commands.LocalCommands
import io.opensky.android.commands.WorkflowStore
import io.opensky.android.controls.ActionGuard
import io.opensky.android.controls.ApprovalOutcome
import io.opensky.android.controls.ApprovalProposal
import io.opensky.android.controls.ControlMap
import io.opensky.android.controls.NumberedControls
import io.opensky.android.controls.ReviewMode
import io.opensky.android.providers.AppConfig
import io.opensky.android.providers.ChatCompletionsClient
import io.opensky.android.providers.ConfigStore
import io.opensky.android.providers.ProviderId
import io.opensky.android.providers.SecureKeyVault
import io.opensky.android.rag.LocalRagStore
import io.opensky.android.voice.AudioEngine
import io.opensky.android.voice.OnDeviceSpeechEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Core Skyhand Agent Facade orchestrating sessions, local fast-path commands,
 * AI providers, approvals, and StateFlow UI updates through hexagonal ports.
 */
class OpenSkyEngine(
    val vault: SecureKeyVault,
    val configStore: ConfigStore,
    val workflowStore: WorkflowStore,
    val appIndex: AppIndex,
    val uiController: UiController,
    val screenSource: ScreenSource,
    val systemLauncher: SystemLauncher,
    private val speechOutput: SpeechOutput,
    private val ragStoreProvider: () -> LocalRagStore?,
    private val audioEngine: AudioEngine? = null,
    private val speechRecognizer: OnDeviceSpeechEngine? = null,
    internal val backgroundScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    companion object {
        @Volatile private var instance: OpenSkyEngine? = null
        fun getInstance(context: Context): OpenSkyEngine =
            instance ?: synchronized(this) {
                instance ?: EngineBootstrap.createAndroidEngine(context.applicationContext).also { instance = it }
            }
    }

    val ragStore: LocalRagStore
        get() = ragStoreProvider() ?: throw IllegalStateException("Local Memory unavailable in headless test.")
    val onDeviceSpeech: OnDeviceSpeechEngine
        get() = speechRecognizer ?: throw IllegalStateException("SpeechRecognizer unavailable in headless test.")

    val localCommands: LocalCommands = LocalCommands()
    val numberedControls: NumberedControls = NumberedControls()

    private val taskMutex = Mutex()
    private val _uiState = MutableStateFlow(EngineUiState())
    val uiState: StateFlow<EngineUiState> = _uiState.asStateFlow()

    @Volatile private var overlayBridge: OverlayBridge? = null
    @Volatile private var chatClient: ChatCompletionsClient? = null
    @Volatile private var activeTaskJob: Job? = null
    @Volatile internal var isApprovalOpen: Boolean = false
        private set
    @Volatile var lastLocalCommand: String? = null
        private set

    val captureCoordinator = CaptureCoordinator(
        configStore, uiController, screenSource, systemLauncher, overlayBridgeProvider = { overlayBridge }
    )
    val actionGuard = ActionGuard(
        reviewModeProvider = {
            val cfg = configStore.get()
            if (cfg.reviewMode == ReviewMode.NEVER && cfg.isNewUserGuardActive()) ReviewMode.MATTERS else cfg.reviewMode
        },
        foregroundPackageProvider = { uiController.currentPackageName() },
        readThumb = { screenSource.latestThumb() },
        snapshotControls = { uiController.captureControlList() },
        approve = { proposal -> requestApprovalInternal(proposal) },
        overlayRectProvider = { overlayBridge?.currentPillNormRect() },
        userTouchTimestampProvider = { uiController.lastUserTouchMs() }
    )
    val actionExecutor = ActionExecutor(
        uiController, screenSource, systemLauncher, captureCoordinator,
        actionGuard, numberedControls, ragStoreProvider, overlayBridgeProvider = { overlayBridge }
    )
    private val voiceController = VoiceAndLiveController(
        backgroundScope, vault, configStore, appIndex, localCommands, captureCoordinator,
        actionGuard, actionExecutor, speechOutput, audioEngine, speechRecognizer,
        isApprovalOpen = { isApprovalOpen }, overlayBridgeProvider = { overlayBridge },
        lookupRagSnippet = ::lookupRagSnippet, onTaskCompleted = ::recordTaskCompleted,
        onSpokenCommand = { spoken -> handleUserInput(spoken, fromVoice = true) },
        onPushLog = ::pushLog, onUpdateState = ::updateState, currentState = { _uiState.value }
    )

    init { syncProviderMetadata() }

    internal fun onMicVoiceLevel(lvl: Float) {
        if (_uiState.value.micActive) updateState { it.copy(voiceLevel = lvl) }
    }

    fun attachOverlayBridge(bridge: OverlayBridge) { overlayBridge = bridge }
    fun detachOverlayBridge(bridge: OverlayBridge) { if (overlayBridge === bridge) overlayBridge = null }

    fun syncProviderMetadata() {
        val cfg = configStore.get()
        updateState { it.copy(isLiveMode = cfg.provider.isLive, providerLabel = "${cfg.provider.serviceName} · ${cfg.activeModel()}") }
    }

    private fun updateState(transform: (EngineUiState) -> EngineUiState) = _uiState.update(transform)

    private fun pushLog(line: String, mode: BarMode? = null, reply: String? = null) {
        val trimmed = line.trim().take(240)
        if (mode == BarMode.ERROR || mode == BarMode.PAUSED) DiagnosticsLog.record(mode.name, trimmed)
        updateState { st ->
            val nextLog = if (trimmed.isNotEmpty() && st.recentLog.lastOrNull() != trimmed) (st.recentLog + trimmed).takeLast(12)
            else st.recentLog
            st.copy(mode = mode ?: st.mode, statusLine = trimmed.ifEmpty { st.statusLine }, lastReply = reply ?: st.lastReply, recentLog = nextLog)
        }
    }

    fun startSession(startListeningImmediately: Boolean? = null) {
        val cfg = configStore.get()
        stopClientsOnly()
        actionGuard.reset()
        numberedControls.clear()
        overlayBridge?.dispatchVisual(VisualOverlayCommand.ClearAll)
        val shouldListen = startListeningImmediately ?: (!cfg.provider.isLive || cfg.autoListen)
        updateState {
            it.copy(
                running = true,
                mode = if (cfg.provider.isLive) BarMode.CONNECTING else BarMode.IDLE,
                statusLine = if (cfg.provider.isLive) "Connecting…" else "Ready · ${cfg.provider.serviceName}",
                isLiveMode = cfg.provider.isLive,
                providerLabel = "${cfg.provider.serviceName} · ${cfg.activeModel()}",
                partialTranscript = ""
            )
        }
        if (cfg.provider.isLive) {
            voiceController.startLiveClient(cfg, autoStartMic = shouldListen)
        } else {
            if (cfg.provider != ProviderId.LOCAL_ONLY) {
                try { prepareChatClient(cfg) } catch (e: Exception) {
                    pushLog(e.message ?: "Add your ${cfg.provider.serviceName} API key in Your AI.", BarMode.ERROR)
                    updateState { it.copy(running = false, micActive = false) }
                    return
                }
            }
            if (shouldListen && speechRecognizer != null) voiceController.startOnDeviceListening()
            else pushLog("Ready · ${cfg.provider.serviceName}", BarMode.IDLE)
        }
    }

    private fun prepareChatClient(cfg: AppConfig): ChatCompletionsClient {
        val key = vault.readKey(cfg.provider, cfg.customBaseUrl)
        if (cfg.provider != ProviderId.CUSTOM && key.isEmpty()) {
            throw IllegalStateException("Add your ${cfg.provider.serviceName} API key in Your AI.")
        }
        return ChatCompletionsClient(
            cfg.provider, cfg.activeModel(), key, cfg.customBaseUrl, cfg.language, cfg.customInstructions
        ).also { chatClient = it }
    }

    fun toggleMic() {
        if (!_uiState.value.running) startSession(startListeningImmediately = true)
        else voiceController.toggleActiveMic()
    }

    fun submitTextCommand(text: String) {
        val clean = text.trim()
        if (clean.isNotEmpty()) handleUserInput(clean, fromVoice = false)
    }

    suspend fun runCommandAndAwait(text: String): String {
        val clean = text.trim()
        return if (clean.isEmpty()) "" else executePipelineLocked(clean, fromVoice = false)
    }

    private fun handleUserInput(rawText: String, fromVoice: Boolean) {
        voiceController.cancelIdleTimer()
        if (fromVoice && CommandParser.spoken(rawText) == "stop") { interruptCurrentTask(); return }
        activeTaskJob?.cancel()
        activeTaskJob = backgroundScope.launch { executePipelineLocked(rawText, fromVoice) }
    }

    private suspend fun executePipelineLocked(rawText: String, fromVoice: Boolean): String = taskMutex.withLock {
        val cfg = configStore.get()
        try {
            pushLog("You: $rawText", BarMode.WORKING)
            tryHandleLocal(rawText, fromVoice, cfg)?.let { return@withLock it }
            if (cfg.provider == ProviderId.LOCAL_ONLY) {
                return@withLock "Offline mode active. Try “scroll down”, “open calculator”, “show numbers”, or connect an AI in Your AI."
                    .also { pushLog(it, BarMode.REPLY, reply = it) }
            }
            val shield = captureCoordinator.privacyShieldVerdict()
            if (shield.blocked) {
                return@withLock "Privacy Shield active (${shield.reason}). Switch apps to use cloud AI."
                    .also { pushLog(it, BarMode.PAUSED, reply = it) }
            }
            if (cfg.provider.isLive) return@withLock dispatchLiveText(rawText, cfg)
            return@withLock dispatchChatText(rawText, cfg)
        } catch (e: Exception) {
            val msg = e.message ?: "Request paused."
            pushLog(msg, if (msg.startsWith("Paused") || msg.startsWith("Action")) BarMode.PAUSED else BarMode.ERROR)
            msg
        }
    }

    private suspend fun tryHandleLocal(rawText: String, fromVoice: Boolean, cfg: AppConfig): String? {
        if (WorkflowStore.isWorkflowCommand(rawText)) {
            return when (val res = workflowStore.handleCommand(rawText, fromVoice) { appIndex.hasApp(it) }) {
                is WorkflowStore.CommandResult.Message -> res.text.also { pushLog(it, BarMode.DONE, reply = it) }
                is WorkflowStore.CommandResult.Execute -> actionExecutor.executeWorkflow(res.steps).also {
                    recordTaskCompleted(); pushLog(it, BarMode.DONE, reply = it)
                }
            }
        }
        NumberedControls.parseCommand(rawText, numberedControls.isActive, cfg.language)?.let { numCmd ->
            return actionExecutor.handleNumberCommand(numCmd).also { pushLog(it, BarMode.DONE, reply = it) }
        }
        localCommands.match(rawText, cfg.language) { appIndex.hasApp(it) }?.let { step ->
            val validated = ActionValidator.validate(listOf(step)).first()
            val msg = actionExecutor.executeSingleStep(validated, bypassApproval = true)
            localCommands.completed(validated)
            lastLocalCommand = rawText
            recordTaskCompleted()
            return msg.ifBlank { "Done · $rawText" }.also { pushLog(it, BarMode.DONE) }
        }
        ControlMap.pointTarget(rawText, cfg.language)?.let { query ->
            val match = ControlMap.findLabel(uiController.captureControlList(namedSearch = true), query)
            if (match != null) {
                overlayBridge?.dispatchVisual(VisualOverlayCommand.ShowLabel(query.label, match.x, match.y))
                return "Marked · ${query.label}".also { pushLog(it, BarMode.DONE) }
            }
        }
        return null
    }

    private suspend fun dispatchLiveText(rawText: String, cfg: AppConfig): String {
        val client = voiceController.liveClient ?: run {
            voiceController.startLiveClient(cfg, autoStartMic = false); delay(250); voiceController.liveClient
        } ?: return "Start Skyhand or check your API key.".also { pushLog(it, BarMode.ERROR) }
        client.sendText(rawText)
        return "Sent"
    }

    private suspend fun dispatchChatText(rawText: String, cfg: AppConfig): String {
        val hotPrefetch = captureCoordinator.prefetcher.takeFreshIfAvailable()
        var usedFrame = false
        var usedHints = false
        val client = chatClient ?: prepareChatClient(cfg)
        val reply = client.ask(
            userText = rawText,
            callbacks = object : ChatCompletionsClient.Callbacks {
                override fun onStatus(status: String) = pushLog(status, BarMode.WORKING)
                override suspend fun captureFrameBase64(): String? =
                    if (!usedFrame && hotPrefetch != null) { usedFrame = true; hotPrefetch.jpegBase64 }
                    else captureCoordinator.captureJpegBase64(usePrefetch = false)
                override suspend fun observeHints(): String =
                    if (!usedHints && usedFrame && hotPrefetch != null) { usedHints = true; hotPrefetch.hints }
                    else actionGuard.observe(cfg.shareControls)
                override suspend fun executeSteps(steps: List<ActionStep>): String = actionExecutor.executeValidatedSteps(steps)
                override fun ragContextFor(text: String): String = lookupRagSnippet(text)
            }
        )
        recordTaskCompleted()
        pushLog(reply.take(120), BarMode.REPLY, reply = reply)
        if (cfg.speakReplies) speechOutput.speak(reply, cfg.language)
        voiceController.scheduleIdleDisconnect()
        return reply
    }

    private fun recordTaskCompleted() {
        configStore.updateSettings { it.copy(completedTasksCount = it.completedTasksCount + 1) }
    }

    private fun lookupRagSnippet(query: String): String {
        val hits = ragStoreProvider()?.search(query, topK = 2).orEmpty()
        return if (hits.isEmpty()) "" else hits.joinToString(" | ") { "(${it.source}) ${it.content}" }
    }

    private suspend fun requestApprovalInternal(proposal: ApprovalProposal): ApprovalOutcome {
        val bridge = overlayBridge ?: return ApprovalOutcome.DENIED
        isApprovalOpen = true
        updateState { it.copy(mode = BarMode.ASKING, statusLine = "Waiting for your approval…") }
        return try { bridge.requestApproval(proposal) } finally { isApprovalOpen = false }
    }

    fun interruptCurrentTask() {
        activeTaskJob?.cancel(); activeTaskJob = null
        captureCoordinator.prefetcher.clear()
        voiceController.interruptLive()
        chatClient?.abortCurrentTurn()
        speechOutput.stop()
        numberedControls.clear()
        overlayBridge?.dispatchVisual(VisualOverlayCommand.ClearAll)
        pushLog("Stopped", BarMode.PAUSED)
    }

    private fun stopClientsOnly() {
        activeTaskJob?.cancel()
        captureCoordinator.prefetcher.clear(); captureCoordinator.prefetcher.resetUploadDedupe()
        voiceController.stopAll()
        speechOutput.stop()
        chatClient?.abortCurrentTurn(); chatClient?.clearHistory(); chatClient = null
    }

    fun stopSession() {
        stopClientsOnly()
        actionGuard.reset()
        numberedControls.clear()
        overlayBridge?.dispatchVisual(VisualOverlayCommand.ClearAll)
        updateState {
            it.copy(running = false, micActive = false, mode = BarMode.IDLE, statusLine = "Stopped", partialTranscript = "", voiceLevel = 0f)
        }
    }
}
