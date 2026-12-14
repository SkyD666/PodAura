package com.skyd.podaura.nano.runtime

import ai.koog.agents.core.tools.Tool
import ai.koog.prompt.message.MessagePart
import com.skyd.podaura.nano.core.AssistantAnswerKind
import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.core.AssistantHistorySnapshot
import com.skyd.podaura.nano.core.AssistantTurnRequest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * One capability instance per turn. It owns its tools, evidence and output schema.
 * Tools that change app state execute through the conversation that owns the turn.
 * validate() only checks the model's final output.
 */
internal interface KoogCapability {
    val id: String

    /** A guide opts into on-demand disclosure. Other capabilities are available immediately. */
    val guide: CapabilityGuide? get() = null
    val tools: List<Tool<*, *>>
    val instructions: String
    val selectionInstructions: String
    val selectionSchema: JsonObject

    fun replyReference(
        kind: AssistantAnswerKind?,
        displayed: AssistantContent?
    ): AssistantContent? = null

    suspend fun prepare() = Unit

    /** Check raw arguments before Koog decodes them. The runtime owns the shared call budget. */
    fun admit(call: MessagePart.Tool.Call): MessagePart.Tool.Result?
    fun snapshot(textLimit: Int): JsonElement
    fun toolSnapshot(textLimit: Int, lookupTitleLimit: Int): JsonElement = snapshot(textLimit)
    fun history(snapshot: AssistantHistorySnapshot, textLimit: Int): JsonElement?

    /** Check model output against this turn's evidence; produce trusted UI data and reply facts. */
    fun validate(kind: AssistantAnswerKind, output: JsonObject): CapabilityResult
}

/** Retain this tool's receipt when the provider repeats a call ID in the same turn. */
internal interface AppActionTool {
    /** A tool with its own receipts must also see repeated provider calls. */
    fun handlesReplay(arguments: String): Boolean = false
}

internal class AppToolCall(val id: String?, val repairGeneration: Int = 0) :
    AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<AppToolCall>
}

internal data class CapabilityResult(
    val content: AssistantContent? = null,
    val itemCount: Int,
)

internal fun interface KoogCapabilityFactory {
    fun create(request: AssistantTurnRequest): KoogCapability?
}

/** Plans can consume evidence from any of this turn's installed tools. */
internal fun interface KoogPlanFactory {
    fun create(request: AssistantTurnRequest, sources: List<KoogCapability>): KoogCapability?
}

internal class KoogTurnCapabilities(
    private val capabilities: List<KoogCapabilityFactory>,
    private val plans: List<KoogPlanFactory>,
) {
    fun create(request: AssistantTurnRequest): List<KoogCapability> {
        val sources = capabilities.mapNotNull { it.create(request) }
        return sources + plans.mapNotNull { it.create(request, sources) }
    }
}
