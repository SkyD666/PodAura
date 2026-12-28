package com.skyd.podaura.nano.runtime.client

import ai.koog.agents.core.tools.ToolDescriptor
import ai.koog.prompt.Prompt
import ai.koog.prompt.executor.clients.ConnectionTimeoutConfig
import ai.koog.prompt.executor.clients.google.GoogleClientSettings
import ai.koog.prompt.executor.clients.google.GoogleLLMClient
import ai.koog.prompt.llm.LLModel
import ai.koog.prompt.message.Message
import ai.koog.prompt.message.MessagePart
import com.skyd.podaura.nano.core.AssistantConnection
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantFailure
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.runtime.NanoHttpFactory
import com.skyd.podaura.nano.runtime.NanoStreamGuard
import com.skyd.podaura.nano.runtime.NanoWireProtocol
import com.skyd.podaura.nano.runtime.boolField
import com.skyd.podaura.nano.runtime.isPresent
import com.skyd.podaura.nano.runtime.nanoJson
import com.skyd.podaura.nano.runtime.normalizeNativeFrames
import com.skyd.podaura.nano.runtime.stringField
import io.ktor.http.encodeURLPathPart
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun nanoGeminiClient(
    connection: AssistantConnection,
    httpFactory: NanoHttpFactory,
    exchange: NanoGeminiExchange,
    timeoutConfig: ConnectionTimeoutConfig,
): GoogleLLMClient {
    return object : GoogleLLMClient(
        apiKey = connection.apiKey,
        settings = GoogleClientSettings(
            baseUrl = connection.baseUrl,
            defaultPath = "models",
            timeoutConfig = timeoutConfig,
        ),
        httpClientFactory = httpFactory,
    ) {
        override suspend fun execute(
            prompt: Prompt,
            model: LLModel,
            tools: List<ToolDescriptor>
        ): Message.Assistant = exchange.assistant(
            super.execute(
                prompt = prompt,
                model = model.copy(id = model.id.encodeURLPathPart()),
                tools = tools
            )
        )

        override fun executeStreaming(prompt: Prompt, model: LLModel, tools: List<ToolDescriptor>) =
            super.executeStreaming(
                prompt = prompt,
                model = model.copy(id = model.id.encodeURLPathPart()),
                tools = tools
            ).normalizeNativeFrames(
                textReason = "STOP",
                toolReason = "STOP",
                onStreamComplete = httpFactory::finishStream,
                onStreamCleanup = httpFactory::clearStream,
            )
    }
}

/** The SDK regenerates function IDs and drops some part signatures; retain exact model content. */
internal class NanoGeminiExchange : NanoWireProtocol {
    private var pending: JsonObject? = null
    private val exchanges = mutableMapOf<String, JsonObject>()
    private var bytes = 0
    private val originalIds = mutableMapOf<String, String?>()
    private var syntheticIdCounter = 0

    override fun openStream(): NanoStreamGuard = GeminiStreamGuard(this)

    fun nextSyntheticCallId(): String = "gemini-stream-call-${++syntheticIdCounter}"

    override fun response(raw: String): String {
        val response = nanoJson.parseToJsonElement(raw) as? JsonObject ?: invalid()
        val candidate = extractValidGeminiCandidate(response) ?: invalid()
        if (candidate.stringField("finishReason") != "STOP") invalid()
        val content = candidate["content"] as? JsonObject ?: invalid()
        if (pending != null) invalid()
        pending = content
        return raw
    }

    fun recordStreamExchange(
        content: JsonObject,
        ids: List<Pair<String, String?>>,
        rawBytes: Int,
        failure: AssistantFailure,
    ) {
        if (ids.isEmpty()) return
        fun fail(): Nothing = throw AssistantException(failure)
        val effectiveIds = ids.map { it.first }
        if (effectiveIds.any { it.isBlank() } ||
            effectiveIds.distinct().size != effectiveIds.size ||
            effectiveIds.any { it in originalIds }
        ) {
            fail()
        }
        bytes += rawBytes
        if (bytes > AssistantLimits.PROMPT_BYTES || exchanges.size >= AssistantLimits.MODEL_CALLS) {
            throw AssistantException(AssistantError.BUDGET_EXHAUSTED)
        }
        ids.forEach { (effective, original) -> originalIds[effective] = original }
        exchanges[effectiveIds.first()] = content
    }

