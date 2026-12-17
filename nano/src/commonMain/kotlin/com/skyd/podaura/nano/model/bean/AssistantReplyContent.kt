package com.skyd.podaura.nano.model.bean

import com.skyd.podaura.nano.core.AssistantAnswerKind
import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.core.AssistantHistorySnapshot
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionTurn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

internal const val REFERENCE_KIND_PREFIX = "reference-kind:"

/** A saved tool result can be replayed after an interrupted model turn. */
internal interface SavedToolContent : AssistantContent {
    val toolSlot: String? get() = null
    val capabilityId: String? get() = null
    fun savedToolReceipt(turnId: Long, compact: Boolean): JsonObject?
}

internal fun AssistantContent.capabilityIdOrNull(): String? =
    historySnapshot()?.capabilityId ?: (this as? SavedToolContent)?.capabilityId

/** One reply can contain outputs from several capabilities, or plain clarification text. */
data class AssistantReplyContent(
    val parts: List<AssistantContent>,
    val kind: AssistantAnswerKind,
    val text: String,
    /** Remember a verified reference without rendering its recommendation cards. */
    val reference: AssistantContent? = null,
    /** Saved tool results are available for recovery without forcing a visible card. */
    val savedResults: List<AssistantContent> = emptyList(),
) : AssistantContent {
    override val keepsPreviousLocalSnapshot: Boolean
        get() = reference == null && (parts.isNotEmpty() || savedResults.isNotEmpty()) &&
                parts.all { it.keepsPreviousLocalSnapshot } &&
                savedResults.all { it.keepsPreviousLocalSnapshot }

    override val retainedBytes =
        parts.sumOf { it.retainedBytes } +
                savedResults.sumOf { it.retainedBytes } +
                (reference?.retainedBytes ?: 0) + text.encodeToByteArray().size + 128

    override fun historySnapshot() = snapshot(AssistantContent::historySnapshot)
    override fun promptHistorySnapshot() = snapshot(AssistantContent::promptHistorySnapshot)

    private fun snapshot(project: (AssistantContent) -> AssistantHistorySnapshot?) =
        AssistantHistorySnapshot(
            capabilityId = "assistant",
            summary = text.ifBlank { kind.name }.take(AssistantLimits.HISTORY_REPLY_CHARS),
            payload = Json.encodeToString(
                allParts().mapNotNull(project) + listOfNotNull(
                    reference?.let(project)?.let { snapshot ->
                        if (kind == AssistantAnswerKind.RESULTS) snapshot
                        else snapshot.copy(summary = "$REFERENCE_KIND_PREFIX${kind.name}")
                    }
                )
            )
        )
}

internal fun AssistantContent?.parts(): List<AssistantContent> = when (this) {
    null -> emptyList()
    is AssistantReplyContent -> parts
    else -> listOf(this)
}

internal fun AssistantContent?.allParts(): List<AssistantContent> = when (this) {
    is AssistantReplyContent -> {
        val savedSlots = savedResults.mapNotNull { (it as? SavedToolContent)?.toolSlot }.toSet()
        parts.filterNot { it is SavedToolContent && it.toolSlot in savedSlots } + savedResults
    }

    else -> parts()
}

internal fun AssistantContent.withSavedResults(results: Collection<AssistantContent>): AssistantContent {
    val missing = results.filterNot { it in parts() }
    val combined = when {
        missing.isEmpty() -> this
        this is AssistantReplyContent -> copy(savedResults = (savedResults + missing).distinct())
        else -> AssistantReplyContent(
            parts = listOf(this),
            kind = AssistantAnswerKind.RESULTS,
            text = "",
            savedResults = missing,
        )
    }
    return if (combined is AssistantReplyContent) combined.compactForStorage() else combined
}

internal fun AssistantReplyContent.compactForStorage(): AssistantReplyContent {
    if (retainedBytes <= AssistantLimits.CONTENT_BYTES) return this

    fun compact(content: AssistantContent) =
        (content as? AttachedContent)?.compactForStorage() ?: content

    // A continuation can move a previously displayed listing into savedResults.
    return copy(
        parts = parts.map(::compact),
        savedResults = savedResults.map(::compact),
    )
}

internal fun AssistantSessionTurn.replacePart(
    old: AssistantContent,
    new: AssistantContent
): AssistantSessionTurn {
    val value = content
    if (value === old) return copy(content = new)
    val reply = requireNotNull(value as? AssistantReplyContent)
    require(reply.parts.any { it === old } || reply.savedResults.any { it === old })
    return copy(
        content = reply.copy(
            parts = reply.parts.map { if (it === old) new else it },
            savedResults = reply.savedResults.map { if (it === old) new else it },
        )
    )
}

internal fun List<AssistantContent>.asReply(): AssistantContent =
    singleOrNull() ?: AssistantReplyContent(
        parts = this,
        kind = AssistantAnswerKind.RESULTS,
        text = ""
    )

internal fun AssistantHistorySnapshot?.snapshotsFor(id: String): List<AssistantHistorySnapshot> =
    when {
        this == null -> emptyList()
        capabilityId == id -> listOf(this)
        capabilityId == "assistant" -> runCatching {
            Json.decodeFromString<List<AssistantHistorySnapshot>>(payload)
                .filter { it.capabilityId == id }
        }.getOrDefault(emptyList())

        else -> emptyList()
    }

internal fun AssistantHistorySnapshot?.forCapability(id: String) = snapshotsFor(id).firstOrNull()

/** Shared with the renderer so stored display facts identify the same content part. */
internal fun contentPartKey(parent: String, index: Int) = "$parent-part-$index"
