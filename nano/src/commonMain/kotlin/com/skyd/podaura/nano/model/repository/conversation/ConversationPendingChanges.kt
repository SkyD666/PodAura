package com.skyd.podaura.nano.model.repository.conversation

import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionState
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionTurn
import com.skyd.podaura.nano.model.bean.conversation.ConversationPosition
import kotlin.uuid.Uuid

private const val EDITOR_SAVE_DELAY_MILLIS = 900L

internal data class PendingConversationChange(
    val metadata: AssistantSessionState,
    val turn: AssistantSessionTurn?,
    val version: Long,
    val due: Long,
)

/** Repository-owned deltas. Access to mutable changes requires the repository's state lock. */
internal class ConversationPendingChanges(private val clock: () -> Long) {
    private val changes = mutableMapOf<Uuid, PendingConversationChange>()
    private var version = 0L
    val keys: Set<Uuid> get() = changes.keys
    val values: Collection<PendingConversationChange> get() = changes.values

    operator fun get(id: Uuid) = changes[id]

    fun remove(id: Uuid) {
        changes.remove(id)
    }

    fun dueIds() = changes.filterValues { it.due <= clock() }.keys.toList()

    fun nextDueDelayMillis(): Long? {
        val earliest = changes.values.minOfOrNull { it.due } ?: return null
        return (earliest - clock()).coerceAtLeast(0L)
    }

    fun stageDraft(
        metadata: AssistantSessionState,
        text: String,
        editorId: String,
        revision: Long,
        selectionStart: Int,
        selectionEnd: Int,
    ): PendingConversationChange? {
        if (metadata.editorId == editorId && revision <= metadata.draftRevision) return null
        return stage(
            metadata = metadata.copy(
                draft = text,
                editorId = editorId,
                draftRevision = revision,
                selectionStart = selectionStart.coerceIn(0, text.length),
                selectionEnd = selectionEnd.coerceIn(0, text.length),
            ),
            turn = null,
            delayMillis = EDITOR_SAVE_DELAY_MILLIS,
        )
    }

    fun stagePosition(metadata: AssistantSessionState, position: ConversationPosition) = stage(
        metadata = metadata.copy(position = position, rawPosition = null),
        turn = null,
        delayMillis = EDITOR_SAVE_DELAY_MILLIS,
    )

    fun stage(
        metadata: AssistantSessionState,
        turn: AssistantSessionTurn?,
        delayMillis: Long,
    ): PendingConversationChange {
        val previous = changes[metadata.id]
        val next = PendingConversationChange(
            metadata = metadata.copy(turns = emptyList()),
            turn = turn ?: previous?.turn,
            version = ++version,
            due = minOf(previous?.due ?: Long.MAX_VALUE, clock() + delayMillis),
        )
        changes[metadata.id] = next
        return next
    }

    fun prepare(
        metadata: AssistantSessionState,
        captured: PendingConversationChange?,
    ): AssistantSessionState =
        captured?.let { mergeEditor(metadata = metadata, editor = it.metadata) } ?: metadata

    /** Clear only the committed version; edits and deltas arriving during I/O remain pending. */
    fun committed(
        writing: AssistantSessionState,
        turn: AssistantSessionTurn?,
        captured: PendingConversationChange?,
    ): AssistantSessionState {
        val latest = changes[writing.id]
        val merged = if (latest != null && latest.version != captured?.version) {
            mergeEditor(metadata = writing, editor = latest.metadata).let { merged ->
                if (latest.turn != captured?.turn && latest.turn != null) {
                    merged.copy(
                        lastStatus = latest.turn.status,
                        activityAt = latest.metadata.activityAt,
                    )
                } else merged
            }
        } else writing
        if (latest != null && latest.version != captured?.version) {
            changes[writing.id] = latest.copy(
                metadata = merged,
                turn = latest.turn?.takeUnless { it == turn || it == captured?.turn },
            )
        } else {
            changes.remove(writing.id)
        }
        return merged
    }

    private fun mergeEditor(
        metadata: AssistantSessionState,
        editor: AssistantSessionState
    ): AssistantSessionState {
        val merged = metadata.copy(position = editor.position, rawPosition = editor.rawPosition)
        if (editor.editorId == metadata.editorId && editor.draftRevision == metadata.draftRevision) {
            return merged
        }
        return merged.copy(
            draft = editor.draft,
            editorId = editor.editorId,
            draftRevision = editor.draftRevision,
            selectionStart = editor.selectionStart,
            selectionEnd = editor.selectionEnd,
        )
    }
}
