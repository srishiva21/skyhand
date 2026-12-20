package io.opensky.android.providers

import io.opensky.android.commands.ActionStep
import io.opensky.android.commands.ActionValidator
import io.opensky.android.commands.ConversationMemory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Unified HTTP/SSE agent client supporting OpenAI Responses API (`store=false`),
 * Google OpenAI-compat, OpenRouter, Vercel AI Gateway, DeepSeek, TrustedRouter,
 * and self-hosted Ollama / LM Studio / vLLM servers.
 */
class ChatCompletionsClient(
    private val provider: ProviderId,
    private val model: String,
    private val apiKey: String,
    private val customBaseUrl: String = "",
    private val language: String = "auto",
    private val customInstructions: String = "",
    private val client: OkHttpClient = defaultStreamClient(),
    private val overrideEndpoint: String? = null
) {
    companion object {
        const val MAX_ROUNDS = 20
        const val BASE_INSTRUCTIONS = ChatPayloadBuilder.BASE_INSTRUCTIONS
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        fun defaultStreamClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor(GatewayUrlValidator.HttpsEnforcingInterceptor())
            .build()

        fun desktopAsText(content: String): Boolean {
            val text = content.trim()
            if (!text.startsWith("{") && !text.startsWith("<tool_call>")) return false
            return try {
                val stripped = text
                    .removePrefix("<tool_call>")
                    .replace(Regex("\\}\\}?\\s*</tool_call>$"), "}")
                    .trim()
                val obj = JSONObject(stripped)
                if (obj.length() != 1 || !obj.has("steps")) return false
                ActionValidator.parseStepsFromJson(obj)
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    interface Callbacks {
        fun onStatus(status: String)
        suspend fun captureFrameBase64(): String?
        suspend fun observeHints(): String
        suspend fun executeSteps(steps: List<ActionStep>): String
        fun ragContextFor(text: String): String
    }

    private val history = ArrayList<ConversationMemory.Message>()
    @Volatile private var activeCall: Call? = null
    @Volatile private var aborted = false

    fun abortCurrentTurn() {
        aborted = true
        activeCall?.cancel()
        activeCall = null
    }

    fun clearHistory() {
        synchronized(history) { history.clear() }
    }

    fun resolveEndpoint(): String {
        if (!overrideEndpoint.isNullOrBlank()) return overrideEndpoint
        return when (provider) {
            ProviderId.OPENAI -> "https://api.openai.com/v1/responses"
            ProviderId.GOOGLE -> "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"
            ProviderId.OPENROUTER -> "https://openrouter.ai/api/v1/chat/completions"
            ProviderId.VERCEL -> "https://ai-gateway.vercel.sh/v1/chat/completions"
            ProviderId.DEEPSEEK -> "https://api.deepseek.com/chat/completions"
            ProviderId.TRUSTEDROUTER -> "https://api.trustedrouter.com/v1/chat/completions"
            ProviderId.CUSTOM -> {
                val root = GatewayUrlValidator.normalizeBaseUrl(customBaseUrl)
                root + GatewayUrlValidator.chatCompletionsPath(root)
            }
            else -> throw IllegalStateException("${provider.serviceName} does not use HTTP completions.")
        }
    }

    suspend fun ask(userText: String, callbacks: Callbacks): String = withContext(Dispatchers.IO) {
        aborted = false
        val endpoint = resolveEndpoint()
        val useResponsesApi = provider == ProviderId.OPENAI

        val snapHistory = synchronized(history) { history.toList() }
        val dialogueMsgs = ConversationMemory.buildDialogueMessages(userText, snapHistory, customInstructions)
        val isDialogue = dialogueMsgs != null

        val messages = JSONArray()
        if (dialogueMsgs != null) {
            for (m in dialogueMsgs) messages.put(JSONObject().put("role", m.role).put("content", m.content))
        } else {
            messages.put(JSONObject().put("role", "system").put("content", ChatPayloadBuilder.buildSystemPrompt(language, customInstructions)))
            for (m in snapHistory) messages.put(JSONObject().put("role", m.role).put("content", m.content))
        }

        val seenToolIds = HashSet<String>()
        val ragNote = if (!isDialogue) callbacks.ragContextFor(userText) else ""

        for (round in 0 until MAX_ROUNDS) {
            if (aborted) return@withContext "Stopped"

            if (!isDialogue) {
                callbacks.onStatus("Looking…")
                val jpegB64 = callbacks.captureFrameBase64()
                if (aborted) return@withContext "Stopped"
                val hint = callbacks.observeHints()
                if (aborted) return@withContext "Stopped"
                messages.put(buildUserFrameMessage(userText, round, ragNote, hint, jpegB64))
            }

            callbacks.onStatus("Thinking…")
            val payload = if (useResponsesApi) {
                ChatPayloadBuilder.buildOpenAiResponsesPayload(model, messages, isDialogue)
            } else {
                ChatPayloadBuilder.buildChatCompletionsPayload(provider, model, messages, isDialogue)
            }

            val assistantMsg = executeStreamingCall(endpoint, payload, useResponsesApi, callbacks)
                ?: return@withContext "Stopped"
            if (aborted) return@withContext "Stopped"

            if (assistantMsg.toolCalls.isEmpty()) {
                return@withContext finalizeTextReply(userText, assistantMsg.content, isDialogue)
            }

            if (isDialogue || assistantMsg.toolCalls.size != 1) {
                throw IllegalStateException("Unsupported tool request.")
            }
            val tc = assistantMsg.toolCalls[0]
            if (tc.id.isBlank() || tc.name != ActionValidator.TOOL_NAME) {
                throw IllegalStateException("Unsupported tool request.")
            }
            if (!seenToolIds.add(tc.id)) throw IllegalStateException("Paused · Duplicate tool request.")

            val argsObj = try { JSONObject(tc.arguments) } catch (_: Exception) {
                throw IllegalStateException("Invalid tool arguments from ${provider.serviceName}.")
            }
            val toolOutput = callbacks.executeSteps(ActionValidator.parseStepsFromJson(argsObj))
            if (aborted) return@withContext "Stopped"
            appendToolTurn(messages, assistantMsg, tc, toolOutput)
        }

        throw IllegalStateException("Paused after $MAX_ROUNDS steps.")
    }

    private fun buildUserFrameMessage(
        userText: String,
        round: Int,
        ragNote: String,
        hint: String,
        jpegB64: String?
    ): JSONObject {
        val contentArr = JSONArray()
        val promptText = if (round == 0) {
            if (ragNote.isNotEmpty()) "$userText\n[Local Memory: $ragNote]" else userText
        } else "Updated screen after your actions."
        contentArr.put(JSONObject().put("type", "text").put("text", promptText))
        if (hint.isNotEmpty()) contentArr.put(JSONObject().put("type", "text").put("text", hint))
        if (!jpegB64.isNullOrEmpty()) {
            contentArr.put(
                JSONObject()
                    .put("type", "image_url")
                    .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$jpegB64"))
            )
        }
        return JSONObject().put("role", "user").put("content", contentArr)
    }

    private fun executeStreamingCall(
        endpoint: String,
        payload: JSONObject,
        useResponsesApi: Boolean,
        callbacks: Callbacks
    ): AssistantMessage? {
        val req = Request.Builder()
            .url(endpoint)
            .apply {
                if (apiKey.isNotBlank()) header("Authorization", "Bearer $apiKey")
                if (provider == ProviderId.OPENROUTER) header("X-Title", "Skyhand")
            }
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()

        val call = client.newCall(req)
        activeCall = call
        val response = try {
            call.execute()
        } catch (e: IOException) {
            if (aborted) return null
            throw IllegalStateException(ChatPayloadBuilder.friendlyNetworkError(provider, e))
        } finally {
            if (activeCall === call) activeCall = null
        }

        return response.use { res ->
            if (!res.isSuccessful) throw IllegalStateException(ChatPayloadBuilder.friendlyHttpError(provider, res.code))
            val body = res.body ?: throw IllegalStateException("No response from ${provider.serviceName}.")
            val isSse = res.header("Content-Type").orEmpty().trim().lowercase().startsWith("text/event-stream")
            when {
                useResponsesApi -> SseStreamParser.parseOpenAiResponsesStream(
                    body.source(), { aborted }, { p -> if (!aborted) callbacks.onStatus(p) }
                )
                isSse -> SseStreamParser.parseChatCompletionsStream(
                    body.source(), { aborted }, { p -> if (!aborted) callbacks.onStatus(p) }
                )
                else -> SseStreamParser.parseWholeMessage(JSONObject(body.string()))
            }
        }
    }

    private fun finalizeTextReply(userText: String, rawContent: String?, isDialogue: Boolean): String {
        var answer = rawContent?.trim().orEmpty()
        if (answer.isEmpty()) throw IllegalStateException("No answer from this model.")
        synchronized(history) {
            history.add(ConversationMemory.Message("user", userText))
            history.add(ConversationMemory.Message("assistant", answer))
            while (history.size > 8) history.removeAt(0)
        }
        if (!isDialogue && desktopAsText(answer)) {
            answer += "\n\nThese steps came back as text and didn’t run. Choose a model that supports native tool calls."
        }
        return answer
    }

    private fun appendToolTurn(
        messages: JSONArray,
        assistantMsg: AssistantMessage,
        tc: ParsedToolCall,
        toolOutput: String
    ) {
        val lastUserMsg = messages.optJSONObject(messages.length() - 1)
        val lastContent = lastUserMsg?.optJSONArray("content")
        if (lastContent != null && lastContent.length() > 1) {
            lastUserMsg.put("content", JSONArray().put(lastContent.opt(0)))
        }
        val tcJson = JSONObject()
            .put("id", tc.id)
            .put("type", "function")
            .put("function", JSONObject().put("name", tc.name).put("arguments", tc.arguments))
        if (tc.extraContent != null) tcJson.put("extra_content", tc.extraContent)

        val assistantJson = JSONObject()
            .put("role", "assistant")
            .put("content", assistantMsg.content ?: JSONObject.NULL)
            .put("tool_calls", JSONArray().put(tcJson))
        if (assistantMsg.rawOutput != null) assistantJson.put("_raw_output", assistantMsg.rawOutput)

        messages.put(assistantJson)
        messages.put(
            JSONObject()
                .put("role", "tool")
                .put("tool_call_id", tc.id)
                .put("content", toolOutput.ifBlank { "Executed" })
        )
    }
}
