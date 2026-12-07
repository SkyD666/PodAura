package com.skyd.podaura.nano.model.repository.conversation

import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionState
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionTurn
import com.skyd.podaura.nano.model.bean.conversation.ConversationWorkspace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.uuid.Uuid

/** Writes a conversation change in one transaction. Its caller owns locking and publication. */
internal class ConversationWriter(private val store: ConversationStore) {
    suspend fun commit(
        metadata: AssistantSessionState,
        turn: AssistantSessionTurn?,
        workspace: ConversationWorkspace?,
        updatedTurns: List<AssistantSessionTurn>,
    ): Boolean {
        if (updatedTurns.isNotEmpty()) {
            check(workspace == null)
            return updateTurns(
                id = metadata.id,
                turns = updatedTurns + checkNotNull(turn),
                metadata = metadata,
            )
        }
        turn?.content?.requireStoredSize()
        return write { store.commit(metadata = metadata, turn = turn, workspace = workspace) }
    }

    suspend fun updateTurns(
        id: Uuid,
        turns: List<AssistantSessionTurn>,
        metadata: AssistantSessionState? = null,
    ): Boolean {
        turns.forEach { it.content?.requireStoredSize() }
        return write { store.commitTurns(id = id, turns = turns, metadata = metadata) }
    }

    private suspend fun write(transaction: suspend () -> Unit): Boolean = try {
        withContext(NonCancellable) { transaction() }
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }
}
