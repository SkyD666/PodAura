package com.skyd.podaura.nano.runtime.client

import ai.koog.agents.core.tools.ToolDescriptor
import ai.koog.prompt.Prompt
import ai.koog.prompt.executor.clients.ConnectionTimeoutConfig
import ai.koog.prompt.executor.clients.openai.OpenAIClientSettings
import ai.koog.prompt.executor.clients.openai.OpenAILLMClient
import ai.koog.prompt.executor.clients.openai.base.models.OpenAIContentPart
import ai.koog.prompt.executor.clients.openai.base.models.OpenAIMessage
import ai.koog.prompt.executor.clients.openai.models.OpenAIChatCompletionResponse
import ai.koog.prompt.executor.clients.openai.models.OpenAIChatCompletionStreamResponse
import ai.koog.prompt.llm.LLMCapability
import ai.koog.prompt.llm.LLMProvider
import ai.koog.prompt.llm.LLModel
import ai.koog.prompt.message.Message
import ai.koog.prompt.message.MessagePart
import ai.koog.prompt.message.ResponseMetaInfo
import ai.koog.prompt.streaming.StreamFrame
import ai.koog.prompt.streaming.buildStreamFrameFlow
import com.skyd.podaura.nano.core.AssistantConnection
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantFailure
import com.skyd.podaura.nano.runtime.NanoHttpFactory
import com.skyd.podaura.nano.runtime.NanoStreamGuard
import com.skyd.podaura.nano.runtime.NanoWireProtocol
import com.skyd.podaura.nano.runtime.isPresent
import com.skyd.podaura.nano.runtime.nanoJson
import com.skyd.podaura.nano.runtime.verifyChatStream
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import ai.koog.prompt.executor.clients.openai.base.models.Content as OpenAIContent

internal fun nanoModel(modelId: String, responses: Boolean = false) = LLModel(
    provider = LLMProvider.OpenAI,
    id = modelId,
    capabilities = listOf(LLMCapability.Completion, LLMCapability.Tools) + if (responses) {
        listOf(LLMCapability.OpenAIEndpoint.Responses, LLMCapability.Thinking)
    } else {
        listOf(LLMCapability.OpenAIEndpoint.Completions)
    },
)

