package io.opensky.android.core

import android.content.Context
import io.opensky.android.accessibility.SkyAccessibilityService
import io.opensky.android.commands.WorkflowStore
import io.opensky.android.providers.ConfigStore
import io.opensky.android.providers.SecureKeyVault
import io.opensky.android.rag.LocalRagStore
import io.opensky.android.voice.AudioEngine
import io.opensky.android.voice.LocalTtsEngine
import io.opensky.android.voice.OnDeviceSpeechEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.File

/**
 * Android platform wiring factory kept outside `OpenSkyEngine` so the core engine facade
 * remains compact and cleanly decoupled from framework callbacks.
 */
internal object EngineBootstrap {
    fun createAndroidEngine(appContext: Context): OpenSkyEngine {
        DiagnosticsLog.attachCrashStore(appContext)
        val vault = SecureKeyVault.create(appContext)
        val configStore = ConfigStore.create(appContext, vault)
        val rag = LocalRagStore.getInstance(appContext)
        val wf = WorkflowStore(File(appContext.filesDir, "workflows.json"))
        val appIdx = AppIndex()
        // Lazy-init TTS on first speak() so cold startup stays fast
        val tts = LocalTtsEngine(appContext)
        val audio = AudioEngine(appContext)
        val stt = OnDeviceSpeechEngine(appContext)
        return OpenSkyEngine(
            vault = vault,
            configStore = configStore,
            workflowStore = wf,
            appIndex = appIdx,
            uiController = AndroidUiController(),
            screenSource = AndroidScreenSource(appContext),
            systemLauncher = AndroidSystemLauncher(appContext, appIdx),
            speechOutput = AndroidSpeechOutput(tts),
            ragStoreProvider = { rag },
            audioEngine = audio,
            speechRecognizer = stt
        ).also { eng ->
            eng.backgroundScope.launch { appIdx.refreshFromSystem(appContext) }
            bindSystemCallbacks(eng, audio, stt)
        }
    }

    private fun bindSystemCallbacks(
        eng: OpenSkyEngine,
        audioEngine: AudioEngine,
        speechRecognizer: OnDeviceSpeechEngine
    ) {
        SkyAccessibilityService.isAgentBusy = {
            val m = eng.uiState.value.mode
            m == BarMode.WORKING || m == BarMode.ASKING || m == BarMode.LISTENING || m == BarMode.CONNECTING
        }
        SkyAccessibilityService.isApprovalOrOverlayActive = { eng.isApprovalOpen }
        SkyAccessibilityService.onHardwareKillSwitch = { eng.interruptCurrentTask() }
        SkyAccessibilityService.onWindowStateChanged = { eng.onForegroundWindowChanged() }
        SkyAccessibilityService.onUserTouchTakeover = {
            if (eng.uiState.value.mode == BarMode.WORKING && !eng.isApprovalOpen) {
                eng.interruptCurrentTask()
            }
        }
        eng.backgroundScope.collectLevels(eng, audioEngine, speechRecognizer)
    }

    private fun CoroutineScope.collectLevels(
        eng: OpenSkyEngine,
        audioEngine: AudioEngine,
        speechRecognizer: OnDeviceSpeechEngine
    ) {
        launch {
            audioEngine.voiceLevel.collect { lvl ->
                if (eng.uiState.value.isLiveMode) eng.onMicVoiceLevel(lvl)
            }
        }
        launch {
            speechRecognizer.voiceLevel.collect { lvl ->
                if (!eng.uiState.value.isLiveMode) eng.onMicVoiceLevel(lvl)
            }
        }
    }
}
