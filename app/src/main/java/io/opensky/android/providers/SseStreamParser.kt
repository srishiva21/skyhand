package io.opensky.android.providers

import okio.BufferedSource
import org.json.JSONArray
import org.json.JSONObject

/**
 * Exact port of opensky-main/app/chat-stream.js and openai.js:readResponse.
 * - Parses both OpenAI-compatible Chat Completions SSE/JSON and OpenAI Responses API SSE.
 * - Enforces a 1 MB response cap, strict finish_reason matching (`tool_calls` vs `stop`),
 *   and throws IncompleteResponseException on truncated streams so partial tool calls NEVER run.
 */
class IncompleteResponseException(message: String) : Exception(message)

data class ParsedToolCall(
    val id: String,
    val name: String,
    val arguments: String,
    val extraContent: Any? = null
)

data class AssistantMessage(
    val content: String?,
    val toolCalls: List<ParsedToolCall> = emptyList(),
    val rawOutput: JSONArray? = null
)

object SseStreamParser {
    private const val MAX_BYTES = 1024 * 1024

    private fun invalid(): Nothing = throw IllegalStateException("The model sent an invalid response.")

    private fun parseJsonObject(text: String): JSONObject {
        return try {
            JSONObject(text)
        } catch (_: Exception) {
            invalid()
        }
    }

    /**
     * Reads SSE `data:` events cleanly across split lines / CRLF boundaries with a 1 MB cap.
     */
    fun readSseEvents(
        source: BufferedSource,
        isAborted: () -> Boolean = { false },
        onEvent: (JSONObject) -> Unit
    ) {
        var totalBytes = 0
        val dataBuf = StringBuilder()

        while (!isAborted()) {
            val line = try {
                source.readUtf8Line()
            } catch (_: Exception) {
                break
            } ?: break

            totalBytes += line.length + 1
            if (totalBytes > MAX_BYTES) {
                throw IllegalStateException("The model response was too large.")
            }

            when {
                line.startsWith("data:") -> {
                    val value = if (line.length > 5 && line[5] == ' ') line.substring(6) else line.substring(5)
                    if (dataBuf.isNotEmpty()) dataBuf.append('\n')
                    dataBuf.append(value)
                }
                line == "data" -> {
                    if (dataBuf.isNotEmpty()) dataBuf.append('\n')
                }
                line.trim().equals("event: error", ignoreCase = true) -> {
                    throw IllegalStateException("The model stream failed.")
                }
                line.isEmpty() && dataBuf.isNotEmpty() -> {
                    val payload = dataBuf.toString().trim()
                    dataBuf.setLength(0)
                    if (payload == "[DONE]") return
                    onEvent(parseJsonObject(payload))
                }
            }
        }
    }

    /**
     * Validates and parses a non-streaming Chat Completions JSON response.
     */
    fun parseWholeMessage(result: JSONObject): AssistantMessage {
        if (result.has("error") && !result.isNull("error")) invalid()
        if (result.optString("type") == "error") invalid()
        val choices = result.optJSONArray("choices") ?: invalid()
        if (choices.length() != 1) invalid()
        val choice = choices.optJSONObject(0) ?: invalid()
        if (choice.has("error") && !choice.isNull("error")) invalid()
        if (choice.has("index") && choice.optInt("index", 0) != 0) invalid()

        val msg = choice.optJSONObject("message") ?: invalid()
        if (msg.has("error") && !msg.isNull("error")) invalid()
        if (!msg.optString("refusal", "").isNullOrEmpty()) invalid()
        if (msg.has("function_call") && !msg.isNull("function_call")) invalid()
        val role = msg.optString("role", "assistant")
        if (role != "assistant") invalid()

        val tcArr = msg.optJSONArray("tool_calls")
        if (msg.has("tool_calls") && !msg.isNull("tool_calls") && tcArr == null) invalid()
        val toolCalls = mutableListOf<ParsedToolCall>()
        if (tcArr != null) {
            for (i in 0 until tcArr.length()) {
                val tc = tcArr.optJSONObject(i) ?: invalid()
                val fn = tc.optJSONObject("function") ?: invalid()
                toolCalls.add(
                    ParsedToolCall(
                        id = tc.optString("id", ""),
                        name = fn.optString("name", ""),
                        arguments = fn.optString("arguments", ""),
                        extraContent = tc.opt("extra_content")
                    )
                )
            }
        }

        val expectedFinish = if (toolCalls.isNotEmpty()) "tool_calls" else "stop"
        if (choice.has("finish_reason") && !choice.isNull("finish_reason")) {
            val finish = choice.optString("finish_reason")
            if (finish != expectedFinish && finish != "length") {
                invalid()
            }
        }

        val content = if (msg.has("content") && !msg.isNull("content")) msg.optString("content") else null
        return AssistantMessage(content = content, toolCalls = toolCalls)
    }