internal fun nanoOpenAiClient(
    connection: AssistantConnection,
    httpFactory: NanoHttpFactory,
    responses: NanoResponses?,
    timeoutConfig: ConnectionTimeoutConfig,
): OpenAILLMClient = object : OpenAILLMClient(
    apiKey = connection.apiKey,
    settings = OpenAIClientSettings(
        baseUrl = connection.baseUrl,
        chatCompletionsPath = "chat/completions",
        responsesAPIPath = "responses",
        timeoutConfig = timeoutConfig,
    ),
    httpClientFactory = httpFactory,
) {
    override fun executeStreaming(
        prompt: Prompt,
        model: LLModel,
        tools: List<ToolDescriptor>
    ): Flow<StreamFrame> {
        val frames = super.executeStreaming(prompt = prompt, model = model, tools = tools)
        return if (responses != null) {
            frames.normalizeResponsesFrames(
                responses = responses,
                onStreamComplete = httpFactory::finishStream,
                onStreamCleanup = httpFactory::clearStream,
            )
        } else {
            frames.verifyChatStream(
                onStreamComplete = httpFactory::finishStream,
                onStreamCleanup = httpFactory::clearStream,
            )
        }
    }

    // Preserve verbatim reasoning_content for preserved-thinking replay (e.g. Hunyuan/TokenHub):
    // ignore empty content strings that split PendingReasoning, keep whitespace-only reasoning
    // chunks, and ignore blank finish_reason values from intermediate/trailing chunks.
    override fun processStreamingResponse(
        response: Flow<OpenAIChatCompletionStreamResponse>,
    ): Flow<StreamFrame> = buildStreamFrameFlow {
        var finishReason: String? = null
        var metaInfo: ResponseMetaInfo? = null

        response.collect { chunk ->
            chunk.choices.firstOrNull()?.let { choice ->
                choice.delta.reasoningContent
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { emitReasoningDelta(text = it, index = choice.index) }

                choice.delta.content
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { emitTextDelta(text = it, index = choice.index) }

                choice.delta.toolCalls?.forEach { openAIToolCall ->
                    emitToolCallDelta(
                        id = openAIToolCall.id,
                        name = openAIToolCall.function?.name,
                        args = openAIToolCall.function?.arguments?.takeIf { it.isNotEmpty() },
                        index = openAIToolCall.index,
                    )
                }

                choice.finishReason
                    ?.takeIf { it.isNotBlank() }
                    ?.let { finishReason = it }
            }

            chunk.usage?.let { metaInfo = createMetaInfo(it) }
        }

        emitEnd(finishReason = finishReason, metaInfo = metaInfo)
    }

    // Koog 1.3 eagerly parses function arguments while converting provider responses.
    // Retain the raw string so malformed calls reach our budget gate before decoding.
    override fun processProviderChatResponse(response: OpenAIChatCompletionResponse): List<Message.Assistant> {
        if (response.choices.isEmpty()) throw AssistantException(AssistantError.INVALID_OUTPUT)
        return response.choices.map { choice ->
            val message = choice.message as? OpenAIMessage.Assistant
                ?: throw AssistantException(AssistantError.INVALID_OUTPUT)
            val parts = buildList {
                when (val content = message.content) {
                    is OpenAIContent.Text -> add(MessagePart.Text(content.value))
                    is OpenAIContent.Parts -> content.value.forEach {
                        if (it is OpenAIContentPart.Text) add(MessagePart.Text(it.text))
                    }

                    null -> Unit
                }
                message.reasoningContent?.takeIf { it.isNotEmpty() }?.let {
                    add(MessagePart.Reasoning(content = listOf(it)))
                }
                message.toolCalls.orEmpty().forEach {
                    add(
                        MessagePart.Tool.Call(
                            id = it.id,
                            tool = it.function.name,
                            args = it.function.arguments
                        )
                    )
                }
            }
            Message.Assistant(
                parts = parts,
                metaInfo = createMetaInfo(response.usage),
                finishReason = choice.finishReason
            )
        }
    }
}

/** OpenAI Chat Completions wire adapter: strips Koog's empty `"tools":[]` and verifies `[DONE]`. */
internal class NanoOpenAiChatWire : NanoWireProtocol {
    override val interceptsNonStreamingResponse: Boolean = false

    // Koog 1.3 serializes empty tools as `"tools":[]` in OpenAI Chat executeStreaming, which
    // some strict OpenAI-compatible gateways reject with HTTP 400.
    override fun request(raw: String): String {
        val parsed = runCatching { nanoJson.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: return raw
        val tools = parsed["tools"] as? JsonArray ?: return raw
        if (tools.isNotEmpty()) return raw
        return JsonObject(parsed - "tools").toString()
    }

    override fun openStream(): NanoStreamGuard = object : NanoStreamGuard {
        private var done = false
        private var deferredFailure: AssistantFailure? = null

        override fun accept(raw: String): String? {
            if (done) {
                if (deferredFailure == null) deferredFailure = AssistantError.STREAM_INTERRUPTED
                return null
            }
            if (raw.trim() == "[DONE]") {
                done = true
                return null
            }
            if ("\"usage\"" !in raw) return raw
            val parsed = runCatching { nanoJson.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                ?: return raw
            if ("error" !in parsed && "usage" in parsed && !parsed["choices"].isPresent()) {
                return JsonObject(parsed + ("choices" to JsonArray(emptyList()))).toString()
            }
            return raw
        }

        override fun finish() {
            deferredFailure?.let { throw AssistantException(it) }
            if (!done) throw AssistantException(AssistantError.STREAM_INTERRUPTED)
        }
    }
}
