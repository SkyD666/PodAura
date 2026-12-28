package com.skyd.podaura.nano.runtime.client

import ai.koog.prompt.message.ResponseMetaInfo
import ai.koog.prompt.streaming.IncompleteStreamException
import ai.koog.prompt.streaming.StreamFrame
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantFailure
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.AssistantReasoningEffort
import com.skyd.podaura.nano.runtime.NanoStreamGuard
import com.skyd.podaura.nano.runtime.NanoWireProtocol
import com.skyd.podaura.nano.runtime.intField
import com.skyd.podaura.nano.runtime.isPresent
import com.skyd.podaura.nano.runtime.nanoJson
import com.skyd.podaura.nano.runtime.stringField
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.concurrent.Volatile

/** Per-transport state; only this turn's tool exchanges are retained, never chat history. */
internal class NanoResponses(
    private val reasoningEffort: AssistantReasoningEffort,
) : NanoWireProtocol {
    private data class Exchange(val output: JsonArray, val projected: List<JsonObject>)

    private val exchanges = mutableListOf<Exchange>()

    @Volatile
    private var activeStream: ResponsesStreamGuard? = null

    fun isCommentary(index: Int?): Boolean = activeStream?.isCommentary(index) == true

    fun isIncomplete(): Boolean = activeStream?.isIncomplete() == true

    override fun openStream(): NanoStreamGuard {
        val guard = ResponsesStreamGuard(
            responses = this,
            onClose = { closed ->
                if (activeStream === closed) activeStream = null
            },
        )
        activeStream = guard
        return guard
    }

    override fun request(raw: String): String {
        val request = nanoJson.parseToJsonElement(raw).jsonObjectOrFail()
        val input = (request["input"] as? JsonArray)?.toMutableList() ?: invalidResponse()
        // Koog 1.3 drops message phase/id and splits content parts. Restore exact output items,
        // anchored by unique tool call IDs, so reasoning and commentary keep their original order.
        for (exchange in exchanges.asReversed()) {
            val anchor =
                exchange.projected.indexOfFirst { it.stringField("type") == "function_call" }
            val callId = exchange.projected[anchor].stringField("call_id")
            val found = input.indexOfFirst {
                it is JsonObject &&
                        it.stringField("type") == "function_call" &&
                        it.stringField("call_id") == callId
            }
            if (found < 0) continue // Selection/reply prompts intentionally contain fresh snapshots.
            val start = found - anchor
            if (start < 0 || start + exchange.projected.size > input.size ||
                exchange.projected.indices.any {
                    !matches(
                        exchange.projected[it],
                        input[start + it]
                    )
                }
            ) {
                invalidResponse()
            }
            repeat(exchange.projected.size) { input.removeAt(start) }
            input.addAll(start, exchange.output)
        }
        return JsonObject(request.toMutableMap().apply {
            put("input", JsonArray(input))
            put("store", JsonPrimitive(false))
            put("include", buildJsonArray { add(JsonPrimitive("reasoning.encrypted_content")) })
            put("reasoning", buildJsonObject { put("effort", reasoningEffort.id) })
            remove("temperature")
            remove("top_p")
            remove("top_logprobs")
            remove("logprobs")
            (request["tools"] as? JsonArray)?.let { tools ->
                put("tools", JsonArray(tools.map { tool ->
                    val function = tool.jsonObjectOrFail()
                    if (function.stringField("type") != "function") invalidResponse()
                    JsonObject(function + ("strict" to JsonPrimitive(false)))
                }))
            }
        }).toString()
    }

    override fun response(raw: String): String {
        val response = nanoJson.parseToJsonElement(raw).jsonObjectOrFail()
        val output = completedOutput(response = response, failure = AssistantError.INVALID_OUTPUT)
        recordOutput(output = output, failure = AssistantError.INVALID_OUTPUT)
        return raw
    }

    fun recordOutput(
        output: JsonArray,
        failure: AssistantFailure,
        streaming: Boolean = false,
    ) {
        if (output.none { (it as? JsonObject)?.stringField("type") == "function_call" }) return
        if (exchanges.size >= AssistantLimits.MODEL_CALLS) {
            throw AssistantException(AssistantError.BUDGET_EXHAUSTED)
        }
        fun fail(): Nothing = throw AssistantException(failure)
        val projected = output.flatMap { item ->
            val value = item as? JsonObject ?: fail()
            when (value.stringField("type")) {
                "reasoning" -> {
                    // Koog 1.3 omits hidden streaming reasoning items that have neither summary nor content.
                    val hasSummary = (value["summary"] as? JsonArray)?.isNotEmpty() == true
                    val hasContent = (value["content"] as? JsonArray)?.isNotEmpty() == true
                    if (streaming && !hasSummary && !hasContent) emptyList() else listOf(value)
                }

                "function_call" -> listOf(value)
                "message" -> (value["content"] as? JsonArray)?.map { content ->
                    val part = content as? JsonObject ?: fail()
                    val text = part.stringField("text") ?: part.stringField("refusal") ?: fail()
                    buildJsonObject {
                        put("type", "message")
                        put("text", text)
                    }
                } ?: fail()

                else -> fail()
            }
        }
        val knownIds = exchanges
            .flatMap { it.projected }
            .filter { it.stringField("type") == "function_call" }
            .map { it.stringField("call_id") }
        val newIds = projected
            .filter { it.stringField("type") == "function_call" }
            .map { it.stringField("call_id") }
        if (newIds.any { it.isNullOrBlank() || it in knownIds } ||
            newIds.distinct().size != newIds.size
        ) {
            fail()
        }
        exchanges += Exchange(output, projected)
    }

    private fun matches(expected: JsonObject, actual: JsonElement): Boolean {
        val item = actual as? JsonObject ?: return false
        if (item.stringField("type") != expected.stringField("type")) return false
        return when (expected.stringField("type")) {
            "reasoning" -> item.stringField("id") == expected.stringField("id")
            "function_call" -> listOf("call_id", "name", "arguments")
                .all { item[it] == expected[it] }

            "message" -> item.stringField("role") == "assistant" &&
                    ((item["content"] as? JsonArray)?.singleOrNull() as? JsonObject)?.stringField("text") ==
                    expected.stringField("text")

            else -> false
        }
    }
}

