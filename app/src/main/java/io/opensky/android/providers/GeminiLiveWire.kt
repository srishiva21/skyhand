package io.opensky.android.providers

import io.opensky.android.commands.ActionValidator
import io.opensky.android.commands.LanguagePhrases
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Exact port of opensky-main/app/gemini-wire.js supporting BOTH:
 * 1) Direct Google Gemini Live (`BidiGenerateContent` with `x-goog-api-key` header, `NON_BLOCKING`
 *    tool declarations, `SILENT` completion scheduling, ordered `clientContent` turns with inline JPEG,
 *    and inline JPEG attached directly inside `toolResponse.functionResponses.last().parts`).
 * 2) OpenRouter Realtime Gemini Live (`wss://openrouter.ai/api/alpha/realtime`).
 */
data class LiveFunctionCall(
    val id: String,
    val name: String,
    val args: JSONObject
)

data class LiveWireEvent(
    val needsSetup: Boolean = false,
    val ready: Boolean = false,
    val resumableHandle: String? = null,
    val hasResumeUpdate: Boolean = false,
    val goAway: Boolean = false,
    val speechStarted: Boolean = false,
    val speechEnded: Boolean = false,
    val inputTranscript: String? = null,
    val outputTranscript: String? = null,
    val audioPcmBase64: List<String> = emptyList(),
    val interrupted: Boolean = false,
    val cancelledCallIds: List<String> = emptyList(),
    val calls: List<LiveFunctionCall> = emptyList(),
    val turnDone: Boolean = false,
    val error: Boolean = false
)

interface LiveWireProtocol {
    val url: String
    val headers: Map<String, String>
    val inputSampleRate: Int
    val isDirectGoogle: Boolean

    fun setupMessage(resumptionHandle: String?): String
    fun audioMessage(pcmBase64: String): String
    fun imageMessage(jpegBase64: String): String
    fun textMessages(text: String, jpegBase64: String?): List<String>
    fun toolResultMessages(
        results: List<Triple<String, String, String>>, // (id, name, output)
        jpegBase64: String?,
        finishedSilent: Boolean = false
    ): List<String>
    fun parseEvent(rawJson: JSONObject): LiveWireEvent
}

object GeminiLiveWire {
    private fun livePrompt(language: String, preferences: String): String {
        val parts = mutableListOf(
            ChatCompletionsClient.BASE_INSTRUCTIONS,
            LanguagePhrases.languageInstructions(language),
            "You receive a live Android view. Wait for a spoken or typed request. Never act on a screen change alone. " +
                "Call desktop immediately without lengthy narration. Wait for its result and the new screen before the next batch. " +
                "For a single action, call the tool once. Do not repeat a scroll, tap, or keypress while the interface is updating. " +
                "After success reply briefly (under 1 short sentence)."
        )
        if (preferences.isNotBlank()) parts.add("User preferences: ${preferences.trim()}")
        return parts.joinToString("\n")
    }

