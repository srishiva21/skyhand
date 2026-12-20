package io.opensky.android.core

import io.opensky.android.controls.ApprovalOutcome
import io.opensky.android.controls.ApprovalProposal
import io.opensky.android.controls.BadgePoint
import io.opensky.android.controls.FrameDiffer

/**
 * Shared immutable UI & overlay state driven via StateFlow (zero missed events, zero UI races).
 */
enum class BarMode {
    IDLE,
    CONNECTING,
    LISTENING,
    WORKING,
    ASKING,
    PAUSED,
    DONE,
    REPLY,
    ERROR
}

data class EngineUiState(
    val running: Boolean = false,
    val mode: BarMode = BarMode.IDLE,
    val statusLine: String = "Ready — tap Start Skyhand",
    val lastReply: String = "",
    val partialTranscript: String = "",
    val micActive: Boolean = false,
    val isLiveMode: Boolean = false,
    val providerLabel: String = "This device only",
    val voiceLevel: Float = 0f,
    val recentLog: List<String> = emptyList()
)

sealed class VisualOverlayCommand {
    data class MovePointer(val nx: Int, val ny: Int) : VisualOverlayCommand()
    data class ShowLabel(val text: String, val nx: Int, val ny: Int) : VisualOverlayCommand()
    data class ShowBox(val nx: Int, val ny: Int, val nw: Int, val nh: Int, val text: String? = null) : VisualOverlayCommand()
    data class ShowLine(val nx: Int, val ny: Int, val nw: Int, val nh: Int) : VisualOverlayCommand()
    data class ShowNumbers(val badges: List<BadgePoint>) : VisualOverlayCommand()
    data object HideNumbers : VisualOverlayCommand()
    data object ClearAll : VisualOverlayCommand()
}

interface OverlayBridge {
    fun currentPillNormRect(): FrameDiffer.NormArea?
    fun setOverlayVisibleForCapture(visible: Boolean)
    fun dispatchVisual(cmd: VisualOverlayCommand)
    suspend fun requestApproval(proposal: ApprovalProposal): ApprovalOutcome
    fun deliverVoiceApprovalWord(word: String): Boolean
}
