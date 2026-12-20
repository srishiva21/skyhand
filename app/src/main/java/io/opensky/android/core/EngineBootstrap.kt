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
        val vault = SecureKeyVault.create(appContext)
        val configStore = ConfigStore.create(appContext, vault)
        val rag = LocalRagStore.getInstance(appContext)
        val wf = WorkflowStore(File(appContext.filesDir, "workflows.json"))
        val appIdx = AppIndex()
        val tts = LocalTtsEngine(appContext).apply { warmUp() }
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
            m == BarMode.WORKING || m == BarMode.ASKING || m == BarMode.LISTENING
        }
        SkyAccessibilityService.isApprovalOrOverlayActive = { eng.isApprovalOpen }
        SkyAccessibilityService.onHardwareKillSwitch = { eng.interruptCurrentTask() }
        SkyAccessibilityService.onUserTouchTakeover = {
            if (eng.uiState.value.mode == BarMode.WORKING && !eng.isApprovalOpen) {
                eng.interruptCurrentTask()
            }
        }
        eng.backgroundScope.collectLevels(audioEngine, speechRecognizer) { lvl ->
            eng.onMicVoiceLevel(lvl)
        }
    }

    private fun CoroutineScope.collectLevels(
        audioEngine: AudioEngine,
        speechRecognizer: OnDeviceSpeechEngine,
        onLevel: (Float) -> Unit
    ) {
        launch { audioEngine.voiceLevel.collect { onLevel(it) } }
        launch { speechRecognizer.voiceLevel.collect { onLevel(it) } }
    }
}
