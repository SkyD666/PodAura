package com.skyd.podaura.nano.model.repository.conversation

import com.skyd.podaura.nano.model.bean.TurnAttachments
import com.skyd.podaura.nano.model.bean.allParts
import com.skyd.podaura.nano.model.bean.capabilityIdOrNull
import com.skyd.podaura.nano.model.bean.conversation.AssistantConversationSummary
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionState
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionTurn
import com.skyd.podaura.nano.model.bean.conversation.AssistantTurnStatus
import com.skyd.podaura.nano.model.bean.conversation.ConversationWindow
import com.skyd.podaura.nano.model.bean.conversation.ConversationWorkspace
import com.skyd.podaura.nano.model.bean.conversation.summary
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.uuid.Uuid

/** Test implementation of the same atomic contract; never used as an I/O failure fallback. */
class InMemoryConversationStore : ConversationStore {
    private val mutex = Mutex()
    private val records = mutableMapOf<Uuid, AssistantSessionState>()

    private class Attachments {
        val payloads = mutableMapOf<String, String>()
        val references = mutableMapOf<Long, Set<String>>()
    }

    private val attachments = mutableMapOf<Uuid, Attachments>()
    private var selection = ConversationWorkspace()

    override suspend fun open() = mutex.withLock {
        records.replaceAllValues { value ->
            value.copy(
                lastStatus = if (value.lastStatus == AssistantTurnStatus.RUNNING) AssistantTurnStatus.INTERRUPTED else value.lastStatus,
                turns = value.turns.map {
                    if (it.status == AssistantTurnStatus.RUNNING) {
                        it.copy(status = AssistantTurnStatus.INTERRUPTED, progress = null)
                    } else it
                },
            )
        }
    }

    override suspend fun workspace() = mutex.withLock { selection }
    override suspend fun metadata(id: Uuid) =
        mutex.withLock { records[id]?.copy(turns = emptyList()) }

    override suspend fun blank() =
        mutex.withLock { records.values.firstOrNull { !it.retained }?.copy(turns = emptyList()) }

    override suspend fun summaries(offset: Int, limit: Int) = mutex.withLock {
        records.values.asSequence().filter { it.retained }.map { it.summary() }
            .sortedWith(compareByDescending<AssistantConversationSummary> { it.activityAt }
                .thenByDescending { it.createdAt }.thenBy { it.id.toString() })
            .drop(offset).take(limit).toList()
    }

    override suspend fun tail(id: Uuid, limit: Int, throughTurnId: Long) = mutex.withLock {
        records[id]?.turns.orEmpty().takeWhile { it.id <= throughTurnId }.takeLast(limit)
            .map(AssistantSessionTurn::forModelHistory)
    }

    override suspend fun turn(id: Uuid, turnId: Long) = mutex.withLock {
        records[id]?.turns?.firstOrNull { it.id == turnId }
    }

    override suspend fun cardViewsByTurn(
        id: Uuid,
        throughTurnId: Long,
        limit: Int,
        afterTurnId: Long
    ) = mutex.withLock {
        records[id]?.turns.orEmpty().asReversed().asSequence()
            .dropWhile { it.id > throughTurnId }
            .takeWhile { it.id > afterTurnId }
            .filter { it.cardViews.isNotEmpty() }
            .take(limit)
            .associate { (val id, val cardViews) -> id to cardViews }
    }

    override suspend fun attachment(conversationId: Uuid, id: String) =
        mutex.withLock { attachments[conversationId]?.payloads?.get(id) }

    private fun saveAttachments(id: Uuid, turns: List<AssistantSessionTurn>) {
        val updates = turns.associate { (val id, val content) ->
            id to TurnAttachments(content)
        }
        val saved = attachments[id] ?: Attachments()
        val payloads = mutableMapOf<String, String>()
        for (content in updates.values) {
            for ([key, encode] in content.entries) {
                if (encode != null && key !in saved.payloads) {
                    val _ = payloads.getOrPut(key, encode)
                }
            }
        }
        saved.payloads.putAll(payloads)
        val removed = mutableSetOf<String>()
        for ([turn, content] in updates) {
            val previous = saved.references[turn].orEmpty()
            val ids = content.entries.keys.toSet()
            val current = if (content.complete) ids else previous + ids
            if (current.isEmpty()) {
                saved.references.remove(turn)
            } else {
                saved.references[turn] = current
            }
            removed += previous - current
        }
        for (key in removed) {
            if (saved.references.values.none { key in it }) saved.payloads.remove(key)
        }
        if (saved.references.isEmpty()) attachments.remove(id) else attachments[id] = saved
    }

    override suspend fun recentCapabilityTurns(
        id: Uuid,
        capabilityId: String,
        beforeTurnId: Long,
        limit: Int
    ) = mutex.withLock {
        records[id]?.turns.orEmpty().filter { (val id, val content) ->
            id < beforeTurnId && content.allParts().any { part ->
                part.capabilityIdOrNull() == capabilityId
            }
        }.takeLast(limit).map(AssistantSessionTurn::forModelHistory)
    }

    override suspend fun window(id: Uuid, anchor: Long?, limit: Int): ConversationWindow =
        mutex.withLock {
            val all = records[id]?.turns.orEmpty()
            val index =
                anchor?.let { target -> all.indexOfFirst { it.id >= target }.takeIf { it >= 0 } }
            val start = if (index == null) (all.size - limit).coerceAtLeast(0) else {
                (index - limit / 2).coerceAtLeast(0)
                    .coerceAtMost((all.size - limit).coerceAtLeast(0))
            }
            ConversationWindow(
                turns = all.drop(start).take(limit),
                hasBefore = start > 0,
                hasAfter = start + limit < all.size,
            )
        }

    override suspend fun commit(
        metadata: AssistantSessionState?,
        turn: AssistantSessionTurn?,
        workspace: ConversationWorkspace?,
    ) = mutex.withLock {
        require(turn == null || metadata != null)
        metadata?.let { value ->
            val old = records[value.id]?.turns.orEmpty()
            val turns =
                if (turn == null) old else (old.filter { it.id != turn.id } + turn).sortedBy { it.id }
            if (turn != null) saveAttachments(id = value.id, turns = listOf(turn))
            records[value.id] = value.copy(turns = turns)
        }
        workspace?.let { selection = it }
        Unit
    }

    override suspend fun delete(
        id: Uuid,
        workspace: ConversationWorkspace,
        replacement: AssistantSessionState?
    ) = mutex.withLock {
        records.remove(id)
        attachments.remove(id)
        replacement?.let { records[it.id] = it.copy(turns = emptyList()) }
        selection = workspace
    }

    override suspend fun commitTurns(
        id: Uuid,
        turns: List<AssistantSessionTurn>,
        metadata: AssistantSessionState?,
    ) = mutex.withLock {
        val current = records[id]
        val updated = (current?.turns.orEmpty() + turns).associateBy { it.id }
        val session =
            (metadata ?: checkNotNull(current)).copy(turns = updated.values.sortedBy { it.id })
        saveAttachments(id = id, turns = turns)
        records[id] = session
    }

    override suspend fun close() = Unit

    private fun <K, V> MutableMap<K, V>.replaceAllValues(transform: (V) -> V) {
        keys.toList().forEach { key -> this[key] = transform(getValue(key)) }
    }
}
