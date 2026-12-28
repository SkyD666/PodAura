package com.skyd.podaura.nano.runtime

import ai.koog.agents.core.tools.Tool
import ai.koog.prompt.dsl.prompt
import ai.koog.prompt.message.MessagePart
import ai.koog.serialization.typeToken
import com.skyd.podaura.nano.core.AssistantConnection
import com.skyd.podaura.nano.core.AssistantConnectionResult
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.AssistantProtocol
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlin.time.Duration.Companion.milliseconds

/** Exercises the configured protocol with synthetic data, independently of any capability. */
internal class NanoConnectionProbe(
    private val connection: suspend () -> AssistantConnection,
    private val httpClient: () -> HttpClient = ::createNanoHttpClient,
) {
    suspend fun verify(): AssistantConnectionResult = try {
        val fixed =
            withTimeoutOrNull(AssistantLimits.TURN_TIMEOUT_MILLIS.milliseconds) { connection() }
                ?: throw AssistantException(AssistantError.TIMEOUT)
        val timeouts = fixed.timeouts
        val completed = withTimeoutOrNull(timeouts.turnMillis.milliseconds) {
            NanoTransport(
                connection = fixed,
                baseClient = httpClient(),
            ).use { transport ->
                val executor = BudgetedExecutor(delegate = transport.executor, timeouts = timeouts)
                val tool = EchoTool()
                val tools = listOf(tool.descriptor)
                var conversation = prompt("nano-connection-tool") {
                    system(
                        "This is a connection capability test using synthetic data only. " +
                                "Call nano_echo with value '$PROBE_VALUE'. After its result, acknowledge it " +
                                "without another tool call. Do not invent a tool result."
                    )
                    user("Run the synthetic echo test.")
                }
                var attempts = 0
                var successful = false
                var pendingResults = false
                while (attempts < PROBE_TOOL_CALLS) {
                    // Never replace a pending tool/result exchange with a summary: that would let
                    // a service pass verification without accepting its own tool results.
                    if (promptBytes(conversation, tools) > AssistantLimits.PROMPT_BYTES - 8_192) {
                        throw AssistantException(AssistantError.BUDGET_EXHAUSTED)
                    }
                    val response = executor.execute(conversation, transport.model, tools)
                    pendingResults = false
                    val calls = response.parts.filterIsInstance<MessagePart.Tool.Call>()
                    if (calls.isEmpty()) break
                    val results = calls.map { call ->
                        // Count raw attempts before JSON decoding, including unknown and excess calls.
                        attempts++
                        val error = when {
                            attempts > PROBE_TOOL_CALLS -> "TOOL_BUDGET_EXHAUSTED"
                            call.tool != tool.name -> "UNKNOWN_TOOL"
                            else -> try {
                                require(call.args.length <= 16_384)
                                val args = nanoJson.decodeFromString<ProbeValue>(call.args)
                                require(args.value == PROBE_VALUE)
                                tool.execute(args)
                                successful = true
                                null
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                "INVALID_ARGUMENT"
                            }
                        }
                        MessagePart.Tool.Result(
                            id = call.id,
                            tool = call.tool,
                            output = if (error == null) {
                                nanoJson.encodeToString(ProbeValue(PROBE_VALUE))
                            } else {
                                nanoJson.encodeToString(ProbeError(error))
                            },
                            isError = error != null,
                        )
                    }
                    conversation = prompt(conversation) {
                        message(response)
                        user { results.forEach { toolResult(it) } }
                    }
                    pendingResults = true
                    if (successful) break
                }
                if (pendingResults) {
                    val ackTools = if (attempts >= PROBE_TOOL_CALLS &&
                        fixed.protocol != AssistantProtocol.ANTHROPIC_MESSAGES
                    ) {
                        emptyList()
                    } else {
                        tools
                    }
                    if (promptBytes(conversation, ackTools) > AssistantLimits.PROMPT_BYTES - 8_192) {
                        throw AssistantException(AssistantError.BUDGET_EXHAUSTED)
                    }
                    collectReply(
                        frames = executor.executeStreaming(
                            prompt = conversation,
                            model = transport.model,
                            tools = ackTools,
                        ),
                        timeouts = timeouts,
                    ) {}
                }
                if (!successful) {
                    throw AssistantException(
                        if (attempts >= PROBE_TOOL_CALLS) {
                            AssistantError.BUDGET_EXHAUSTED
                        } else {
                            AssistantError.TOOLS_UNSUPPORTED
                        }
                    )
                }
            }
            true
        }
        if (completed == true) {
            AssistantConnectionResult(success = true)
        } else {
            AssistantConnectionResult(success = false, error = AssistantError.TIMEOUT)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        currentCoroutineContext().ensureActive()
        AssistantConnectionResult(success = false, error = failure.assistantError())
    }
}

private const val PROBE_VALUE = "nano-capability"
private const val PROBE_TOOL_CALLS = 3

@Serializable
private data class ProbeValue(val value: String)

@Serializable
private data class ProbeError(val error: String)

private class EchoTool : Tool<ProbeValue, ProbeValue>(
    argsType = typeToken<ProbeValue>(),
    resultType = typeToken<ProbeValue>(),
    name = "nano_echo",
    description = "Echo the supplied synthetic connection-test value.",
) {
    override suspend fun execute(args: ProbeValue): ProbeValue = args
}