/** Responses terminates with response.completed, not Chat Completions' [DONE]. */
private class ResponsesStreamGuard(
    private val responses: NanoResponses,
    private val onClose: (ResponsesStreamGuard) -> Unit,
) : NanoStreamGuard {
    private val text = StringBuilder()
    private val commentaryIndices = mutableSetOf<Int>()
    private var completed = false
    private var incomplete = false
    private var deferredFailure: AssistantFailure? = null

    fun isCommentary(index: Int?): Boolean = index != null && index in commentaryIndices

    fun isIncomplete(): Boolean = incomplete

    private fun fail(
        error: AssistantFailure = AssistantError.STREAM_INTERRUPTED,
        markCompleted: Boolean = false,
    ): String? {
        if (deferredFailure == null) deferredFailure = error
        if (markCompleted) completed = true
        return null
    }

    override fun accept(raw: String): String? {
        if (deferredFailure != null) return null
        if (completed) return fail()
        val event = runCatching { nanoJson.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: return fail()
        when (event.stringField("type")) {
            "response.incomplete" -> {
                incomplete = true
                completed = true
                return null
            }

            "response.failed", "error" -> return fail(
                AssistantError.INVALID_OUTPUT,
                markCompleted = true
            )

            "response.output_item.added" -> onItemAdded(event)
            "response.output_text.delta" -> if (!onTextDelta(event)) return null
            "response.completed" -> if (!onCompleted(event)) return null
        }
        return raw
    }

    override fun finish() {
        deferredFailure?.let { throw AssistantException(it) }
        if (!completed) interrupted()
    }

    override fun close() {
        onClose(this)
    }

    private fun onItemAdded(event: JsonObject) {
        val item = event["item"] as? JsonObject
        if (item?.stringField("type") == "message" && item.stringField("phase") == "commentary") {
            event.intField("output_index")?.let { commentaryIndices += it }
        }
    }

    private fun onTextDelta(event: JsonObject): Boolean {
        val delta = event.stringField("delta")
        if (delta == null) {
            fail()
            return false
        }
        text.append(delta)
        if (text.length > AssistantLimits.PROMPT_BYTES) {
            fail()
            return false
        }
        return true
    }

    private fun onCompleted(event: JsonObject): Boolean {
        val response = event["response"] as? JsonObject
            ?: return fail(AssistantError.INVALID_OUTPUT, markCompleted = true) != null
        val output = try {
            completedOutput(response = response, failure = AssistantError.INVALID_OUTPUT)
        } catch (failure: AssistantException) {
            fail(failure.error, markCompleted = true)
            return false
        }
        val hasToolCalls =
            output.any { (it as? JsonObject)?.stringField("type") == "function_call" }
        if (hasToolCalls) {
            try {
                responses.recordOutput(
                    output = output,
                    failure = AssistantError.INVALID_OUTPUT,
                    streaming = true,
                )
            } catch (failure: AssistantException) {
                fail(failure.error, markCompleted = true)
                return false
            }
        } else {
            val finalText = extractFinalText(output)
            if (finalText == null || finalText != text.toString()) {
                fail(AssistantError.INVALID_OUTPUT, markCompleted = true)
                return false
            }
        }
        completed = true
        return true
    }

    private fun extractFinalText(output: JsonArray): String? = buildString {
        output.forEach { item ->
            val value = item as? JsonObject ?: return null
            when (value.stringField("type")) {
                "reasoning" -> Unit
                "message" -> {
                    if (value.stringField("role") != "assistant") return null
                    val content = value["content"] as? JsonArray ?: return null
                    content.forEach {
                        val part = it as? JsonObject ?: return null
                        if (part.stringField("type") != "output_text") return null
                        append(part.stringField("text") ?: return null)
                    }
                }

                else -> return null
            }
        }
    }
}

/** Koog 1.3 omits TextComplete for normal Responses messages and supplies End(null). */
internal fun Flow<StreamFrame>.normalizeResponsesFrames(
    responses: NanoResponses,
    onStreamComplete: () -> Unit = {},
    onStreamCleanup: () -> Unit = {},
): Flow<StreamFrame> = flow {
    val text = StringBuilder()
    val commentary = StringBuilder()
    val bufferedReasoning = mutableListOf<StreamFrame.ReasoningComplete>()
    var sawTextComplete = false
    var sawToolCalls = false
    var endFrame: StreamFrame.End? = null
    var truncated = false

    suspend fun flushCommentary() {
        if (commentary.isNotEmpty()) {
            emit(StreamFrame.TextComplete(commentary.toString()))
            commentary.clear()
        }
    }

    suspend fun flushReasoning() {
        if (bufferedReasoning.isNotEmpty()) {
            bufferedReasoning.forEach { emit(it) }
            bufferedReasoning.clear()
        }
    }

    try {
        try {
            collect { frame ->
                if (endFrame != null) interrupted()
                when (frame) {
                    is StreamFrame.TextDelta -> {
                        if (responses.isCommentary(frame.index)) {
                            commentary.append(frame.text)
                            if (commentary.length > AssistantLimits.PROMPT_BYTES) interrupted()
                        } else {
                            // Real final_answer text arrived: drop commentary so it never leaks or
                            // corrupts JSON card output, and flush any buffered reasoning in order.
                            commentary.clear()
                            flushReasoning()
                            text.append(frame.text)
                            if (text.length > AssistantLimits.PROMPT_BYTES) interrupted()
                            emit(frame)
                        }
                    }

                    is StreamFrame.TextComplete -> {
                        sawTextComplete = true
                        emit(frame)
                    }

                    is StreamFrame.ReasoningDelta -> {
                        if (commentary.isNotEmpty()) {
                            emit(StreamFrame.ReasoningDelta(index = frame.index))
                        } else {
                            emit(frame)
                        }
                    }

                    is StreamFrame.ReasoningComplete -> {
                        if (commentary.isNotEmpty()) {
                            bufferedReasoning += frame
                        } else {
                            emit(frame)
                        }
                    }

                    is StreamFrame.ToolCallComplete -> {
                        flushCommentary()
                        flushReasoning()
                        sawToolCalls = true
                        emit(frame)
                    }

                    is StreamFrame.End -> {
                        endFrame = frame
                    }

                    else -> emit(frame)
                }
            }
        } catch (incompleteError: IncompleteStreamException) {
            if (responses.isIncomplete()) {
                truncated = true
                endFrame = StreamFrame.End("length", ResponseMetaInfo.Empty)
            } else {
                onStreamComplete()
                throw incompleteError
            }
        }
        onStreamComplete()
    } finally {
        onStreamCleanup()
    }
    val end = endFrame ?: interrupted()
    if (truncated) {
        flushReasoning()
        emit(StreamFrame.End("length", end.metaInfo))
        return@flow
    }
    if (!sawToolCalls) {
        flushReasoning()
        if (text.isEmpty() && commentary.isNotEmpty()) {
            val buffered = commentary.toString()
            text.append(buffered)
            emit(StreamFrame.TextDelta(buffered))
            commentary.clear()
        }
        // The HTTP guard already matched these deltas to the successful terminal output.
        if (!sawTextComplete && text.isNotEmpty()) {
            emit(StreamFrame.TextComplete(text.toString()))
        }
    } else {
        flushCommentary()
        flushReasoning()
    }
    emit(StreamFrame.End(if (sawToolCalls) "tool_calls" else "stop", end.metaInfo))
}

private fun completedOutput(response: JsonObject, failure: AssistantFailure): JsonArray {
    if (response.stringField("status") != "completed" ||
        response["error"].isPresent() ||
        response["incomplete_details"].isPresent()
    ) {
        throw AssistantException(failure)
    }
    val output = response["output"] as? JsonArray ?: throw AssistantException(failure)
    if (output.isEmpty() || output.any {
            it !is JsonObject || it.stringField("status")
                .let { status -> status != null && status != "completed" }
        }
    ) {
        throw AssistantException(failure)
    }
    return output
}

private fun JsonElement.jsonObjectOrFail() = this as? JsonObject ?: invalidResponse()
private fun invalidResponse(): Nothing = throw AssistantException(AssistantError.INVALID_OUTPUT)
private fun interrupted(): Nothing = throw AssistantException(AssistantError.STREAM_INTERRUPTED)