    /**
     * Parses a streaming Chat Completions SSE body (`text/event-stream`).
     */
    fun parseChatCompletionsStream(
        source: BufferedSource,
        isAborted: () -> Boolean = { false },
        onTextDelta: (String) -> Unit = {}
    ): AssistantMessage {
        val contentBuf = StringBuilder()
        var hasContent = false
        var generationId: String? = null
        var callId = ""
        var callName = ""
        val callArgs = StringBuilder()
        var callExtra: Any? = null
        var hasCall = false
        var finishedResult: AssistantMessage? = null

        readSseEvents(source, isAborted) { chunk ->
            if (finishedResult != null) return@readSseEvents
            if ((chunk.has("error") && !chunk.isNull("error")) || chunk.optString("type") == "error") {
                throw IllegalStateException("The model stream failed.")
            }
            val choices = chunk.optJSONArray("choices") ?: invalid()
            if (choices.length() == 0) return@readSseEvents // usage-only chunk
            if (choices.length() != 1) invalid()

            if (chunk.has("id") && !chunk.isNull("id")) {
                val cid = chunk.optString("id")
                if (generationId == null) generationId = cid
                else if (generationId != cid) invalid()
            }

            val choice = choices.optJSONObject(0) ?: invalid()
            if (choice.has("error") && !choice.isNull("error")) invalid()
            if (choice.has("index") && choice.optInt("index", 0) != 0) invalid()
            if (choice.has("message") && !choice.isNull("message")) invalid()

            val delta = choice.optJSONObject("delta") ?: JSONObject()
            if (delta.has("error") && !delta.isNull("error")) invalid()
            if (delta.has("function_call") && !delta.isNull("function_call")) invalid()
            if (!delta.optString("refusal", "").isNullOrEmpty()) invalid()
            if (delta.has("role") && !delta.isNull("role") && delta.optString("role") != "assistant") invalid()

            if (delta.has("content") && !delta.isNull("content")) {
                val piece = delta.optString("content")
                hasContent = true
                contentBuf.append(piece)
                if (piece.isNotEmpty()) onTextDelta(contentBuf.toString())
            }

            if (delta.has("tool_calls") && !delta.isNull("tool_calls")) {
                val tcs = delta.optJSONArray("tool_calls")
                    ?: throw IllegalStateException("Unsupported tool request.")
                if (tcs.length() > 1) throw IllegalStateException("Unsupported tool request.")
                if (tcs.length() == 1) {
                    val part = tcs.optJSONObject(0) ?: throw IllegalStateException("Unsupported tool request.")
                    if (part.has("index") && part.optInt("index", 0) != 0) {
                        throw IllegalStateException("Unsupported tool request.")
                    }
                    if (part.has("type") && !part.isNull("type") && part.optString("type") != "function") {
                        throw IllegalStateException("Unsupported tool request.")
                    }
                    hasCall = true
                    if (part.has("id") && !part.isNull("id")) {
                        val pid = part.optString("id")
                        if (callId.isNotEmpty() && callId != pid) {
                            throw IllegalStateException("Unsupported tool request.")
                        }
                        callId = pid
                    }
                    val fn = part.optJSONObject("function")
                    if (fn != null) {
                        if (fn.has("name") && !fn.isNull("name")) callName += fn.optString("name")
                        if (fn.has("arguments") && !fn.isNull("arguments")) callArgs.append(fn.optString("arguments"))
                    }
                    if (part.has("extra_content") && !part.isNull("extra_content")) {
                        callExtra = part.opt("extra_content")
                    }
                }
            }

            if (choice.has("finish_reason") && !choice.isNull("finish_reason")) {
                val finish = choice.optString("finish_reason")
                if (hasCall) {
                    if (finish != "tool_calls" || callId.isBlank() || callName.isBlank()) {
                        throw IllegalStateException("Unsupported tool request.")
                    }
                    val argsText = callArgs.toString()
                    parseJsonObject(argsText) // Ensure complete valid JSON
                    finishedResult = AssistantMessage(
                        content = if (hasContent) contentBuf.toString() else null,
                        toolCalls = listOf(ParsedToolCall(callId, callName, argsText, callExtra))
                    )
                } else {
                    if (finish != "stop") invalid()
                    finishedResult = AssistantMessage(
                        content = if (hasContent) contentBuf.toString() else null
                    )
                }
            }
        }

        return finishedResult ?: throw IncompleteResponseException("The model response ended early.")
    }