    fun assistant(response: Message.Assistant): Message.Assistant {
        val content = pending ?: invalid()
        pending = null
        val exact = content["parts"] as? JsonArray ?: invalid()
        val calls = exact.mapNotNull { (it as? JsonObject)?.get("functionCall") as? JsonObject }
        val projected = response.parts.filterIsInstance<MessagePart.Tool.Call>()
        if (calls.size != projected.size) invalid()
        val ids = calls.mapIndexed { index, call ->
            call.stringField("id")?.takeIf { it.isNotBlank() } ?: projected[index].id ?: invalid()
        }
        if (ids.any { it.isBlank() } || ids.distinct().size != ids.size) invalid()
        if (ids.isNotEmpty()) {
            bytes += content.toString().encodeToByteArray().size
            if (bytes > AssistantLimits.PROMPT_BYTES || exchanges.size >= AssistantLimits.MODEL_CALLS) {
                throw AssistantException(AssistantError.BUDGET_EXHAUSTED)
            }
            if (ids.any { it in originalIds }) invalid()
            ids.forEachIndexed { index, id ->
                originalIds[id] = calls[index].stringField("id")?.takeIf { it.isNotBlank() }
            }
            exchanges[ids.first()] = content
        }
        var index = 0
        return response.copy(
            parts = response.parts.map { part ->
                if (part is MessagePart.Tool.Call) {
                    MessagePart.Tool.Call(id = ids[index++], tool = part.tool, args = part.args)
                } else {
                    part
                }
            },
            finishReason = if (calls.isEmpty()) "stop" else "tool_calls",
        )
    }

    override fun request(raw: String): String {
        val request = nanoJson.parseToJsonElement(raw) as? JsonObject ?: invalid()
        val contents = request["contents"] as? JsonArray ?: invalid()
        val restored = contents.map { value ->
            val content = value as? JsonObject ?: invalid()
            val parts = content["parts"] as? JsonArray ?: invalid()
            if (content.stringField("role") != "model") {
                return@map JsonObject(content + ("parts" to JsonArray(parts.map partMap@{ partElement ->
                    val part = partElement as? JsonObject ?: invalid()
                    val result = part["functionResponse"] as? JsonObject ?: return@partMap part
                    val id = result.stringField("id") ?: invalid()
                    if (id !in originalIds) invalid()
                    if (originalIds[id] == null) {
                        JsonObject(part + ("functionResponse" to JsonObject(result - "id")))
                    } else {
                        part
                    }
                })))
            }
            val calls = parts.mapNotNull { (it as? JsonObject)?.get("functionCall") as? JsonObject }
            if (calls.isEmpty()) return@map content
            val id = calls.first().stringField("id") ?: invalid()
            val exact = exchanges[id] ?: invalid()
            val originalCalls = (exact["parts"] as JsonArray).mapNotNull {
                (it as? JsonObject)?.get("functionCall") as? JsonObject
            }
            if (calls.size != originalCalls.size || calls.indices.any {
                    calls[it]["name"] != originalCalls[it]["name"] ||
                            calls[it]["args"] != originalCalls[it]["args"] ||
                            originalIds[calls[it].stringField("id")] !=
                            originalCalls[it].stringField("id")?.takeIf { orig -> orig.isNotBlank() }
                }
            ) {
                invalid()
            }
            exact
        }
        return JsonObject(request + ("contents" to JsonArray(restored))).toString()
    }

    private fun invalid(): Nothing = throw AssistantException(AssistantError.INVALID_OUTPUT)
}

private class GeminiStreamGuard(private val exchange: NanoGeminiExchange) : NanoStreamGuard {
    private var finished = false
    private val rawParts = mutableListOf<JsonObject>()
    private val callIds = mutableListOf<Pair<String, String?>>()
    private var contentBytes = 0
    private var deferredFailure: AssistantFailure? = null

    private fun fail(error: AssistantFailure = AssistantError.STREAM_INTERRUPTED): String? {
        if (deferredFailure == null) deferredFailure = error
        return null
    }

