package io.opensky.android.providers

import io.opensky.android.commands.ActionStep

/**
 * Full-duplex Live WebSocket session contracts shared by GeminiLiveClient and OpenAiRealtimeClient.
 */
interface LiveSessionClient {
    val inputSampleRate: Int
    val isConnected: Boolean
    suspend fun connect()
    fun sendAudioChunk(pcmBase64: String)
    suspend fun sendText(text: String)
    fun interrupt()
    fun close()
}

interface LiveClientCallbacks {
    fun onStatus(status: String)
    fun onTranscript(speaker: String, accumulatedText: String)
    fun onReplyDone(reply: String)
    fun onAudioOutputPcm(pcmBytes: ByteArray)
    fun onAudioFlush()
    fun onError(message: String)
    suspend fun captureFreshFrameBase64(isBackground: Boolean = false): String?
    suspend fun observeHints(): String
    suspend fun executeSteps(steps: List<ActionStep>): String
    fun ragContextFor(text: String): String
}
