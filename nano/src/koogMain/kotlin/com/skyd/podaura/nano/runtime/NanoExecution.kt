package com.skyd.podaura.nano.runtime

import ai.koog.agents.core.tools.ToolDescriptor
import ai.koog.agents.core.tools.ToolParameterDescriptor
import ai.koog.agents.core.tools.ToolParameterType
import ai.koog.http.client.KoogHttpClientException
import ai.koog.prompt.Prompt
import ai.koog.prompt.dsl.ModerationResult
import ai.koog.prompt.executor.model.PromptExecutor
import ai.koog.prompt.llm.LLModel
import ai.koog.prompt.message.Message
import ai.koog.prompt.message.MessagePart
import ai.koog.prompt.message.ResponseMetaInfo
import ai.koog.prompt.streaming.IncompleteStreamException
import ai.koog.prompt.streaming.StreamFrame
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantFailure
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.AssistantRunEvent
import com.skyd.podaura.nano.core.AssistantTimeouts
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Duration.Companion.milliseconds

internal val nanoJson = Json { encodeDefaults = true }

internal val TRUNCATED_FINISH_REASONS = setOf("length", "content_filter", "max_tokens", "MAX_TOKENS")

internal fun JsonElement?.isPresent(): Boolean = this != null && this != JsonNull

internal fun JsonObject.stringField(name: String): String? =
    (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonObject.intField(name: String): Int? =
    (get(name) as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull()

internal fun JsonObject.boolField(name: String): Boolean? =
    (get(name) as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toBooleanStrictOrNull()

internal fun promptBytes(prompt: Prompt, tools: List<ToolDescriptor> = emptyList()): Int =
    nanoJson.encodeToString(prompt).encodeToByteArray().size +
            // ToolDescriptor is not @Serializable in Koog 1.3.0; encode its wire JSON schema shape.
            nanoJson.encodeToString(JsonArray(tools.map { it.toSchemaJson() })).encodeToByteArray().size

private fun ToolDescriptor.toSchemaJson(): JsonObject = buildJsonObject {
    put("type", "function")
    put("function", buildJsonObject {
        put("name", name)
        put("description", description)
        put("parameters", buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                (requiredParameters + optionalParameters).forEach { param ->
                    put(param.name, param.toSchemaJson())
                }
            })
            if (requiredParameters.isNotEmpty()) {
                put("required", buildJsonArray { requiredParameters.forEach { add(it.name) } })
            }
        })
    })
}

private fun ToolParameterDescriptor.toSchemaJson(): JsonObject = buildJsonObject {
    if (description.isNotEmpty()) put("description", description)
    type.toSchemaJson().forEach { (key, value) -> put(key, value) }
}

private fun ToolParameterType.toSchemaJson(): JsonObject = when (this) {
    is ToolParameterType.Enum -> buildJsonObject {
        put("type", "string")
        put("enum", buildJsonArray { entries.forEach { add(it) } })
    }

    is ToolParameterType.List -> buildJsonObject {
        put("type", "array")
        put("items", itemsType.toSchemaJson())
    }

    is ToolParameterType.Object -> buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {
            properties.forEach { put(it.name, it.toSchemaJson()) }
        })
        if (requiredProperties.isNotEmpty()) {
            put("required", buildJsonArray { requiredProperties.forEach { add(it) } })
        }
        additionalProperties?.let { put("additionalProperties", it) }
        additionalPropertiesType?.let { put("additionalProperties", it.toSchemaJson()) }
    }

    is ToolParameterType.AnyOf -> buildJsonObject {
        put("anyOf", buildJsonArray { types.forEach { add(it.toSchemaJson()) } })
    }

    else -> buildJsonObject { put("type", name.lowercase()) }
}