    fun googleDirect(
        apiKey: String,
        model: String,
        language: String = "auto",
        preferences: String = "",
        speakReplies: Boolean = true,
        overrideUrl: String? = null
    ): LiveWireProtocol = object : LiveWireProtocol {
        private val normalizedModel = if (model.startsWith("models/")) model else "models/$model"
        override val url: String = overrideUrl
            ?: "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        // Send API key via header instead of query parameter to avoid URL leak in logs/errors
        override val headers: Map<String, String> = mapOf("x-goog-api-key" to apiKey.trim())
        override val inputSampleRate: Int = 16000
        override val isDirectGoogle: Boolean = true

        override fun setupMessage(resumptionHandle: String?): String {
            val fnDecl = JSONObject()
                .put("name", ActionValidator.TOOL_NAME)
                .put("description", ActionValidator.TOOL_DESCRIPTION)
                .put("parametersJsonSchema", ActionValidator.desktopToolSchema())
                .put("behavior", "NON_BLOCKING")

            val modalities = JSONArray().put(if (speakReplies) "AUDIO" else "AUDIO")
            val setup = JSONObject()
                .put("model", normalizedModel)
                .put("generationConfig", JSONObject().put("responseModalities", modalities))
                .put(
                    "systemInstruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", livePrompt(language, preferences))))
                )
                .put("inputAudioTranscription", JSONObject())
                .put("outputAudioTranscription", JSONObject())
                .put(
                    "realtimeInputConfig",
                    JSONObject().put(
                        "automaticActivityDetection",
                        JSONObject().put("silenceDurationMs", 280)
                    )
                )
                .put("contextWindowCompression", JSONObject().put("slidingWindow", JSONObject()))
                .put(
                    "sessionResumption",
                    JSONObject().apply {
                        if (!resumptionHandle.isNullOrBlank()) put("handle", resumptionHandle)
                    }
                )
                .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", JSONArray().put(fnDecl))))

            return JSONObject().put("setup", setup).toString()
        }

        override fun audioMessage(pcmBase64: String): String =
            """{"realtimeInput":{"audio":{"mimeType":"audio/pcm;rate=16000","data":"$pcmBase64"}}}"""

        override fun imageMessage(jpegBase64: String): String =
            """{"realtimeInput":{"video":{"mimeType":"image/jpeg","data":"$jpegBase64"}}}"""

        /**
         * Ordered user turn (`clientContent`) pairing exact screen image + prompt atomically
         * so realtime audio/video streams can never reorder them.
         */
        override fun textMessages(text: String, jpegBase64: String?): List<String> {
            val parts = JSONArray()
            if (!jpegBase64.isNullOrEmpty()) {
                parts.put(
                    JSONObject().put(
                        "inlineData",
                        JSONObject().put("mimeType", "image/jpeg").put("data", jpegBase64)
                    )
                )
            }
            parts.put(JSONObject().put("text", text))
            val turn = JSONObject().put("role", "user").put("parts", parts)
            val msg = JSONObject().put(
                "clientContent",
                JSONObject()
                    .put("turns", JSONArray().put(turn))
                    .put("turnComplete", true)
            )
            return listOf(msg.toString())
        }

        /**
         * Pairs post-action JPEG atomically inside the final functionResponse.parts,
         * or marks completed 1-step responses as SILENT (opensky-main gemini-wire.js:70-75).
         */
        override fun toolResultMessages(
            results: List<Triple<String, String, String>>,
            jpegBase64: String?,
            finishedSilent: Boolean
        ): List<String> {
            val arr = JSONArray()
            for ((idx, triple) in results.withIndex()) {
                val (id, name, output) = triple
                val resp = JSONObject()
                    .put("id", id)
                    .put("name", name)
                    .put("response", JSONObject().put("output", output))
                if (finishedSilent) {
                    resp.put("scheduling", "SILENT")
                } else if (idx == results.lastIndex && !jpegBase64.isNullOrEmpty()) {
                    resp.put(
                        "parts",
                        JSONArray().put(
                            JSONObject().put(
                                "inlineData",
                                JSONObject().put("mimeType", "image/jpeg").put("data", jpegBase64)
                            )
                        )
                    )
                }
                arr.put(resp)
            }
            return listOf(
                JSONObject()
                    .put("toolResponse", JSONObject().put("functionResponses", arr))
                    .toString()
            )
        }

        override fun parseEvent(rawJson: JSONObject): LiveWireEvent {
            val content = rawJson.optJSONObject("serverContent")
            val resumeObj = rawJson.optJSONObject("sessionResumptionUpdate")
            val voiceAct = rawJson.optJSONObject("voiceActivity")
            val voiceType = voiceAct?.optString("type")

            val cancelled = mutableListOf<String>()
            rawJson.optJSONObject("toolCallCancellation")?.optJSONArray("ids")?.let { ids ->
                for (i in 0 until ids.length()) {
                    val s = ids.optString(i)
                    if (s.isNotEmpty()) cancelled.add(s)
                }
            }

            val calls = mutableListOf<LiveFunctionCall>()
            rawJson.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { fcs ->
                for (i in 0 until fcs.length()) {
                    val fc = fcs.optJSONObject(i) ?: continue
                    calls.add(
                        LiveFunctionCall(
                            id = fc.optString("id"),
                            name = fc.optString("name"),
                            args = fc.optJSONObject("args") ?: JSONObject()
                        )
                    )
                }
            }

            val audioChunks = mutableListOf<String>()
            val parts = content?.optJSONObject("modelTurn")?.optJSONArray("parts")
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    val p = parts.optJSONObject(i) ?: continue
                    p.optJSONObject("inlineData")?.let { inline ->
                        val mime = inline.optString("mimeType")
                        val b64 = inline.optString("data")
                        if (mime.startsWith("audio/pcm", ignoreCase = true) && b64.isNotEmpty()) {
                            audioChunks.add(b64)
                        }
                    }
                }
            }

            val inputTx = content?.optJSONObject("inputTranscription")?.optString("text")?.ifEmpty { null }
            val outputTx = content?.optJSONObject("outputTranscription")?.optString("text")?.ifEmpty { null }
            val turnComplete = content?.optBoolean("turnComplete", false) == true &&
                content.optString("interactionStatus") != "IN_PROGRESS"

            return LiveWireEvent(
                ready = rawJson.has("setupComplete"),
                hasResumeUpdate = resumeObj != null,
                resumableHandle = if (resumeObj?.optBoolean("resumable") == true) {
                    resumeObj.optString("newHandle").ifBlank { null }
                } else null,
                goAway = rawJson.has("goAway"),
                speechStarted = voiceType == "ACTIVITY_START",
                speechEnded = voiceType == "ACTIVITY_END" || !inputTx.isNullOrBlank(),
                inputTranscript = inputTx,
                outputTranscript = outputTx,
                audioPcmBase64 = audioChunks,
                interrupted = content?.optBoolean("interrupted", false) == true,
                cancelledCallIds = cancelled,
                calls = calls,
                turnDone = turnComplete,
                error = rawJson.has("error") && !rawJson.isNull("error")
            )
        }
    }

    fun openRouterLive(
        apiKey: String,
        model: String,
        language: String = "auto",
        preferences: String = "",
        overrideUrl: String? = null
    ): LiveWireProtocol = object : LiveWireProtocol {
        override val url: String = overrideUrl
            ?: ("wss://openrouter.ai/api/alpha/realtime?model=" + URLEncoder.encode(model, "UTF-8"))
        override val headers: Map<String, String> = mapOf(
            "Authorization" to "Bearer ${apiKey.trim()}",
            "X-Title" to "Skyhand"
        )
        override val inputSampleRate: Int = 24000
        override val isDirectGoogle: Boolean = false

        override fun setupMessage(resumptionHandle: String?): String {
            val toolObj = JSONObject()
                .put("type", "function")
                .put("name", ActionValidator.TOOL_NAME)
                .put("description", ActionValidator.TOOL_DESCRIPTION)
                .put("parameters", ActionValidator.desktopToolSchema())

            val session = JSONObject()
                .put("type", "realtime")
                .put("output_modalities", JSONArray().put("audio"))
                .put("instructions", livePrompt(language, preferences))
                .put("tools", JSONArray().put(toolObj))
                .put(
                    "audio",
                    JSONObject().put(
                        "input",
                        JSONObject()
                            .put("format", JSONObject().put("type", "audio/pcm").put("rate", 24000))
                            .put(
                                "turn_detection",
                                JSONObject().put("type", "server_vad").put("silence_duration_ms", 260)
                            )
                    )
                )
            return JSONObject().put("type", "session.update").put("session", session).toString()
        }

        override fun audioMessage(pcmBase64: String): String =
            """{"type":"input_audio_buffer.append","audio":"$pcmBase64"}"""

        override fun imageMessage(jpegBase64: String): String {
            val part = JSONObject()
                .put("type", "input_image")
                .put("image_url", "data:image/jpeg;base64,$jpegBase64")
            val item = JSONObject()
                .put("type", "message")
                .put("role", "user")
                .put("content", JSONArray().put(part))
            return JSONObject().put("type", "conversation.item.create").put("item", item).toString()
        }

        override fun textMessages(text: String, jpegBase64: String?): List<String> {
            val msgs = mutableListOf<String>()
            if (!jpegBase64.isNullOrEmpty()) msgs.add(imageMessage(jpegBase64))
            val part = JSONObject().put("type", "input_text").put("text", text)
            val item = JSONObject()
                .put("type", "message")
                .put("role", "user")
                .put("content", JSONArray().put(part))
            msgs.add(JSONObject().put("type", "conversation.item.create").put("item", item).toString())
            msgs.add("""{"type":"response.create"}""")
            return msgs
        }

        override fun toolResultMessages(
            results: List<Triple<String, String, String>>,
            jpegBase64: String?,
            finishedSilent: Boolean
        ): List<String> {
            val msgs = mutableListOf<String>()
            for ((id, _, output) in results) {
                val item = JSONObject()
                    .put("type", "function_call_output")
                    .put("call_id", id)
                    .put("output", output)
                msgs.add(JSONObject().put("type", "conversation.item.create").put("item", item).toString())
            }
            if (!finishedSilent) {
                if (!jpegBase64.isNullOrEmpty()) msgs.add(imageMessage(jpegBase64))
                msgs.add("""{"type":"response.create"}""")
            }
            return msgs
        }

        override fun parseEvent(rawJson: JSONObject): LiveWireEvent {
            return when (rawJson.optString("type")) {
                "session.created" -> LiveWireEvent(needsSetup = true)
                "session.updated" -> LiveWireEvent(ready = true)
                "input_audio_buffer.speech_started" -> LiveWireEvent(speechStarted = true)
                "input_audio_buffer.speech_stopped" -> LiveWireEvent(speechEnded = true)
                "conversation.item.input_audio_transcription.completed" -> {
                    val tx = rawJson.optString("transcript").ifBlank { null }
                    LiveWireEvent(speechEnded = tx != null, inputTranscript = tx)
                }
                "response.output_audio_transcript.delta", "response.output_text.delta" ->
                    LiveWireEvent(outputTranscript = rawJson.optString("delta").ifEmpty { null })
                "response.output_audio.delta" -> {
                    val b64 = rawJson.optString("delta")
                    LiveWireEvent(audioPcmBase64 = if (b64.isNotEmpty()) listOf(b64) else emptyList())
                }
                "response.done" -> {
                    val resp = rawJson.optJSONObject("response") ?: return LiveWireEvent(error = true)
                    when (val status = resp.optString("status")) {
                        "cancelled" -> LiveWireEvent(interrupted = true)
                        "completed" -> {
                            val out = resp.optJSONArray("output")
                            val calls = mutableListOf<LiveFunctionCall>()
                            if (out != null) {
                                for (i in 0 until out.length()) {
                                    val item = out.optJSONObject(i) ?: continue
                                    if (item.optString("type") == "function_call" && item.optString("status") == "completed") {
                                        val args = try { JSONObject(item.optString("arguments")) } catch (_: Exception) { JSONObject() }
                                        calls.add(
                                            LiveFunctionCall(
                                                id = item.optString("call_id"),
                                                name = item.optString("name"),
                                                args = args
                                            )
                                        )
                                    }
                                }
                            }
                            if (calls.isEmpty()) LiveWireEvent(turnDone = true) else LiveWireEvent(calls = calls)
                        }
                        else -> LiveWireEvent(error = status != "completed")
                    }
                }
                "error" -> LiveWireEvent(error = true)
                else -> LiveWireEvent()
            }
        }
    }
}
