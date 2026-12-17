package com.skyd.podaura.nano.runtime

import ai.koog.agents.core.tools.ToolDescriptor
import ai.koog.http.client.KoogHttpClientException
import ai.koog.prompt.Prompt
import ai.koog.prompt.dsl.ModerationResult
import ai.koog.prompt.executor.model.PromptExecutor
import ai.koog.prompt.llm.LLModel
import ai.koog.prompt.message.Message
import ai.koog.prompt.streaming.StreamFrame
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantFailure
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.AssistantTimeouts
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Duration.Companion.milliseconds

internal val nanoJson = Json { encodeDefaults = true }

internal fun promptBytes(prompt: Prompt, tools: List<ToolDescriptor> = emptyList()): Int =
    nanoJson.encodeToString(prompt).encodeToByteArray().size +
            // ToolDescriptor is not @Serializable in Koog 1.3.0. The wire body has a second exact guard.
            nanoJson.encodeToString(tools.map { it.toString() }).encodeToByteArray().size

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
                    if (response.finishReason in
                        setOf("length", "content_filter", "max_tokens", "MAX_TOKENS")
                    ) {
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
        throw AssistantException(AssistantError.UNAVAILABLE)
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