/** Count the actual executor boundary for every model request. */
internal class BudgetedExecutor(
    private val delegate: PromptExecutor,
    private val timeouts: AssistantTimeouts = AssistantTimeouts.STANDARD,
) : PromptExecutor() {
    var calls = 0
        private set

    private fun admit(prompt: Prompt, tools: List<ToolDescriptor>) {
        if (calls >= AssistantLimits.MODEL_CALLS ||
            promptBytes(prompt, tools) > AssistantLimits.PROMPT_BYTES
        ) {
            throw AssistantException(AssistantError.BUDGET_EXHAUSTED)
        }
        calls++
    }

    override suspend fun execute(
        prompt: Prompt,
        model: LLModel,
        tools: List<ToolDescriptor>
    ): Message.Assistant {
        admit(prompt, tools)
        return try {
            withTimeoutOrNull(timeouts.requestMillis.milliseconds) {
                delegate.execute(
                    prompt = prompt,
                    model = model,
                    tools = tools
                ).also { response ->
                    // Structured parsing must not accept valid-looking JSON from a truncated response.
                    if (response.finishReason in TRUNCATED_FINISH_REASONS) {
                        throw AssistantException(AssistantError.INVALID_OUTPUT)
                    }
                }
            }
                ?: throw AssistantException(AssistantError.TIMEOUT)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            throw AssistantException(failure.assistantError())
        }
    }

    override fun executeStreaming(
        prompt: Prompt,
        model: LLModel,
        tools: List<ToolDescriptor>
    ): Flow<StreamFrame> = flow {
        admit(prompt, tools)
        try {
            delegate.executeStreaming(prompt = prompt, model = model, tools = tools)
                .collect { emit(it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            throw AssistantException(failure.assistantError())
        }
    }

    override suspend fun moderate(prompt: Prompt, model: LLModel): ModerationResult =
        throw AssistantException(AssistantError.UNAVAILABLE)

    // The enclosing transport owns the executor, including while its agent is being closed.
    override fun close() = Unit
}

internal fun Throwable.assistantError(): AssistantFailure {
    var current: Throwable? = this
    repeat(8) {
        when (val error = current) {
            is AssistantException -> return error.error
            is KoogHttpClientException -> when (error.statusCode) {
                401, 403 -> return AssistantError.AUTHENTICATION
                404 -> return AssistantError.ENDPOINT_OR_MODEL
                429 -> return requestLimitError(error.errorBody)
                in 300..399 -> return AssistantError.INVALID_ADDRESS
                400, 405, 422 -> return AssistantError.ENDPOINT_OR_MODEL
            }

            is HttpRequestTimeoutException, is ConnectTimeoutException, is SocketTimeoutException ->
                return AssistantError.TIMEOUT

            is IncompleteStreamException -> return AssistantError.STREAM_INTERRUPTED
            is SerializationException -> return AssistantError.INVALID_OUTPUT
        }
        current = current?.cause
    }
    return AssistantError.NETWORK
}

private fun requestLimitError(body: String?): AssistantFailure {
    // Only recognize bounded, structured codes. Never expose or match free-form server messages.
    val error = body?.takeIf { it.length <= 16_384 }?.let {
        runCatching {
            (nanoJson.parseToJsonElement(it) as? JsonObject)?.get("error") as? JsonObject
        }.getOrNull()
    }

    fun field(name: String) = (error?.get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content
    return when (field("code")) {
        "insufficient_quota", "credit_balance_exhausted", "organization_spend_limit_exceeded",
        "project_spend_limit_exceeded", "organization_usage_limit_exceeded" -> AssistantError.QUOTA_EXCEEDED

        "rate_limit_exceeded", "rate_limit_error", "slow_down" -> AssistantError.RATE_LIMIT
        else -> when (field("type")) {
            "insufficient_quota" -> AssistantError.QUOTA_EXCEEDED
            "rate_limit_error", "rate_limit_exceeded" -> AssistantError.RATE_LIMIT
            else -> AssistantError.REQUEST_LIMITED
        }
    }
}

/** No TextComplete replay, reasoning, tool payloads, or synthesized typing events. */
internal suspend fun collectReply(
    frames: Flow<StreamFrame>,
    timeouts: AssistantTimeouts = AssistantTimeouts.STANDARD,
    delta: suspend (String) -> Unit,
) {
    val finished = withTimeoutOrNull(timeouts.requestMillis.milliseconds) {
        coroutineScope {
            val firstText = CompletableDeferred<Unit>()
            val watchdog = launch {
                if (withTimeoutOrNull(timeouts.idleMillis.milliseconds) { firstText.await() } == null) {
                    throw AssistantException(AssistantError.STREAM_INTERRUPTED)
                }
            }
            val text = StringBuilder()
            var complete = false
            var ended = false
            try {
                frames.collectWithIdleTimeout(
                    idleMillis = timeouts.idleMillis,
                    onIdleTimeout = { throw AssistantException(AssistantError.STREAM_INTERRUPTED) },
                ) { frame ->
                    if (ended) throw AssistantException(AssistantError.STREAM_INTERRUPTED)
                    when (frame) {
                        is StreamFrame.TextDelta -> {
                            if (complete) throw AssistantException(AssistantError.STREAM_INTERRUPTED)
                            if (frame.text.isNotEmpty()) {
                                firstText.complete(Unit)
                                val remaining = AssistantLimits.REPLY_CHARS - text.length
                                val part = frame.text.take(remaining)
                                if (part.isNotEmpty()) {
                                    text.append(part)
                                    delta(part)
                                }
                                if (part.length < frame.text.length) {
                                    throw AssistantException(AssistantError.STREAM_INTERRUPTED)
                                }
                            }
                        }

                        is StreamFrame.TextComplete -> {
                            if (complete || frame.text != text.toString()) {
                                throw AssistantException(AssistantError.STREAM_INTERRUPTED)
                            }
                            complete = true
                        }

                        is StreamFrame.End -> {
                            if (frame.finishReason != "stop" || !complete || text.isBlank()) {
                                throw AssistantException(AssistantError.STREAM_INTERRUPTED)
                            }
                            ended = true
                        }

                        is StreamFrame.ToolCallDelta, is StreamFrame.ToolCallComplete ->
                            throw AssistantException(AssistantError.STREAM_INTERRUPTED)

                        else -> Unit
                    }
                }
                if (!ended) throw AssistantException(AssistantError.STREAM_INTERRUPTED)
            } finally {
                watchdog.cancel()
            }
        }
        true
    }
    if (finished != true) throw AssistantException(AssistantError.STREAM_INTERRUPTED)
}

/**
 * Collects sequentially in the same coroutine as upstream so an immediate post-emit failure never
 * races ahead of downstream processing, while still enforcing per-frame idle timeouts.
 */
private suspend fun <T> Flow<T>.collectWithIdleTimeout(
    idleMillis: Long,
    onIdleTimeout: () -> Nothing,
    action: suspend (T) -> Unit,
) = coroutineScope {
    val timedOut = CompletableDeferred<Unit>()
    val beats = Channel<Unit>(Channel.CONFLATED)
    val collectorJob = launch(start = CoroutineStart.LAZY) {
        try {
            collect { value ->
                beats.trySend(Unit)
                action(value)
            }
        } finally {
            beats.close()
        }
    }
    val watchdog = launch {
        while (true) {
            val received = withTimeoutOrNull(idleMillis.milliseconds) {
                beats.receiveCatching()
            }
            if (received == null) {
                timedOut.complete(Unit)
                collectorJob.cancel()
                return@launch
            }
            if (received.isClosed) return@launch
        }
    }
    collectorJob.start()
    collectorJob.join()
    watchdog.cancel()
    if (timedOut.isCompleted) {
        currentCoroutineContext().ensureActive()
        onIdleTimeout()
    }
}

/** Defer End until upstream completes so missing [DONE] fails after delivering buffered deltas. */
internal fun Flow<StreamFrame>.verifyChatStream(
    onStreamComplete: () -> Unit,
    onStreamCleanup: () -> Unit = {},
): Flow<StreamFrame> = flow {
    var endFrame: StreamFrame.End? = null
    try {
        try {
            collect { frame ->
                if (endFrame != null) throw AssistantException(AssistantError.STREAM_INTERRUPTED)
                if (frame is StreamFrame.End) {
                    endFrame = frame
                } else {
                    emit(frame)
                }
            }
        } catch (incomplete: IncompleteStreamException) {
            onStreamComplete()
            throw incomplete
        }
        onStreamComplete()
    } finally {
        onStreamCleanup()
    }
    emit(endFrame ?: throw AssistantException(AssistantError.STREAM_INTERRUPTED))
}

/** Emit public completion only after the protocol's HTTP guard has validated the whole stream. */
internal fun Flow<StreamFrame>.normalizeNativeFrames(
    textReason: String,
    toolReason: String,
    onStreamComplete: () -> Unit = {},
    onStreamCleanup: () -> Unit = {},
    stripReasoning: Boolean = false,
): Flow<StreamFrame> = flow {
    val text = StringBuilder()
    var sawToolCalls = false
    var endReason: String? = null
    var endMeta: ResponseMetaInfo? = null
    var endSeen = false
    var unexpectedEnd = false
    try {
        try {
            collect { frame ->
                if (endSeen) throw AssistantException(AssistantError.STREAM_INTERRUPTED)
                when (frame) {
                    is StreamFrame.TextDelta -> {
                        text.append(frame.text)
                        if (text.length > AssistantLimits.PROMPT_BYTES) {
                            throw AssistantException(AssistantError.STREAM_INTERRUPTED)
                        }
                        emit(frame)
                    }

                    is StreamFrame.ReasoningDelta -> {
                        // Keep emitting a keepalive frame so idle timeouts do not fire during long
                        // thinking, while omitting unsigned reasoning text that Anthropic SDK rejects
                        // on subsequent turns (exact blocks are replayed by NanoAnthropicExchange).
                        if (stripReasoning) {
                            emit(StreamFrame.ReasoningDelta(index = frame.index))
                        } else {
                            emit(frame)
                        }
                    }

                    is StreamFrame.ReasoningComplete -> {
                        if (!stripReasoning) emit(frame)
                    }

                    is StreamFrame.ToolCallComplete -> {
                        sawToolCalls = true
                        emit(
                            if (frame.content.isEmpty()) {
                                frame.copy(content = "{}")
                            } else {
                                frame
                            }
                        )
                    }

                    is StreamFrame.TextComplete -> Unit
                    is StreamFrame.End -> {
                        val expected = if (sawToolCalls) toolReason else textReason
                        if (frame.finishReason in TRUNCATED_FINISH_REASONS) {
                            endReason = frame.finishReason
                        } else if (frame.finishReason == expected) {
                            endReason = if (sawToolCalls) "tool_calls" else "stop"
                        } else {
                            unexpectedEnd = true
                        }
                        endMeta = frame.metaInfo
                        endSeen = true
                    }

                    else -> emit(frame)
                }
            }
        } catch (incomplete: IncompleteStreamException) {
            onStreamComplete()
            throw incomplete
        }
        onStreamComplete()
    } finally {
        onStreamCleanup()
    }
    if (unexpectedEnd) throw AssistantException(AssistantError.INVALID_OUTPUT)
    if (!endSeen) throw AssistantException(AssistantError.STREAM_INTERRUPTED)
    if (endReason == "stop" && text.isNotEmpty()) {
        emit(StreamFrame.TextComplete(text.toString()))
    }
    emit(StreamFrame.End(endReason, endMeta ?: ResponseMetaInfo.Empty))
}

internal data class StreamedAssistantTurn(
    val message: Message.Assistant,
    val emittedText: String,
)

/**
 * Streams an LLM turn over SSE, emitting plain-text replies or JSON `text` fields incrementally
 * while keeping tool calls, reasoning, and JSON card structures private until validated.
 */
internal suspend fun streamAssistantTurn(
    executor: BudgetedExecutor,
    prompt: Prompt,
    model: LLModel,
    tools: List<ToolDescriptor>,
    timeouts: AssistantTimeouts,
    allowRepairOnTruncation: Boolean = false,
    event: suspend (AssistantRunEvent) -> Unit,
): StreamedAssistantTurn {
    val rawText = StringBuilder()
    val segmentText = StringBuilder()
    var segmentHasDelta = false
    val orderedParts = mutableListOf<MessagePart.ResponsePart>()
    val pendingReasoning = StringBuilder()
    var pendingReasoningId: String? = null
    var sawToolCalls = false
    var finishReason: String? = null
    var metaInfo = ResponseMetaInfo.Empty
    var ended = false
    val parser = StreamingReplyParser { chunk ->
        event(AssistantRunEvent.ReplyDelta(chunk))
    }

    fun flushSegmentText() {
        if (segmentText.isNotEmpty()) {
            orderedParts += MessagePart.Text(segmentText.toString())
            segmentText.clear()
        }
        segmentHasDelta = false
    }

    fun flushPendingReasoning() {
        if (pendingReasoning.isNotEmpty()) {
            orderedParts += MessagePart.Reasoning(
                id = pendingReasoningId,
                content = listOf(pendingReasoning.toString()),
            )
            pendingReasoning.clear()
            pendingReasoningId = null
        }
    }

    suspend fun clearEmittedIfNeeded() {
        if (parser.emittedText.isNotEmpty()) {
            parser.reset()
            event(AssistantRunEvent.ReplyReset)
        }
    }

    val finished = withTimeoutOrNull(timeouts.requestMillis.milliseconds) {
        try {
            executor.executeStreaming(prompt = prompt, model = model, tools = tools)
                .collectWithIdleTimeout(
                    idleMillis = timeouts.idleMillis,
                    onIdleTimeout = {
                        throw AssistantException(
                            if (parser.emittedText.isNotEmpty()) {
                                AssistantError.STREAM_INTERRUPTED
                            } else {
                                AssistantError.TIMEOUT
                            }
                        )
                    },
                ) { frame ->
                    if (ended) throw AssistantException(AssistantError.STREAM_INTERRUPTED)
                    when (frame) {
                        is StreamFrame.TextDelta -> {
                            if (frame.text.isNotEmpty()) {
                                flushPendingReasoning()
                                rawText.append(frame.text)
                                segmentText.append(frame.text)
                                segmentHasDelta = true
                                if (rawText.length > AssistantLimits.PROMPT_BYTES) {
                                    throw AssistantException(AssistantError.STREAM_INTERRUPTED)
                                }
                                if (!sawToolCalls) {
                                    parser.feed(frame.text)
                                }
                            }
                        }

                        is StreamFrame.TextComplete -> {
                            // Responses commentary-phase text arrives as TextComplete without
                            // TextDelta so it stays in the model replay without flickering in UI.
                            if (!segmentHasDelta && frame.text.isNotEmpty()) {
                                flushPendingReasoning()
                                rawText.append(frame.text)
                                segmentText.append(frame.text)
                                flushSegmentText()
                            }
                        }

                        is StreamFrame.ReasoningDelta -> {
                            flushSegmentText()
                            frame.id?.let { pendingReasoningId = it }
                            frame.text?.let { pendingReasoning.append(it) }
                        }

                        is StreamFrame.ReasoningComplete -> {
                            flushSegmentText()
                            pendingReasoning.clear()
                            pendingReasoningId = null
                            orderedParts += MessagePart.Reasoning(
                                id = frame.id,
                                content = frame.content,
                                summary = frame.summary,
                                encrypted = frame.encrypted,
                            )
                        }

                        is StreamFrame.ToolCallDelta -> {
                            if (!sawToolCalls) {
                                sawToolCalls = true
                                clearEmittedIfNeeded()
                            }
                        }

                        is StreamFrame.ToolCallComplete -> {
                            flushPendingReasoning()
                            flushSegmentText()
                            if (!sawToolCalls) {
                                sawToolCalls = true
                                clearEmittedIfNeeded()
                            }
                            orderedParts += MessagePart.Tool.Call(
                                id = frame.id,
                                tool = frame.name,
                                args = frame.content,
                            )
                        }

                        is StreamFrame.End -> {
                            finishReason = frame.finishReason
                            metaInfo = frame.metaInfo
                            ended = true
                        }
                    }
                }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (parser.emittedText.isNotEmpty()) {
                throw AssistantException(AssistantError.STREAM_INTERRUPTED)
            }
            throw failure
        }
        true
    }
    if (finished != true) {
        throw AssistantException(
            if (parser.emittedText.isNotEmpty()) {
                AssistantError.STREAM_INTERRUPTED
            } else {
                AssistantError.TIMEOUT
            }
        )
    }
    if (!ended) {
        throw AssistantException(
            if (parser.emittedText.isNotEmpty()) {
                AssistantError.STREAM_INTERRUPTED
            } else {
                AssistantError.INVALID_OUTPUT
            }
        )
    }
    if (finishReason in TRUNCATED_FINISH_REASONS) {
        if (allowRepairOnTruncation) {
            clearEmittedIfNeeded()
            throw AssistantException(AssistantError.INVALID_OUTPUT)
        }
        throw AssistantException(
            if (parser.emittedText.isNotEmpty()) {
                AssistantError.STREAM_INTERRUPTED
            } else {
                AssistantError.INVALID_OUTPUT
            }
        )
    }
    flushPendingReasoning()
    flushSegmentText()
    val resolvedFinish = finishReason ?: if (sawToolCalls) "tool_calls" else "stop"
    return StreamedAssistantTurn(
        message = Message.Assistant(
            parts = orderedParts,
            metaInfo = metaInfo,
            finishReason = resolvedFinish,
        ),
        emittedText = if (sawToolCalls) "" else parser.emittedText,
    )
}

/**
 * Incrementally extracts user-visible text from either plain-text replies or top-level `"text"`
 * fields inside `AssistantOutput` JSON objects without leaking raw JSON syntax.
 */
internal class StreamingReplyParser(
    private val maxChars: Int = AssistantLimits.REPLY_CHARS,
    private val onDelta: suspend (String) -> Unit,
) {
    private enum class Mode {
        UNDECIDED,
        PLAIN_TEXT,
        JSON_SCAN,
        JSON_KEY,
        JSON_TEXT_VALUE,
        JSON_SKIP_STRING,
        DONE,
    }

    private var mode = Mode.UNDECIDED
    private val leadingWhitespace = StringBuilder()
    private val emitted = StringBuilder()
    private var depth = 0
    private var expectingTopKey = false
    private var lastTopKey: String? = null
    private var awaitingTextValue = false
    private val keyBuffer = StringBuilder()
    private var escaping = false
    private var unicodeDigits: StringBuilder? = null
    private var pendingHighSurrogate: Char? = null

    val emittedText: String get() = emitted.toString()

    fun reset() {
        mode = Mode.DONE
        emitted.clear()
        leadingWhitespace.clear()
        pendingHighSurrogate = null
        unicodeDigits = null
        escaping = false
    }

    suspend fun feed(chunk: String) {
        if (chunk.isEmpty() || mode == Mode.DONE) return
        val out = StringBuilder()
        var overflow = false
        for (index in chunk.indices) {
            val ch = chunk[index]
            when (mode) {
                Mode.UNDECIDED -> {
                    if (ch.isWhitespace()) {
                        leadingWhitespace.append(ch)
                    } else if (ch == '{') {
                        leadingWhitespace.clear()
                        mode = Mode.JSON_SCAN
                        depth = 1
                        expectingTopKey = true
                    } else {
                        mode = Mode.PLAIN_TEXT
                        val combined = leadingWhitespace.toString() + ch
                        leadingWhitespace.clear()
                        if (!appendVisible(out, combined)) {
                            overflow = true
                            break
                        }
                    }
                }

                Mode.PLAIN_TEXT -> {
                    if (!appendVisibleChar(out, ch)) {
                        overflow = true
                        break
                    }
                }

                Mode.JSON_SCAN -> {
                    if (ch.isWhitespace()) continue
                    when (ch) {
                        '"' -> {
                            escaping = false
                            unicodeDigits = null
                            when (depth) {
                                1 if expectingTopKey -> {
                                    keyBuffer.clear()
                                    mode = Mode.JSON_KEY
                                }
                                1 if awaitingTextValue -> {
                                    awaitingTextValue = false
                                    mode = Mode.JSON_TEXT_VALUE
                                }
                                else -> {
                                    awaitingTextValue = false
                                    mode = Mode.JSON_SKIP_STRING
                                }
                            }
                        }

                        ':' -> if (depth == 1) {
                            expectingTopKey = false
                            awaitingTextValue = lastTopKey == "text"
                        }

                        ',' -> if (depth == 1) {
                            expectingTopKey = true
                            lastTopKey = null
                            awaitingTextValue = false
                        }

                        '{', '[' -> {
                            depth++
                            awaitingTextValue = false
                        }

                        '}', ']' -> {
                            depth--
                            awaitingTextValue = false
                            if (depth <= 0) mode = Mode.DONE
                        }

                        else -> awaitingTextValue = false
                    }
                }

                Mode.JSON_KEY -> {
                    val decoded = decodeJsonStringChar(ch)
                    if (decoded == END_OF_STRING) {
                        lastTopKey = keyBuffer.toString()
                        keyBuffer.clear()
                        expectingTopKey = false
                        mode = Mode.JSON_SCAN
                    } else if (decoded == INVALID_ESCAPE) {
                        mode = Mode.DONE
                    } else if (decoded >= 0) {
                        keyBuffer.append(decoded.toChar())
                    }
                }

                Mode.JSON_TEXT_VALUE -> {
                    val decoded = decodeJsonStringChar(ch)
                    if (decoded == END_OF_STRING) {
                        pendingHighSurrogate?.let { orphan ->
                            pendingHighSurrogate = null
                            if (!appendVisibleChar(out, orphan)) {
                                overflow = true
                                break
                            }
                        }
                        mode = Mode.JSON_SCAN
                    } else if (decoded == INVALID_ESCAPE) {
                        pendingHighSurrogate = null
                        mode = Mode.DONE
                    } else if (decoded >= 0) {
                        val c = decoded.toChar()
                        val high = pendingHighSurrogate
                        if (high != null) {
                            pendingHighSurrogate = null
                            if (c.isLowSurrogate()) {
                                if (!appendVisible(out, "$high$c")) {
                                    overflow = true
                                    break
                                }
                            } else {
                                if (!appendVisibleChar(out, high)) {
                                    overflow = true
                                    break
                                }
                                if (c.isHighSurrogate()) {
                                    pendingHighSurrogate = c
                                } else if (!appendVisibleChar(out, c)) {
                                    overflow = true
                                    break
                                }
                            }
                        } else if (c.isHighSurrogate()) {
                            pendingHighSurrogate = c
                        } else if (!appendVisibleChar(out, c)) {
                            overflow = true
                            break
                        }
                    }
                }

                Mode.JSON_SKIP_STRING -> {
                    if (escaping) {
                        escaping = false
                    } else if (ch == '\\') {
                        escaping = true
                    } else if (ch == '"') {
                        mode = Mode.JSON_SCAN
                    }
                }

                Mode.DONE -> break
            }
        }
        if (out.isNotEmpty()) {
            onDelta(out.toString())
        }
        if (overflow) {
            throw AssistantException(AssistantError.STREAM_INTERRUPTED)
        }
    }

    private fun appendVisible(out: StringBuilder, value: String): Boolean {
        val remaining = maxChars - emitted.length
        if (value.length <= remaining) {
            emitted.append(value)
            out.append(value)
            return true
        }
        if (remaining > 0) {
            val part = value.take(remaining)
            emitted.append(part)
            out.append(part)
        }
        return false
    }

    private fun appendVisibleChar(out: StringBuilder, ch: Char): Boolean {
        if (emitted.length >= maxChars) return false
        emitted.append(ch)
        out.append(ch)
        return true
    }

    private fun decodeJsonStringChar(ch: Char): Int {
        val hex = unicodeDigits
        if (hex != null) {
            if (!ch.isHexDigit()) {
                unicodeDigits = null
                return INVALID_ESCAPE
            }
            hex.append(ch)
            if (hex.length < 4) return NEED_MORE
            val code = hex.toString().toInt(16)
            unicodeDigits = null
            return code
        }
        if (escaping) {
            escaping = false
            return when (ch) {
                '"', '\\', '/' -> ch.code
                'b' -> '\b'.code
                'f' -> '\u000C'.code
                'n' -> '\n'.code
                'r' -> '\r'.code
                't' -> '\t'.code
                'u' -> {
                    unicodeDigits = StringBuilder(4)
                    NEED_MORE
                }

                else -> INVALID_ESCAPE
            }
        }
        return when (ch) {
            '\\' -> {
                escaping = true
                NEED_MORE
            }

            '"' -> END_OF_STRING
            else -> ch.code
        }
    }

    private fun Char.isHexDigit(): Boolean =
        this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    private companion object {
        const val NEED_MORE = -1
        const val END_OF_STRING = -2
        const val INVALID_ESCAPE = -3
    }
}
