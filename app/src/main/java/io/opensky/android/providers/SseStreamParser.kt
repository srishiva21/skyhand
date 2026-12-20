package io.opensky.android.providers

import okio.BufferedSource
import org.json.JSONArray
import org.json.JSONObject
import java.net.SocketTimeoutException

/**
 * Exact port of opensky-main/app/chat-stream.js and openai.js:readResponse.
 * - Uses AOSP-safe JSON accessors (never coerces JSONObject.NULL into `"null"`).
 * - Enforces a 1 MB UTF-8 response cap, strict finish_reason matching (`tool_calls` vs `stop`),
 *   stops reading immediately on finish, preserves reasoning fields across tool turns,
 *   and rethrows SocketTimeoutException cleanly.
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
    val rawOutput: JSONArray? = null,
    val reasoning: String? = null,
    val reasoningContent: String? = null,
    val reasoningDetails: Any? = null
)

object SseStreamParser {
    private const val MAX_BYTES = 1024 * 1024
    private val EVENT_ERROR_REGEX = Regex("^event:\\s*error\\s*$", RegexOption.IGNORE_CASE)

    private fun invalid(): Nothing = throw IllegalStateException("The model sent an invalid response.")

    private fun parseJsonObject(text: String): JSONObject {
        return try {
            JSONObject(text)
        } catch (_: Exception) {
            invalid()
        }
    }

    /**
     * Reads SSE `data:` events cleanly across split lines / CRLF boundaries with a 1 MB UTF-8 cap.
     * Stops immediately when [onEvent] returns `true` (e.g. final finish_reason received).
     */
    fun readSseEvents(
        source: BufferedSource,
        isAborted: () -> Boolean = { false },
        onEvent: (JSONObject) -> Boolean
    ) {
        var totalBytes = 0
        val dataBuf = StringBuilder()

        while (!isAborted()) {
            val line = try {
                source.readUtf8Line()
            } catch (e: SocketTimeoutException) {
                if (isAborted()) return
                throw e
            } catch (_: Exception) {
                break
            } ?: break

            totalBytes += line.toByteArray(Charsets.UTF_8).size + 1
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
                EVENT_ERROR_REGEX.matches(line.trim()) -> {
                    throw IllegalStateException("The model stream failed.")
                }
                line.isEmpty() && dataBuf.isNotEmpty() -> {
                    val payload = dataBuf.toString().trim()
                    dataBuf.setLength(0)
                    if (payload == "[DONE]") return
                    if (onEvent(parseJsonObject(payload))) return
                }
            }
        }
    }

    /**
     * Validates and parses a non-streaming Chat Completions JSON response.
     */
    fun parseWholeMessage(result: JSONObject): AssistantMessage {
        if (result.optNonNull("error") != null) invalid()
        if (result.optStringOrNull("type") == "error") invalid()
        val choices = result.optJSONArray("choices") ?: invalid()
        if (choices.length() != 1) invalid()
        val choice = choices.optJSONObject(0) ?: invalid()
        if (choice.optNonNull("error") != null) invalid()
        if (choice.has("index") && !choice.isNull("index") && choice.optInt("index", -1) != 0) invalid()

        val msg = choice.optJSONObject("message") ?: invalid()
        if (msg.optNonNull("error") != null) invalid()
        if (!msg.optStringOrNull("refusal").isNullOrEmpty()) invalid()
        if (msg.optNonNull("function_call") != null) invalid()
        val role = msg.optStringSafe("role", "assistant")
        if (role != "assistant") invalid()

        val tcArr = msg.optJSONArray("tool_calls")
        if (msg.optNonNull("tool_calls") != null && tcArr == null) invalid()
        val toolCalls = mutableListOf<ParsedToolCall>()
        if (tcArr != null) {
            for (i in 0 until tcArr.length()) {
                val tc = tcArr.optJSONObject(i) ?: invalid()
                val fn = tc.optJSONObject("function") ?: invalid()
                toolCalls.add(
                    ParsedToolCall(
                        id = tc.optStringSafe("id"),
                        name = fn.optStringSafe("name"),
                        arguments = fn.optStringSafe("arguments"),
                        extraContent = tc.optNonNull("extra_content")
                    )
                )
            }
        }

        val expectedFinish = if (toolCalls.isNotEmpty()) "tool_calls" else "stop"
        val finish = choice.optStringOrNull("finish_reason")
        if (finish != null && finish != expectedFinish) {
            invalid()
        }

        return AssistantMessage(
            content = msg.optStringOrNull("content"),
            toolCalls = toolCalls,
            reasoning = msg.optStringOrNull("reasoning"),
            reasoningContent = msg.optStringOrNull("reasoning_content"),
            reasoningDetails = msg.optNonNull("reasoning_details")
        )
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
        val reasoningBuf = StringBuilder()
        val reasoningContentBuf = StringBuilder()
        var reasoningDetails: Any? = null
        var hasContent = false
        var generationId: String? = null
        var callId = ""
        var callName = ""
        val callArgs = StringBuilder()
        var callExtra: Any? = null
        var hasCall = false
        var finishedResult: AssistantMessage? = null

        readSseEvents(source, isAborted) { chunk ->
            if (chunk.optNonNull("error") != null || chunk.optStringOrNull("type") == "error") {
                throw IllegalStateException("The model stream failed.")
            }
            val choices = chunk.optJSONArray("choices") ?: invalid()
            if (choices.length() == 0) return@readSseEvents false // usage-only chunk
            if (choices.length() != 1) invalid()

            chunk.optStringOrNull("id")?.let { cid ->
                if (generationId == null) generationId = cid
                else if (generationId != cid) invalid()
            }

            val choice = choices.optJSONObject(0) ?: invalid()
            if (choice.optNonNull("error") != null) invalid()
            if (choice.has("index") && !choice.isNull("index") && choice.optInt("index", -1) != 0) invalid()
            if (choice.optNonNull("message") != null) invalid()

            val delta = choice.optJSONObject("delta") ?: JSONObject()
            if (delta.optNonNull("error") != null) invalid()
            if (delta.optNonNull("function_call") != null) invalid()
            if (!delta.optStringOrNull("refusal").isNullOrEmpty()) invalid()
            delta.optStringOrNull("role")?.let { if (it != "assistant") invalid() }

            delta.optStringOrNull("reasoning")?.let { reasoningBuf.append(it) }
            delta.optStringOrNull("reasoning_content")?.let { reasoningContentBuf.append(it) }
            delta.optNonNull("reasoning_details")?.let { reasoningDetails = it }

            delta.optStringOrNull("content")?.let { piece ->
                hasContent = true
                contentBuf.append(piece)
                if (piece.isNotEmpty()) onTextDelta(contentBuf.toString())
            }

            if (delta.optNonNull("tool_calls") != null) {
                val tcs = delta.optJSONArray("tool_calls")
                    ?: throw IllegalStateException("Unsupported tool request.")
                if (tcs.length() > 1) throw IllegalStateException("Unsupported tool request.")
                if (tcs.length() == 1) {
                    val part = tcs.optJSONObject(0) ?: throw IllegalStateException("Unsupported tool request.")
                    if (part.has("index") && !part.isNull("index") && part.optInt("index", -1) != 0) {
                        throw IllegalStateException("Unsupported tool request.")
                    }
                    part.optStringOrNull("type")?.let {
                        if (it != "function") throw IllegalStateException("Unsupported tool request.")
                    }
                    hasCall = true
                    part.optStringOrNull("id")?.let { pid ->
                        if (callId.isNotEmpty() && callId != pid) {
                            throw IllegalStateException("Unsupported tool request.")
                        }
                        callId = pid
                    }
                    val fn = part.optJSONObject("function")
                    if (fn != null) {
                        fn.optStringOrNull("name")?.let { callName += it }
                        fn.optStringOrNull("arguments")?.let { callArgs.append(it) }
                    }
                    part.optNonNull("extra_content")?.let { callExtra = it }
                }
            }

            val finish = choice.optStringOrNull("finish_reason")
            if (finish != null) {
                val reasoning = reasoningBuf.toString().ifEmpty { null }
                val reasoningContent = reasoningContentBuf.toString().ifEmpty { null }
                if (hasCall) {
                    if (finish != "tool_calls" || callId.isBlank() || callName.isBlank()) {
                        throw IllegalStateException("Unsupported tool request.")
                    }
                    val argsText = callArgs.toString()
                    parseJsonObject(argsText)
                    finishedResult = AssistantMessage(
                        content = if (hasContent) contentBuf.toString() else null,
                        toolCalls = listOf(ParsedToolCall(callId, callName, argsText, callExtra)),
                        reasoning = reasoning,
                        reasoningContent = reasoningContent,
                        reasoningDetails = reasoningDetails
                    )
                } else {
                    if (finish != "stop") invalid()
                    finishedResult = AssistantMessage(
                        content = if (hasContent) contentBuf.toString() else null,
                        reasoning = reasoning,
                        reasoningContent = reasoningContent,
                        reasoningDetails = reasoningDetails
                    )
                }
                return@readSseEvents true // Stop reading immediately on finish_reason
            }
            false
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
            when (event.optStringOrNull("type")) {
                "response.output_text.delta" -> {
                    val delta = event.optStringSafe("delta")
                    textBuf.append(delta)
                    if (delta.isNotEmpty()) onTextDelta(textBuf.toString())
                    false
                }
                "response.failed", "response.incomplete", "error" -> {
                    throw IllegalStateException("The model stream failed.")
                }
                "response.completed" -> {
                    val resp = event.optJSONObject("response") ?: invalid()
                    if (resp.optStringOrNull("status") != "completed") invalid()
                    val output = resp.optJSONArray("output") ?: invalid()
                    val calls = mutableListOf<ParsedToolCall>()
                    val outText = StringBuilder()
                    var refusal: String? = null

                    for (i in 0 until output.length()) {
                        val item = output.optJSONObject(i) ?: continue
                        when (item.optStringOrNull("type")) {
                            "function_call" -> {
                                val st = item.optStringSafe("status", "completed")
                                if (st != "completed") invalid()
                                calls.add(
                                    ParsedToolCall(
                                        id = item.optStringSafe("call_id"),
                                        name = item.optStringSafe("name"),
                                        arguments = item.optStringSafe("arguments")
                                    )
                                )
                            }
                            "message" -> {
                                val parts = item.optJSONArray("content") ?: continue
                                for (j in 0 until parts.length()) {
                                    val p = parts.optJSONObject(j) ?: continue
                                    when (p.optStringOrNull("type")) {
                                        "output_text" -> outText.append(p.optStringSafe("text"))
                                        "refusal" -> if (refusal == null) refusal = p.optStringOrNull("refusal")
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
                    true // Stop reading immediately on response.completed
                }
                else -> false
            }
        }

        return finishedResult ?: throw IncompleteResponseException("The model sent an invalid response.")
    }
}
