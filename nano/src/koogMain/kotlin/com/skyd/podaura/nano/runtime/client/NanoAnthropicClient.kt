package com.skyd.podaura.nano.runtime.client

import ai.koog.agents.core.tools.ToolDescriptor
import ai.koog.prompt.Prompt
import ai.koog.prompt.executor.clients.ConnectionTimeoutConfig
import ai.koog.prompt.executor.clients.anthropic.AnthropicClientSettings
import ai.koog.prompt.executor.clients.anthropic.AnthropicLLMClient
import ai.koog.prompt.llm.LLModel
import ai.koog.prompt.message.Message
import com.skyd.podaura.nano.core.AssistantConnection
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantFailure
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.runtime.NanoHttpFactory
import com.skyd.podaura.nano.runtime.NanoStreamGuard
import com.skyd.podaura.nano.runtime.NanoWireProtocol
import com.skyd.podaura.nano.runtime.intField
import com.skyd.podaura.nano.runtime.isPresent
import com.skyd.podaura.nano.runtime.nanoJson
import com.skyd.podaura.nano.runtime.normalizeNativeFrames
import com.skyd.podaura.nano.runtime.stringField
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun nanoAnthropicClient(
    connection: AssistantConnection,
    httpFactory: NanoHttpFactory,
    model: LLModel,
    timeoutConfig: ConnectionTimeoutConfig,
): AnthropicLLMClient = object : AnthropicLLMClient(
    apiKey = connection.apiKey,
    settings = AnthropicClientSettings(
        modelVersionsMap = mapOf(model to connection.modelId),
        baseUrl = connection.baseUrl,
        messagesPath = "messages",
        timeoutConfig = timeoutConfig,
    ),
    httpClientFactory = httpFactory,
) {
    override suspend fun execute(
        prompt: Prompt,
        model: LLModel,
        tools: List<ToolDescriptor>
    ): Message.Assistant {
        val response = super.execute(prompt = prompt, model = model, tools = tools)
        return response.copy(finishReason = if (response.finishReason == "tool_use") "tool_calls" else "stop")
    }

    override fun executeStreaming(prompt: Prompt, model: LLModel, tools: List<ToolDescriptor>) =
        super.executeStreaming(prompt = prompt, model = model, tools = tools)
            .normalizeNativeFrames(
                textReason = "end_turn",
                toolReason = "tool_use",
                onStreamComplete = httpFactory::finishStream,
                onStreamCleanup = httpFactory::clearStream,
                stripReasoning = true,
            )
}

/** Exact content blocks are scoped to this transport, including blocks the SDK cannot represent. */
internal class NanoAnthropicExchange : NanoWireProtocol {
    private val exchanges = mutableMapOf<String, JsonArray>()
    private var bytes = 0

    override fun openStream(): NanoStreamGuard = AnthropicStreamGuard(this)

    override fun response(raw: String): String {
        val response = nanoJson.parseToJsonElement(raw) as? JsonObject ?: invalid()
        val reason = response.stringField("stop_reason")
        if (reason !in setOf("end_turn", "tool_use") || response["error"].isPresent()) invalid()
        val content = response["content"] as? JsonArray ?: invalid()
        val calls = content.filter { (it as? JsonObject)?.stringField("type") == "tool_use" }
        if ((reason == "tool_use") != calls.isNotEmpty()) invalid()
        content.forEach {
            val type = (it as? JsonObject)?.stringField("type")
            if (type !in setOf("text", "tool_use", "thinking", "redacted_thinking")) invalid()
        }
        if (calls.isNotEmpty()) {
            recordExchange(
                content = content,
                rawBytes = content.toString().encodeToByteArray().size,
                failure = AssistantError.INVALID_OUTPUT,
            )
        }
        // Koog 1.3 has no redacted_thinking DTO. Keep it in the exact exchange, outside SDK messages.
        return JsonObject(response + ("content" to JsonArray(content.filter {
            (it as JsonObject).stringField("type") != "redacted_thinking"
        }))).toString()
    }

