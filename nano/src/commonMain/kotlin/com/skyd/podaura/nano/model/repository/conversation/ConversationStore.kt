package com.skyd.podaura.nano.model.repository.conversation

import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.CompactHistoryContent
import com.skyd.podaura.nano.model.bean.AssistantReplyContent
import com.skyd.podaura.nano.model.bean.conversation.AssistantConversationSummary
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionState
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionTurn
import com.skyd.podaura.nano.model.bean.conversation.ConversationCardView
import com.skyd.podaura.nano.model.bean.conversation.ConversationWindow
import com.skyd.podaura.nano.model.bean.conversation.ConversationWorkspace
import io.github.vinceglb.filekit.PlatformFile
import kotlin.uuid.Uuid

internal fun AssistantContent.forModelHistory(): AssistantContent = when (this) {
    is CompactHistoryContent -> modelHistoryPreview ?: this
    is AssistantReplyContent -> copy(
        parts = parts.map { it.forModelHistory() },
        reference = reference?.forModelHistory(),
        savedResults = savedResults.map { it.forModelHistory() },
    )

    else -> this
}

internal fun AssistantSessionTurn.forModelHistory() = copy(content = content?.forModelHistory())

internal fun AssistantContent.requireStoredSize() {
    if (retainedBytes !in 0..AssistantLimits.CONTENT_BYTES) {
        throw AssistantException(AssistantError.BUDGET_EXHAUSTED)
    }
}

/** Moves the failed history aside and opens a fresh database under the same lock. */
internal interface ConversationBackup {
    suspend fun backUpAndStartOver(directory: PlatformFile)
}

/** Data access only. Metadata never includes turns; every message read is explicitly bounded. */
interface ConversationStore {
    suspend fun open()
    suspend fun workspace(): ConversationWorkspace
    suspend fun metadata(id: Uuid): AssistantSessionState?
    suspend fun blank(): AssistantSessionState?
    suspend fun summaries(offset: Int, limit: Int): List<AssistantConversationSummary>
    suspend fun window(id: Uuid, anchor: Long?, limit: Int = 40): ConversationWindow
    suspend fun tail(
        id: Uuid,
        limit: Int,
        throughTurnId: Long = Long.MAX_VALUE
    ): List<AssistantSessionTurn>

    suspend fun turn(id: Uuid, turnId: Long): AssistantSessionTurn?
    suspend fun attachment(conversationId: Uuid, id: String): String?

    /** Display changes in (afterTurnId, throughTurnId], newest first, without reply or card payloads. */
    suspend fun cardViewsByTurn(
        id: Uuid,
        throughTurnId: Long,
        limit: Int,
        afterTurnId: Long = 0,
    ): Map<Long, List<ConversationCardView>>

    /** Returns a page of recent turns for a capability, including its cards in combined replies, in conversation order. */
    suspend fun recentCapabilityTurns(
        id: Uuid,
        capabilityId: String,
        beforeTurnId: Long = Long.MAX_VALUE,
        limit: Int,
    ): List<AssistantSessionTurn>

    /** Metadata, optional one turn, and selection are committed together or not at all. */
    suspend fun commit(
        metadata: AssistantSessionState? = null,
        turn: AssistantSessionTurn? = null,
        workspace: ConversationWorkspace? = null,
    )

    /** Persists related turns together, with optional conversation metadata. */
    suspend fun commitTurns(
        id: Uuid,
        turns: List<AssistantSessionTurn>,
        metadata: AssistantSessionState? = null,
    )

    suspend fun delete(
        id: Uuid,
        workspace: ConversationWorkspace,
        replacement: AssistantSessionState? = null
    )

    suspend fun close()
}
