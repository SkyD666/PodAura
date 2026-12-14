package com.skyd.podaura.nano.runtime

import ai.koog.agents.core.agent.AIAgent
import ai.koog.agents.core.agent.config.AIAgentConfig
import ai.koog.agents.core.dsl.builder.node
import ai.koog.agents.core.dsl.builder.strategy
import ai.koog.agents.core.tools.ToolRegistry
import ai.koog.prompt.dsl.emptyPrompt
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
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlin.coroutines.EmptyCoroutineContext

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
        val catalog = CapabilityCatalog(capabilities(request))
        catalog.prepare()
        val callsById = mutableMapOf<String, ActionReceipt>()
        val prompts = AssistantPrompts(
            request = request,
            catalog = catalog,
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
            var repairGeneration = 0
            val graph = strategy<String, ValidatedAssistantReply>("nano") {
                val useTools by node<String, ValidatedAssistantReply?> {
                    // Build initial and repair snapshots inside the same budget guard as requests.
                    var rebuild = true
                    while (attempts < AssistantLimits.MODEL_CALLS && executor.calls < AssistantLimits.MODEL_CALLS - 1) {
                        event(AssistantRunEvent.Progress(AssistantPhase.PROCESSING))
                        val callsBeforeRequest = executor.calls
                        val response = try {
                            // Koog commits a write session only on success. A truncated response must
                            // leave the prepared question, tools and receipts available for repair.
                            llm.writeSession {
                                tools = catalog.descriptors
                                if (rebuild ||
                                    promptBytes(prompt, tools) > AssistantPrompts.TOOL_BUDGET
                                ) {
                                    rewritePrompt { prompts.snapshot(repair = repairGeneration > 0) }
                                }
                            }
                            rebuild = false
                            llm.writeSession { requestLLM() }
                        } catch (failure: Exception) {
                            if (failure is CancellationException) throw failure
                            val error = failure.assistantError()
                            if (error == AssistantError.INVALID_OUTPUT && executor.calls > callsBeforeRequest &&
                                executor.calls < AssistantLimits.MODEL_CALLS - 1
                            ) {
                                repairGeneration++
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
                                    return@node modelReply(raw = raw, active = catalog.loaded)
                                } catch (failure: AssistantException) {
                                    if (failure.error != AssistantError.INVALID_OUTPUT) throw failure
                                    repairGeneration++
                                    llm.writeSession {
                                        appendPrompt { user("Invalid display reference or reply format. Tools remain available.") }
                                    }
                                    continue
                                }
                            }
                            repairGeneration++
                            rebuild = true
                            continue
                        }
                        val revision = catalog.revision
                        val results = calls.map { call ->
                            // Share one budget across all tools, before decoding any arguments.
                            attempts++
                            val tool = catalog.toolsByName[call.tool]
                            val actionTool = tool as? AppActionTool
                            val actionId = call.id?.takeIf { it.isNotBlank() && actionTool != null }
                            val previous = actionId?.let(callsById::get)
                            val overBudget = attempts > AssistantLimits.MODEL_CALLS
                            val toolHandlesReplay = !overBudget && previous != null &&
                                    previous.result.tool == call.tool &&
                                    actionTool != null && actionTool.handlesReplay(previous.arguments) &&
                                    (previous.arguments == call.args ||
                                            actionTool.handlesReplay(call.args))
                            val error = when {
                                overBudget -> "TOOL_BUDGET_EXHAUSTED"
                                tool == null -> "UNKNOWN_TOOL"
                                previous != null && !toolHandlesReplay && (previous.arguments != call.args || previous.result.tool != call.tool) ->
                                    "CONFLICTING_CALL_ID"

                                else -> null
                            }
                            when {
                                error != null -> MessagePart.Tool.Result(
                                    id = call.id,
                                    tool = call.tool,
                                    output = "{\"error\":\"$error\"}",
                                    isError = true,
                                )

                                previous != null && !toolHandlesReplay -> previous.result
                                else -> {
                                    val executed = catalog.admit(call)
                                        ?: withContext(
                                            if (actionTool == null) {
                                                EmptyCoroutineContext
                                            } else {
                                                AppToolCall(
                                                    id = actionId,
                                                    repairGeneration = repairGeneration
                                                )
                                            }
                                        ) {
                                            environment.executeTool(call).toMessagePart()
                                        }
                                    if (actionId != null && previous == null) {
                                        callsById[actionId] = ActionReceipt(
                                            arguments = call.args,
                                            result = executed,
                                        )
                                    }
                                    executed
                                }
                            }
                        }
                        // Every call, even an excess or malformed call, receives a result before leaving this phase.
                        llm.writeSession {
                            rewritePrompt {
                                prompts.withResults(
                                    current = it,
                                    results = results,
                                    refresh = catalog.revision != revision,
                                    repair = repairGeneration > 0,
                                )
                            }
                        }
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
                                    active = catalog.loaded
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
                    prompt = emptyPrompt(),
                    model = transport.model,
                    maxAgentIterations = 24,
                ),
                strategy = graph,
                toolRegistry = ToolRegistry {
                    catalog.tools.forEach { registered ->
                        tool(registered)
                    }
                },
            )
            val validated = try {
                agent.run(request.question)
            } finally {
                agent.close()
            }
            val reference = catalog.loaded.firstNotNullOfOrNull { capability ->
                capability.replyReference(
                    kind = validated.kind,
                    displayed = validated.results[capability.id]?.content
                )
            }
            event(AssistantRunEvent.ContentReady(validated.content(reference)))
            if (validated.text.isNotBlank()) event(AssistantRunEvent.ReplyDelta(validated.text))
        }
    }
}