    fun recordExchange(content: JsonArray, rawBytes: Int, failure: AssistantFailure) {
        val calls = content.filter { (it as? JsonObject)?.stringField("type") == "tool_use" }
        if (calls.isEmpty()) return
        bytes += rawBytes
        if (bytes > AssistantLimits.PROMPT_BYTES || exchanges.size >= AssistantLimits.MODEL_CALLS) {
            throw AssistantException(AssistantError.BUDGET_EXHAUSTED)
        }
        val id = (calls.first() as JsonObject).stringField("id")?.takeIf { it.isNotBlank() }
            ?: throw AssistantException(failure)
        if (id in exchanges) throw AssistantException(failure)
        exchanges[id] = content
    }

    override fun request(raw: String): String {
        val request = nanoJson.parseToJsonElement(raw) as? JsonObject ?: invalid()
        val messages = request["messages"] as? JsonArray ?: invalid()
        return JsonObject(request + ("messages" to JsonArray(messages.map { item ->
            val message = item as? JsonObject ?: invalid()
            if (message.stringField("role") != "assistant") return@map message
            val content = message["content"] as? JsonArray ?: return@map message
            val ids = content.mapNotNull { part ->
                val block = part as? JsonObject ?: invalid()
                if (block.stringField("type") == "tool_use") block.stringField("id") else null
            }
            val exact = ids.firstOrNull()?.let(exchanges::get) ?: return@map message
            val exactIds = exact.mapNotNull {
                val block = it as JsonObject
                if (block.stringField("type") == "tool_use") block.stringField("id") else null
            }
            if (ids != exactIds) invalid()
            JsonObject(message + ("content" to exact))
        }))).toString()
    }

    private fun invalid(): Nothing = throw AssistantException(AssistantError.INVALID_OUTPUT)
}

private class AnthropicStreamGuard(private val exchange: NanoAnthropicExchange) : NanoStreamGuard {
    private class Block(
        val index: Int,
        val type: String,
        val text: StringBuilder = StringBuilder(),
        val thinking: StringBuilder = StringBuilder(),
        val signature: StringBuilder = StringBuilder(),
        val redactedData: String? = null,
        val toolId: String? = null,
        val toolName: String? = null,
        val toolInputJson: StringBuilder = StringBuilder(),
    )

    private var started = false
    private var stopped = false
    private var stopReason: String? = null
    private var activeBlock: Block? = null
    private val completedBlocks = mutableListOf<JsonObject>()
    private var nextIndex = 0
    private var contentBytes = 0
    private var deferredFailure: AssistantFailure? = null

    private fun fail(error: AssistantFailure = AssistantError.STREAM_INTERRUPTED): String? {
        if (deferredFailure == null) deferredFailure = error
        return null
    }

    private fun accountContent(value: String): Boolean {
        contentBytes += value.encodeToByteArray().size
        return contentBytes <= MAX_STREAM_CONTENT_BYTES
    }

