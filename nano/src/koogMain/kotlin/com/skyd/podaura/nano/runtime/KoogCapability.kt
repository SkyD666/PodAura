package com.skyd.podaura.nano.runtime

import ai.koog.agents.core.tools.Tool
import ai.koog.prompt.message.MessagePart
import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.core.AssistantHistorySnapshot
import com.skyd.podaura.nano.core.AssistantTurnRequest
import kotlinx.serialization.json.JsonElement

/**
 * One capability instance per turn. It owns its tools, evidence and any staged UI cards.
 * Tools that change app state execute through the conversation that owns the turn.
 */
internal interface KoogCapability {
    val id: String

    /** A guide opts into on-demand disclosure. Other capabilities are available immediately. */
    val guide: CapabilityGuide? get() = null
    val tools: List<Tool<*, *>>
    val instructions: String

    suspend fun prepare() = Unit

    fun snapshot(textLimit: Int): JsonElement
    fun history(snapshot: AssistantHistorySnapshot, textLimit: Int): JsonElement? = null

    /** Trusted UI cards staged by this capability's validated tool calls during this turn. */
    fun displayedContent(): List<AssistantContent> = emptyList()
}

/** Optional pre-decode argument gate checked before Koog deserializes tool parameters. */
internal interface AdmittingTool {
    fun admit(call: MessagePart.Tool.Call): MessagePart.Tool.Result?
}

/** Retain this tool's receipt when the provider repeats a call ID in the same turn. */
internal interface AppActionTool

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