    override fun accept(raw: String): String? {
        if (deferredFailure != null) return null
        if (finished) return fail()
        val response = runCatching { nanoJson.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: return fail()
        val candidate = extractValidGeminiCandidate(response) ?: return fail(AssistantError.INVALID_OUTPUT)
        val finishReason = candidate.stringField("finishReason")
        if (finishReason != null && finishReason !in setOf("STOP", "MAX_TOKENS")) {
            return fail(AssistantError.INVALID_OUTPUT)
        }
        val content = candidate["content"] as? JsonObject
        val parts = content?.get("parts") as? JsonArray
        val forwardedParts = if (parts != null) {
            collectAndNormalizeParts(parts = parts, includeCalls = finishReason != "MAX_TOKENS") ?: return null
        } else {
            null
        }
        if (finishReason == "STOP") {
            finished = true
            if (!recordToolExchangeIfNeeded()) return null
        } else if (finishReason == "MAX_TOKENS") {
            finished = true
        }
        if (content == null || forwardedParts == null) return raw
        val updatedCandidate = JsonObject(
            candidate + ("content" to JsonObject(content + ("parts" to JsonArray(forwardedParts))))
        )
        return JsonObject(response + ("candidates" to JsonArray(listOf(updatedCandidate)))).toString()
    }

    override fun finish() {
        deferredFailure?.let { throw AssistantException(it) }
        if (!finished) throw AssistantException(AssistantError.STREAM_INTERRUPTED)
    }

    // Retain rawParts verbatim for replay while normalizing forwarded parts for Koog 1.3:
    // StreamFrameFlowBuilder requires stable index=0 across multi-chunk text/thought streams
    // and stable id across multi-chunk thoughts.
    private fun collectAndNormalizeParts(parts: JsonArray, includeCalls: Boolean): List<JsonObject>? {
        val thoughtText = StringBuilder()
        val visibleText = StringBuilder()
        val normalizedCalls = mutableListOf<JsonObject>()
        parts.forEach { element ->
            val part = element as? JsonObject ?: return fail().let { null }
            val call = part["functionCall"] as? JsonObject
            val textValue = part.stringField("text")
            if (call == null && textValue == null) return fail().let { null }
            contentBytes += part.toString().encodeToByteArray().size
            if (contentBytes > MAX_STREAM_CONTENT_BYTES) return fail().let { null }
            rawParts += part
            if (call != null) {
                val originalId = call.stringField("id")?.takeIf { it.isNotBlank() }
                val effectiveId = originalId ?: exchange.nextSyntheticCallId()
                callIds += effectiveId to originalId
                normalizedCalls += if (originalId == null) {
                    JsonObject(part + ("functionCall" to JsonObject(call + ("id" to JsonPrimitive(effectiveId)))))
                } else {
                    part
                }
            } else if (textValue != null) {
                if (part.boolField("thought") == true) {
                    thoughtText.append(textValue)
                } else {
                    visibleText.append(textValue)
                }
            }
        }
        return buildList {
            if (visibleText.isNotEmpty()) {
                add(buildJsonObject { put("text", visibleText.toString()) })
            }
            if (includeCalls) addAll(normalizedCalls)
            if (isEmpty() && thoughtText.isNotEmpty()) {
                add(buildJsonObject {
                    put("text", thoughtText.toString())
                    put("thought", true)
                })
            }
        }
    }

    private fun recordToolExchangeIfNeeded(): Boolean {
        if (callIds.isEmpty()) return true
        val fullContent = buildJsonObject {
            put("role", "model")
            put("parts", JsonArray(rawParts))
        }
        return try {
            exchange.recordStreamExchange(
                content = fullContent,
                ids = callIds,
                rawBytes = fullContent.toString().encodeToByteArray().size,
                failure = AssistantError.STREAM_INTERRUPTED,
            )
            true
        } catch (failure: AssistantException) {
            deferredFailure = failure.error
            false
        }
    }

    private companion object {
        const val MAX_STREAM_CONTENT_BYTES = AssistantLimits.PROMPT_BYTES * 4
    }
}

private fun extractValidGeminiCandidate(response: JsonObject): JsonObject? {
    if (response["error"].isPresent()) return null
    val feedback = response["promptFeedback"] as? JsonObject
    if (feedback?.get("blockReason").isPresent()) return null
    val candidates = response["candidates"] as? JsonArray ?: return null
    val candidate = candidates.singleOrNull() as? JsonObject ?: return null
    val safetyRatings = candidate["safetyRatings"] as? JsonArray
    if (safetyRatings?.any { (it as? JsonObject)?.get("blocked") == JsonPrimitive(true) } == true) {
        return null
    }
    return candidate
}
