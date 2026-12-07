package com.skyd.podaura.nano.model.repository.conversation

import com.skyd.podaura.nano.core.AssistantAction
import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.core.AssistantFailure
import com.skyd.podaura.nano.core.AssistantRequestEvidence
import com.skyd.podaura.nano.model.bean.SavedToolContent
import com.skyd.podaura.nano.model.bean.allParts
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionTurn
import com.skyd.podaura.nano.model.bean.conversation.AssistantTurnStatus
import com.skyd.podaura.nano.model.bean.conversation.ConversationCardView
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlin.uuid.Uuid

/** Evidence is gathered outside the write lock. Its checkpoint saves content for the active turn. */
internal interface ConversationCapability {
    suspend fun evidence(
        conversation: ConversationHistory,
        history: List<AssistantSessionTurn>,
        currentTurnId: Long,
        tools: ConversationToolTurn,
    ): AssistantRequestEvidence? = null

    fun handles(action: AssistantAction): Boolean = false
    suspend fun perform(conversation: ConversationAccess, action: AssistantAction) = Unit

    suspend fun restore(
        conversation: ConversationAccess,
        turn: AssistantSessionTurn
    ): AssistantSessionTurn = turn

    /** The turn has been restored. Return true to handle its retry, or false to continue normal generation. */
    suspend fun retry(conversation: ConversationAccess, turn: AssistantSessionTurn): Boolean = false
}

/** Saves each tool result in its own slot. A choice can consume an earlier turn in the same write. */
internal class ConversationToolTurn(
    val conversationId: Uuid,
    val resumed: AssistantContent? = null,
    val save: suspend (
        slot: String, content: AssistantContent, originId: Long?,
        updateOrigin: (AssistantSessionTurn) -> AssistantSessionTurn,
    ) -> Unit,
) {
    suspend fun checkpoint(slot: String, content: AssistantContent) =
        save(slot, content, null) { it }
}

internal interface ConversationHistory {
    suspend fun attachment(attachmentId: String): String?
    suspend fun turn(turnId: Long, allowCached: Boolean = false): AssistantSessionTurn?
    suspend fun recentTurns(
        limit: Int,
        throughTurnId: Long = Long.MAX_VALUE
    ): List<AssistantSessionTurn>

    suspend fun cardViewsByTurn(
        throughTurnId: Long,
        limit: Int,
        afterTurnId: Long = 0,
    ): Map<Long, List<ConversationCardView>>

    suspend fun recentCapabilityTurns(
        capabilityId: String,
        beforeTurnId: Long,
        limit: Int
    ): List<AssistantSessionTurn>
}

internal fun ConversationAccess.retrySavedReceipts(turn: AssistantSessionTurn): Boolean {
    if (turn.status == AssistantTurnStatus.COMPLETED) return false
    val parts = turn.content.allParts()
    fun receipts(compact: Boolean) = JsonArray(
        parts.filterIsInstance<SavedToolContent>()
            .mapNotNull { it.savedToolReceipt(turnId = turn.id, compact = compact) }
    )

    val full = receipts(compact = false)
    if (full.isEmpty()) return false
    continueFromReceipts(
        turn = turn,
        data = JsonObject(mapOf("receipts" to full)),
        compactData = JsonObject(mapOf("receipts" to receipts(compact = true))),
    )
    return true
}

internal interface ConversationAccess : ConversationHistory {
    val id: Uuid

    /** Work launched here finishes before the repository closes its store. */
    val scope: CoroutineScope

    suspend fun updateTurns(
        turns: List<AssistantSessionTurn>,
        showOnSaveFailure: Boolean = false
    ): Boolean

    fun continueFromReceipts(turn: AssistantSessionTurn, data: JsonObject, compactData: JsonObject)
    suspend fun refresh(turn: AssistantSessionTurn): AssistantSessionTurn
    fun reject(error: AssistantFailure)

    /** Application jobs use this to serialize updates after doing their external work. */
    suspend fun <T> write(block: suspend () -> T): T
}
