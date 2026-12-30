package com.skyd.podaura.nano.model.repository.conversation

import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.core.AssistantContext
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantHistoryTurn
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.AssistantPhase
import com.skyd.podaura.nano.core.AssistantRequestEvidence
import com.skyd.podaura.nano.core.AssistantRunEvent
import com.skyd.podaura.nano.core.AssistantTurnRequest
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionTurn
import com.skyd.podaura.nano.model.bean.conversation.AssistantTurnStatus
import com.skyd.podaura.nano.model.bean.fitStoredSize
import com.skyd.podaura.nano.model.bean.withSavedResults
import kotlinx.coroutines.Job
import kotlinx.serialization.json.Json

/** One run's identity and result. The repository owns its job and all synchronization. */
internal class ConversationGeneration {
    var job: Job? = null
    var turn: AssistantSessionTurn? = null
    var valid = true
    val checkpoints = linkedMapOf<String, AssistantContent>()
    private var selectedContent: AssistantContent? = null

    fun update(event: AssistantRunEvent): AssistantSessionTurn? {
        val turn = turn?.takeIf { it.status == AssistantTurnStatus.RUNNING } ?: return null
        val next = when (event) {
            is AssistantRunEvent.Progress -> turn.copy(progress = event.progress)
            is AssistantRunEvent.ContentReady -> {
                val content = event.content.withSavedResults(checkpoints.values).fitStoredSize()
                content.requireStoredSize()
                selectedContent = content
                turn.copy(content = content)
            }

            is AssistantRunEvent.ReplyDelta -> {
                val remaining = (AssistantLimits.REPLY_CHARS - turn.reply.length).coerceAtLeast(0)
                val overflow = event.text.length > remaining
                if (overflow) valid = false
                turn.copy(
                    reply = turn.reply + event.text.take(remaining),
                    status = if (overflow) AssistantTurnStatus.FAILED else turn.status,
                    error = if (overflow) AssistantError.STREAM_INTERRUPTED else turn.error,
                    progress = if (overflow) null else AssistantPhase.STREAMING,
                )
            }

            AssistantRunEvent.ReplyReset -> turn.copy(
                reply = "",
                progress = AssistantPhase.PROCESSING,
            )

            AssistantRunEvent.Completed -> {
                val content = (selectedContent?.withSavedResults(checkpoints.values) ?: turn.content)?.fitStoredSize()
                content?.requireStoredSize()
                turn.copy(
                    status = AssistantTurnStatus.COMPLETED,
                    progress = null,
                    content = content,
                )
            }

            is AssistantRunEvent.Failed -> {
                event.content?.requireStoredSize()
                turn.copy(
                    status = AssistantTurnStatus.FAILED,
                    progress = null,
                    error = event.error,
                    content = turn.content ?: event.content
                )
            }
        }
        this.turn = next
        return next
    }

    fun request(
        turns: List<AssistantSessionTurn>,
        question: String,
        context: AssistantContext,
        evidence: List<AssistantRequestEvidence> = emptyList(),
    ): AssistantTurnRequest {
        var latestContent: AssistantContent? = null
        var history =
            turns.filter { it.id != turn?.id && it.status != AssistantTurnStatus.RUNNING }
                .mapNotNull { turn ->
                    val snapshot = turn.content?.promptHistorySnapshot()
                    if (turn.content?.keepsPreviousLocalSnapshot != true &&
                        (snapshot != null || turn.status == AssistantTurnStatus.COMPLETED)
                    ) {
                        latestContent = turn.content
                    }
                    when {
                        snapshot != null -> AssistantHistoryTurn(
                            question = turn.question,
                            reply = turn.reply.ifBlank { snapshot.summary }
                                .take(AssistantLimits.HISTORY_REPLY_CHARS),
                            content = snapshot
                        )

                        turn.status == AssistantTurnStatus.COMPLETED -> AssistantHistoryTurn(
                            question = turn.question,
                            reply = turn.reply.take(AssistantLimits.HISTORY_REPLY_CHARS)
                        )

                        else -> null
                    }
                }.takeLast(AssistantLimits.HISTORY_TURNS)
        val questionBytes = Json.encodeToString(question).encodeToByteArray().size
        while (history.isNotEmpty() && Json.encodeToString(history)
                .encodeToByteArray().size + questionBytes > AssistantLimits.PROMPT_BYTES
        ) {
            history = history.drop(1)
        }
        return AssistantTurnRequest(
            question = question,
            context = context,
            history = history,
            latestLocalSnapshot = latestContent?.historySnapshot(),
            evidence = evidence,
        )
    }
}
