package com.skyd.podaura.nano.runtime

import ai.koog.agents.core.agent.AIAgent
import ai.koog.agents.core.agent.config.AIAgentConfig
import ai.koog.agents.core.dsl.builder.node
import ai.koog.agents.core.dsl.builder.strategy
import ai.koog.agents.core.tools.ToolRegistry
import ai.koog.prompt.message.MessagePart
import com.skyd.podaura.nano.core.AssistantCompletionRequest
import com.skyd.podaura.nano.core.AssistantConnection
import com.skyd.podaura.nano.core.AssistantConnectionResult
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.AssistantPhase
import com.skyd.podaura.nano.core.AssistantRunEvent
import com.skyd.podaura.nano.core.AssistantRuntime
import com.skyd.podaura.nano.core.AssistantTurnRequest
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.serialization.json.JsonObject

internal class KoogAssistantRuntime(
    private val capabilities: (AssistantTurnRequest) -> List<KoogCapability>,
    private val httpClient: () -> HttpClient = ::createNanoHttpClient,
) : AssistantRuntime {
    init {
        initializeNanoLogging()
    }

    override val available: Boolean = true

    override fun run(
        request: AssistantTurnRequest,
        connection: AssistantConnection
    ): Flow<AssistantRunEvent> {
        return assistantRunEvents(request = request, timeouts = connection.timeouts) { event ->
            executeTurn(
                request = request,
                configuration = connection,
                event = event
            )
        }
    }

    override suspend fun complete(
        request: AssistantCompletionRequest,
        connection: AssistantConnection
    ): String = NanoTransport(connection = connection, baseClient = httpClient()).use { transport ->
        val executor = BudgetedExecutor(
            delegate = transport.executor,
            timeouts = connection.timeouts,
        )
        val response = executor.execute(
            prompt = completionPrompt(request),
            model = transport.model,
            tools = emptyList()
        )
        if (response.parts.any { it is MessagePart.Tool.Call }) {
            throw AssistantException(AssistantError.INVALID_OUTPUT)
        }
        response.textContent()
    }

    override fun continueFromReceipt(
        request: AssistantTurnRequest,
        receipt: JsonObject,
        compactReceipt: JsonObject?,
        connection: AssistantConnection,
    ): Flow<AssistantRunEvent> = channelFlow {
        executeTurn(
            request = request,
            configuration = connection,
            receipt = receipt,
            compactReceipt = compactReceipt,
        ) { event ->
            send(event)
        }
    }

    override suspend fun verify(connection: suspend () -> AssistantConnection): AssistantConnectionResult =
        NanoConnectionProbe(connection = connection, httpClient = httpClient).verify()

    private data class ActionReceipt(
        val arguments: String,
        val result: MessagePart.Tool.Result,
    )

    private suspend fun executeTurn(
        request: AssistantTurnRequest,
        configuration: AssistantConnection,
        receipt: JsonObject? = null,
        compactReceipt: JsonObject? = null,
        event: suspend (AssistantRunEvent) -> Unit,
    ) {
        val active = capabilities(request)
        if (active.isEmpty()) throw AssistantException(AssistantError.INVALID_OUTPUT)
        require(active.map { it.id }.distinct().size == active.size)
        active.forEach { it.prepare() }
        val lookups = active.mapNotNull { it.lookupTool }
        lookups.forEach { it.prepare() }
        val registeredTools = active.flatMap { owner -> owner.tools.map { it to owner } }
        val toolOwners = registeredTools.associate { (tool, owner) -> tool.name to owner }
        require(toolOwners.size == registeredTools.size)
        val actionTools = registeredTools.mapNotNull { (tool, _) ->
            if (tool is AppActionTool) tool.name to tool else null
        }.toMap()
        val callsById = mutableMapOf<String, ActionReceipt>()
        val prompts = AssistantPrompts(
            request = request,
            capabilities = active,
            receipt = receipt,
            compactReceipt = compactReceipt,
        )
        NanoTransport(
            connection = configuration,
            baseClient = httpClient(),
        ).use { transport ->
            val executor = BudgetedExecutor(
                delegate = transport.executor,
                timeouts = configuration.timeouts,
            )
            var attempts = 0
            var completedCalls = 0
            val graph = strategy<String, ValidatedAssistantReply>("nano") {
                val useTools by node<String, ValidatedAssistantReply?> {
                    var repaired = false
                    var retriedInvalidResponse = false
                    while (attempts < AssistantLimits.MODEL_CALLS && executor.calls < AssistantLimits.MODEL_CALLS - 1) {
                        event(AssistantRunEvent.Progress(AssistantPhase.PROCESSING))
                        val response = try {
                            llm.writeSession {
                                if (promptBytes(prompt, tools) >
                                    AssistantLimits.PROMPT_BYTES - 8_192
                                ) {
                                    rewritePrompt { prompts.snapshot(lookupAvailable = completedCalls == 0) }
                                }
                                requestLLM()
                            }
                        } catch (failure: Exception) {
                            if (failure is CancellationException) throw failure
                            val error = failure.assistantError()
                            if (error == AssistantError.INVALID_OUTPUT && !retriedInvalidResponse &&
                                executor.calls < AssistantLimits.MODEL_CALLS - 1
                            ) {
                                retriedInvalidResponse = true
                                llm.writeSession {
                                    appendPrompt {
                                        user("The previous response was invalid or incomplete. Continue with tools if needed, or answer directly.")
                                    }
                                }
                                continue
                            }
                            if (error in setOf(
                                    AssistantError.INVALID_OUTPUT,
                                    AssistantError.BUDGET_EXHAUSTED
                                ) && (attempts > 0 || receipt != null)
                            ) {
                                break
                            }
                            throw failure
                        }
                        val calls = response.parts.filterIsInstance<MessagePart.Tool.Call>()
                        if (calls.isEmpty()) {
                            val finished = response.finishReason == "stop" ||
                                    response.finishReason.equals("completed", ignoreCase = true)
                            val raw = response.textContent()
                            if (finished && raw.isNotBlank()) {
                                try {
                                    return@node modelReply(raw = raw, active = active)
                                } catch (failure: AssistantException) {
                                    if (failure.error != AssistantError.INVALID_OUTPUT) throw failure
                                    if (repaired) {
                                        if (attempts > 0 || receipt != null) break
                                        throw failure
                                    }
                                    repaired = true
                                    llm.writeSession { appendPrompt { user("Invalid final reply or display reference. Use an available reference or answer without it.") } }
                                    continue
                                }
                            }
                            break
                        }
                        val lookup = calls.singleOrNull()
                            ?.takeIf { completedCalls == 0 }
                            ?.let { call -> toolOwners[call.tool]?.lookupTool?.takeIf { it.name == call.tool } }
                        val results = calls.map { call ->
                            // Share one budget across all tools, before decoding any arguments.
                            attempts++
                            val actionTool = actionTools[call.tool]
                            val actionId = call.id?.takeIf { it.isNotBlank() && actionTool != null }
                            val previous = actionId?.let(callsById::get)
                            val error = when {
                                attempts > AssistantLimits.MODEL_CALLS -> "TOOL_BUDGET_EXHAUSTED"
                                call.tool !in toolOwners -> "UNKNOWN_TOOL"
                                previous != null && (previous.arguments != call.args || previous.result.tool != call.tool) ->
                                    "CONFLICTING_CALL_ID"

                                lookup == null && toolOwners[call.tool]?.lookupTool?.name == call.tool ->
                                    "STANDALONE_LOOKUP_REQUIRED"

                                else -> null
                            }
                            val result = when {
                                error != null -> MessagePart.Tool.Result(
                                    id = call.id,
                                    tool = call.tool,
                                    output = "{\"error\":\"$error\"}",
                                    isError = true,
                                )

                                previous != null -> previous.result
                                else -> {
                                    val executed = toolOwners.getValue(call.tool).admit(call)
                                        ?: environment.executeTool(call).toMessagePart()
                                    if (actionId != null) {
                                        callsById[actionId] = ActionReceipt(
                                            arguments = call.args,
                                            result = executed,
                                        )
                                    }
                                    executed
                                }
                            }
                            if (!result.isError) {
                                completedCalls++
                            }
                            result
                        }
                        // Every call, even an excess or malformed call, receives a result before leaving this phase.
                        llm.writeSession {
                            appendPrompt { user { results.forEach { toolResult(it) } } }
                        }
                        lookup?.reply?.let { return@node it }
                    }
                    null
                }
                val buildReply by node<ValidatedAssistantReply?, ValidatedAssistantReply> { directReply ->
                    if (directReply != null) return@node directReply
                    event(AssistantRunEvent.Progress(AssistantPhase.PROCESSING))
                    repeat(2) { attempt ->
                        val response = llm.writeSession {
                            tools = emptyList()
                            rewritePrompt {
                                prompts.snapshot(
                                    final = true,
                                    repair = attempt > 0
                                )
                            }
                            requestLLM()
                        }
                        if (response.parts.none { it is MessagePart.Tool.Call }) {
                            try {
                                return@node modelReply(
                                    raw = response.textContent(),
                                    active = active
                                )
                            } catch (failure: AssistantException) {
                                if (failure.error != AssistantError.INVALID_OUTPUT) throw failure
                            }
                        }
                    }
                    throw AssistantException(AssistantError.INVALID_OUTPUT)
                }
                edge(nodeStart forwardTo useTools)
                edge(useTools forwardTo buildReply)
                edge(buildReply forwardTo nodeFinish)
            }
            val agent = AIAgent(
                promptExecutor = executor,
                agentConfig = AIAgentConfig(
                    prompt = prompts.snapshot(), model = transport.model, maxAgentIterations = 24,
                ),
                strategy = graph,
                toolRegistry = ToolRegistry {
                    registeredTools.forEach { (registered, _) ->
                        tool(registered)
                    }
                },
            )
            val validated = try {
                agent.run(request.question)
            } finally {
                agent.close()
            }
            event(AssistantRunEvent.ContentReady(validated.content()))
            if (validated.text.isNotBlank()) event(AssistantRunEvent.ReplyDelta(validated.text))
        }
    }
}