    override fun accept(raw: String): String? {
        if (deferredFailure != null) return null
        if (stopped) return fail()
        val event = runCatching { nanoJson.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: return fail()
        return when (event.stringField("type")) {
            "ping" -> null
            "error" -> fail(AssistantError.INVALID_OUTPUT)
            "message_start" -> if (started) fail() else raw.also { started = true }
            "content_block_start" -> onBlockStart(event = event, raw = raw)
            "content_block_delta" -> onBlockDelta(event = event, raw = raw)
            "content_block_stop" -> onBlockStop(event = event, raw = raw)
            "message_delta" -> onMessageDelta(event = event, raw = raw)
            "message_stop" -> onMessageStop(raw = raw)
            else -> fail()
        }
    }

    override fun finish() {
        deferredFailure?.let { throw AssistantException(it) }
        if (!stopped) throw AssistantException(AssistantError.STREAM_INTERRUPTED)
    }

    private fun onBlockStart(event: JsonObject, raw: String): String? {
        val blockIndex = event.intField("index") ?: return fail()
        if (!started || stopReason != null || activeBlock != null || blockIndex != nextIndex++) {
            return fail()
        }
        val block = event["content_block"] as? JsonObject ?: return fail()
        val type = block.stringField("type") ?: return fail()
        val created = when (type) {
            "text" -> {
                val initial = block.stringField("text").orEmpty()
                if (!accountContent(initial)) return fail()
                Block(index = blockIndex, type = type, text = StringBuilder(initial))
            }

            "thinking" -> {
                val initialThinking = block.stringField("thinking").orEmpty()
                val initialSignature = block.stringField("signature").orEmpty()
                if (!accountContent(initialThinking) || !accountContent(initialSignature)) return fail()
                Block(
                    index = blockIndex,
                    type = type,
                    thinking = StringBuilder(initialThinking),
                    signature = StringBuilder(initialSignature),
                )
            }

            "redacted_thinking" -> {
                val data = block.stringField("data") ?: return fail()
                if (!accountContent(data)) return fail()
                Block(index = blockIndex, type = type, redactedData = data)
            }

            "tool_use" -> {
                val id = block.stringField("id")?.takeIf { it.isNotBlank() } ?: return fail()
                val name = block.stringField("name")?.takeIf { it.isNotBlank() } ?: return fail()
                val initial = (block["input"] as? JsonObject)?.takeIf { it.isNotEmpty() }?.toString().orEmpty()
                if (!accountContent(initial)) return fail()
                Block(
                    index = blockIndex,
                    type = type,
                    toolId = id,
                    toolName = name,
                    toolInputJson = StringBuilder(initial),
                )
            }

            else -> return fail()
        }
        activeBlock = created
        // Redacted blocks have no visible content and Koog 1.3 has no DTO for them.
        if (type == "redacted_thinking") return null
        return normalizeBlockStartForSdk(event = event, block = block, type = type) ?: raw
    }

    // Koog 1.3 requires non-null strings on Text/Thinking and a JsonObject `input` on ToolUse.
    private fun normalizeBlockStartForSdk(
        event: JsonObject,
        block: JsonObject,
        type: String,
    ): String? = when {
        type == "text" && block.stringField("text") == null -> {
            val normalized = JsonObject(block + ("text" to JsonPrimitive("")))
            JsonObject(event + ("content_block" to normalized)).toString()
        }

        type == "thinking" && (block.stringField("signature") == null || block.stringField("thinking") == null) -> {
            val normalized = JsonObject(
                block + mapOf(
                    "signature" to JsonPrimitive(block.stringField("signature").orEmpty()),
                    "thinking" to JsonPrimitive(block.stringField("thinking").orEmpty()),
                )
            )
            JsonObject(event + ("content_block" to normalized)).toString()
        }

        type == "tool_use" && block["input"] !is JsonObject -> {
            val normalized = JsonObject(block + ("input" to JsonObject(emptyMap())))
            JsonObject(event + ("content_block" to normalized)).toString()
        }

        else -> null
    }

    private fun onBlockDelta(event: JsonObject, raw: String): String? {
        if (!started || stopReason != null) return fail()
        val blockIndex = event.intField("index") ?: return fail()
        val block = activeBlock?.takeIf { it.index == blockIndex } ?: return fail()
        val delta = event["delta"] as? JsonObject ?: return fail()
        val deltaType = delta.stringField("type")
        when (block.type) {
            "text" -> {
                if (deltaType != "text_delta") return fail()
                val part = delta.stringField("text") ?: return fail()
                if (!accountContent(part)) return fail()
                block.text.append(part)
            }

            "thinking" -> when (deltaType) {
                "thinking_delta" -> {
                    val part = delta.stringField("thinking") ?: return fail()
                    if (!accountContent(part)) return fail()
                    block.thinking.append(part)
                }

                "signature_delta" -> {
                    val part = delta.stringField("signature") ?: return fail()
                    if (!accountContent(part)) return fail()
                    block.signature.append(part)
                    return null
                }

                else -> return fail()
            }

            "tool_use" -> {
                if (deltaType != "input_json_delta") return fail()
                val part = delta.stringField("partial_json") ?: return fail()
                if (!accountContent(part)) return fail()
                block.toolInputJson.append(part)
            }

            else -> return fail()
        }
        return raw
    }

    private fun onBlockStop(event: JsonObject, raw: String): String? {
        val blockIndex = event.intField("index") ?: return fail()
        val block = activeBlock?.takeIf { it.index == blockIndex } ?: return fail()
        activeBlock = null
        completedBlocks += block.toJsonObject()
        if (block.type == "redacted_thinking") return null
        // Koog 1.3 only flushes pendingText/pendingReasoning/pendingToolCall on content_block_stop
        // when a matching delta.type is present; inject it so consecutive blocks do not collide.
        val flushType = when (block.type) {
            "text" -> "text_delta"
            "thinking" -> "thinking_delta"
            "tool_use" -> "input_json_delta"
            else -> return raw
        }
        return JsonObject(event + ("delta" to buildJsonObject { put("type", flushType) })).toString()
    }

    private fun onMessageDelta(event: JsonObject, raw: String): String? {
        val delta = event["delta"] as? JsonObject ?: return fail()
        if (!started || activeBlock != null) return fail()
        val reason = delta.stringField("stop_reason") ?: return null // Usage-only update.
        if (stopReason != null) return fail()
        val hasToolUse = completedBlocks.any { it.stringField("type") == "tool_use" }
        when (reason) {
            "end_turn", "tool_use" -> {
                if ((reason == "tool_use") != hasToolUse) return fail()
                stopReason = reason
            }

            "max_tokens" -> {
                stopReason = reason
            }

            else -> {
                stopReason = reason
                deferredFailure = AssistantError.INVALID_OUTPUT
            }
        }
        return raw
    }

    private fun onMessageStop(raw: String): String? {
        if (stopReason == null) return fail()
        stopped = true
        if (stopReason == "tool_use" && deferredFailure == null) {
            val blocks = JsonArray(completedBlocks)
            try {
                exchange.recordExchange(
                    content = blocks,
                    rawBytes = blocks.toString().encodeToByteArray().size,
                    failure = AssistantError.STREAM_INTERRUPTED,
                )
            } catch (failure: AssistantException) {
                deferredFailure = failure.error
            }
        }
        return raw
    }

    private fun Block.toJsonObject(): JsonObject = when (type) {
        "text" -> buildJsonObject {
            put("type", "text")
            put("text", text.toString())
        }

        "thinking" -> buildJsonObject {
            put("type", "thinking")
            put("thinking", thinking.toString())
            if (signature.isNotEmpty()) put("signature", signature.toString())
        }

        "redacted_thinking" -> buildJsonObject {
            put("type", "redacted_thinking")
            put("data", checkNotNull(redactedData))
        }

        else -> {
            val rawInput = toolInputJson.toString()
            val parsedInput = if (rawInput.isBlank()) {
                JsonObject(emptyMap())
            } else {
                runCatching { nanoJson.parseToJsonElement(rawInput) as? JsonObject }.getOrNull()
                    ?: JsonObject(emptyMap())
            }
            buildJsonObject {
                put("type", "tool_use")
                put("id", checkNotNull(toolId))
                put("name", checkNotNull(toolName))
                put("input", parsedInput)
            }
        }
    }

    private companion object {
        const val MAX_STREAM_CONTENT_BYTES = AssistantLimits.PROMPT_BYTES * 4
    }
}