    /**
     * Parses OpenAI Responses API SSE stream (`POST /v1/responses`, ported from app/openai.js).
     */
    fun parseOpenAiResponsesStream(
        source: BufferedSource,
        isAborted: () -> Boolean = { false },
        onTextDelta: (String) -> Unit = {}
    ): AssistantMessage {
        val textBuf = StringBuilder()
        var finishedResult: AssistantMessage? = null

        readSseEvents(source, isAborted) { event ->
            if (finishedResult != null) return@readSseEvents
            when (event.optString("type")) {
                "response.output_text.delta" -> {
                    val delta = event.optString("delta", "")
                    textBuf.append(delta)
                    if (delta.isNotEmpty()) onTextDelta(textBuf.toString())
                }
                "response.failed", "response.incomplete", "error" -> {
                    throw IllegalStateException("The model stream failed.")
                }
                "response.completed" -> {
                    val resp = event.optJSONObject("response") ?: invalid()
                    if (resp.optString("status") != "completed") invalid()
                    val output = resp.optJSONArray("output") ?: invalid()
                    val calls = mutableListOf<ParsedToolCall>()
                    val outText = StringBuilder()
                    var refusal: String? = null

                    for (i in 0 until output.length()) {
                        val item = output.optJSONObject(i) ?: continue
                        when (item.optString("type")) {
                            "function_call" -> {
                                val st = item.optString("status", "completed")
                                if (st != "completed") invalid()
                                calls.add(
                                    ParsedToolCall(
                                        id = item.optString("call_id"),
                                        name = item.optString("name"),
                                        arguments = item.optString("arguments")
                                    )
                                )
                            }
                            "message" -> {
                                val parts = item.optJSONArray("content") ?: continue
                                for (j in 0 until parts.length()) {
                                    val p = parts.optJSONObject(j) ?: continue
                                    if (p.optString("type") == "output_text") {
                                        outText.append(p.optString("text"))
                                    } else if (p.optString("type") == "refusal" && refusal == null) {
                                        refusal = p.optString("refusal")
                                    }
                                }
                            }
                        }
                    }

                    val finalText = outText.toString().ifEmpty { refusal }
                    finishedResult = AssistantMessage(
                        content = finalText,
                        toolCalls = calls,
                        rawOutput = output
                    )
                }
            }
        }

        return finishedResult ?: throw IncompleteResponseException("The model sent an invalid response.")
    }
}
