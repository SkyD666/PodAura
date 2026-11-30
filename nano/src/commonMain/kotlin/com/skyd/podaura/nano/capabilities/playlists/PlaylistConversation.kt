package com.skyd.podaura.nano.capabilities.playlists

import com.skyd.podaura.nano.core.AssistantAction
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.model.bean.allParts
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionTurn
import com.skyd.podaura.nano.model.bean.conversation.AssistantTurnStatus
import com.skyd.podaura.nano.model.bean.replacePart
import com.skyd.podaura.nano.model.repository.conversation.ConversationAccess
import com.skyd.podaura.nano.model.repository.conversation.ConversationCapability
import com.skyd.podaura.nano.model.repository.conversation.ConversationHistory
import com.skyd.podaura.nano.model.repository.conversation.ConversationToolTurn
import com.skyd.podaura.nano.model.repository.conversation.retrySavedReceipts
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.uuid.Uuid

internal class PlaylistConversation(
    private val operations: PlaylistOperations,
) : ConversationCapability {
    override suspend fun evidence(
        conversation: ConversationHistory,
        history: List<AssistantSessionTurn>,
        currentTurnId: Long,
        tools: ConversationToolTurn,
    ): PlaylistEvidence {
        val edits = ToolEdits(tools = tools, history = conversation, turnId = currentTurnId)
        return conversation.playlistEvidence(
            history = history,
            currentTurnId = currentTurnId,
            currentCards = tools.resumed.allParts().filterIsInstance<PlaylistCard>(),
            execute = edits::execute,
            choose = edits::choose,
        )
    }

    private inner class ToolEdits(
        val tools: ConversationToolTurn,
        val history: ConversationHistory,
        val turnId: Long,
    ) {
        private val pending = mutableMapOf<String, PlaylistCard>()
        private var latest: PlaylistCard? = null

        suspend fun execute(plan: PlaylistPlan): PlaylistCard {
            val previous = latest?.takeIf { it.confirmation == null }
            val marker = PlaylistCard(
                resultId = previous?.resultId ?: Uuid.random().toString(),
                facts = previous?.facts.orEmpty(),
                phase = PlaylistPhase.APPLYING,
                usesTurnReply = true,
            )
            tools.checkpoint(checkNotNull(marker.resultId), marker)
            return finish(plan, marker)
        }

        suspend fun choose(choice: PlaylistChoice): PlaylistCard {
            val origin = if (choice.turn == turnId) null else history.turn(choice.turn)
            val selected = if (choice.turn == turnId) {
                pending[choice.token]?.selection(choice)
            } else origin?.selection(choice)
            if (selected == null || selected.option == PlaylistDecision.CONFIRM && origin == null) {
                throw AssistantException(AssistantError.STALE_INPUT)
            }
            val marker = selected.marker().copy(usesTurnReply = true)
            val slot = checkNotNull(marker.resultId)
            if (origin == null) {
                tools.checkpoint(slot, marker)
            } else {
                tools.save(slot, marker, origin.id) { current ->
                    current.selection(choice)?.consumed()
                        ?: throw AssistantException(AssistantError.STALE_INPUT)
                }
            }
            pending.remove(choice.token)
            return finish(selected.plan, marker)
        }

        private suspend fun finish(plan: PlaylistPlan?, marker: PlaylistCard): PlaylistCard {
            val slot = checkNotNull(marker.resultId)
            val result = prepareCard(plan = plan, marker = marker) { checkpoint ->
                tools.checkpoint(slot, checkpoint)
                true
            } ?: throw AssistantException(AssistantError.CONVERSATION_STORAGE)
            val card = if (result.phase == PlaylistPhase.OPENING) {
                operations.awaitPlayback(result).also { tools.checkpoint(slot, it) }
            } else result
            card.confirmation?.let { pending[it.token] = card }
            latest = card
            return card
        }
    }

    override fun handles(action: AssistantAction) = action is RetryPlaylistReply

    private data class Selection(
        val origin: AssistantSessionTurn?,
        val card: PlaylistCard,
        val option: PlaylistDecision
    ) {
        val plan get() = checkNotNull(card.confirmation).plan.takeIf { option == PlaylistDecision.CONFIRM }

        fun consumed() = checkNotNull(origin).replacePart(
            card,
            card.copy(confirmation = null, resultId = null, replyError = null)
        )

        fun marker(): PlaylistCard {
            val prior = if (origin == null) card.facts else prior(origin)
            val slot = if (origin == null) checkNotNull(card.resultId) else Uuid.random().toString()
            val result = if (plan == null) {
                checkNotNull(card.confirmation).plan.result("cancelled").withPrior(prior)
            } else {
                val saved = prior.any { "chosenBy" !in it }
                PlaylistCard(
                    facts = prior,
                    phase = if (saved) PlaylistPhase.SAVED else PlaylistPhase.APPLYING
                )
            }
            return result.copy(resultId = slot, playlist = card.playlist, queue = card.queue)
        }

        private fun prior(origin: AssistantSessionTurn): List<JsonObject> {
            val completed = card.facts.dropLast(1).filterNot { "chosenBy" in it }
            return completed + buildJsonObject {
                put("chosenBy", "userReply")
                val previousChoice = card.facts.lastOrNull { "originalQuestion" in it }
                put(
                    "originalQuestion",
                    previousChoice?.get("originalQuestion")
                        ?: JsonPrimitive(origin.question.take(AssistantLimits.INPUT_CHARS))
                )
                put("action", option.name)
            }
        }
    }

    private fun PlaylistCard.selection(
        choice: PlaylistChoice,
        origin: AssistantSessionTurn? = null
    ): Selection? {
        if (confirmation?.token != choice.token || isConversationPreview) return null
        return Selection(origin = origin, card = this, option = choice.option)
    }

    private fun AssistantSessionTurn.selection(choice: PlaylistChoice): Selection? {
        if (status == AssistantTurnStatus.RUNNING) return null
        return content.allParts().filterIsInstance<PlaylistCard>()
            .firstNotNullOfOrNull { it.selection(choice, this) }
            ?.takeUnless { it.option == PlaylistDecision.CONFIRM && !it.card.hasAnswer(status == AssistantTurnStatus.COMPLETED) }
    }

    override suspend fun perform(conversation: ConversationAccess, action: AssistantAction) {
        if (action !is RetryPlaylistReply) return
        val turn = conversation.turn(action.turn) ?: return
        if (turn.status != AssistantTurnStatus.RUNNING &&
            turn.cardForResult(action.resultId) != null
        ) {
            val current = conversation.refresh(turn)
            conversation.retrySavedReceipts(current)
        }
    }

    private suspend fun prepareCard(
        plan: PlaylistPlan?,
        marker: PlaylistCard,
        save: suspend (PlaylistCard) -> Boolean,
    ): PlaylistCard? {
        if (plan == null) return marker
        val outcome = operations.prepare(plan) { checkpoint ->
            save(checkpoint.copy(resultId = marker.resultId).checkedCheckpoint(marker.facts))
        }
        val result =
            resultCard(outcome = outcome.withPrior(marker.facts), plan = plan, marker = marker)
        return result.takeIf { save(it.playbackCheckpoint()) }
    }

    private fun PlaylistCard.checkedCheckpoint(prior: List<JsonObject>): PlaylistCard {
        val checkpoint = playbackCheckpoint().withPrior(prior)
        if (checkpoint.retainedBytes > AssistantLimits.CONTENT_BYTES) {
            throw AssistantException(AssistantError.BUDGET_EXHAUSTED)
        }
        return checkpoint
    }

    private fun resultCard(
        outcome: PlaylistCard,
        plan: PlaylistPlan,
        marker: PlaylistCard
    ): PlaylistCard {
        val result = outcome.copy(
            resultId = marker.resultId ?: Uuid.random().toString(),
            usesTurnReply = marker.usesTurnReply,
            playlist = outcome.playlist ?: marker.playlist?.takeIf {
                marker.phase == PlaylistPhase.SAVED && plan.operation == PlaylistOperation.PLAY
            },
        )
        if (result.playbackCheckpoint().retainedBytes <= AssistantLimits.CONTENT_BYTES) return result
        val compact = result.copy(lists = emptyList(), media = emptyList())
        if (compact.playbackCheckpoint().retainedBytes <= AssistantLimits.CONTENT_BYTES) return compact

        val last = result.facts.lastOrNull()
        val summary = buildJsonObject {
            put("operation", last?.get("operation") ?: JsonPrimitive(plan.operation.name))
            put(
                "outcome",
                if (result.confirmation != null) JsonPrimitive("actionTooLarge")
                else last?.get("outcome") ?: JsonPrimitive("actionTooLarge")
            )
            put("detailsTruncated", true)
        }
        val facts = if (result.phase == PlaylistPhase.OPENING) {
            listOf(summary, buildJsonObject {
                put("operation", PlaylistOperation.PLAY.name)
                put("outcome", "playbackNotRequested")
            })
        } else {
            listOf(summary)
        }
        return PlaylistCard(
            resultId = result.resultId,
            usesTurnReply = result.usesTurnReply,
            facts = facts,
            openLibrary = result.openLibrary,
        )
    }

    private fun AssistantSessionTurn.cardForResult(resultId: String): PlaylistCard? =
        content.allParts().filterIsInstance<PlaylistCard>().singleOrNull { it.resultId == resultId }

    private fun interrupted(card: PlaylistCard): PlaylistCard {
        val outcome = when (card.phase) {
            PlaylistPhase.APPLYING -> "editOutcomeUnknown"
            PlaylistPhase.SAVED -> "playbackNotRequested"
            PlaylistPhase.OPENING -> "playbackOutcomeUnknown"
            PlaylistPhase.FINISHED -> return card
        }
        val checkpoint = card.facts.lastOrNull()?.takeIf {
            card.phase == PlaylistPhase.OPENING && it["outcome"] == JsonPrimitive(outcome)
        }
        val receipt = checkpoint
            ?: buildJsonObject { put("outcome", outcome) }
        return card.copy(
            text = "",
            phase = PlaylistPhase.FINISHED,
            playback = null,
            resultId = card.resultId ?: Uuid.random().toString(),
            replyError = AssistantError.STREAM_INTERRUPTED,
            facts = (if (checkpoint == null) card.facts else card.facts.dropLast(1)) + receipt,
        )
    }

    override suspend fun restore(
        conversation: ConversationAccess,
        turn: AssistantSessionTurn
    ): AssistantSessionTurn {
        if (turn.status == AssistantTurnStatus.RUNNING) return turn
        var recovered = turn
        for (card in turn.content.allParts().filterIsInstance<PlaylistCard>()) {
            if (card.phase == PlaylistPhase.FINISHED) {
                if (card.replyError != null && card.usesTurnReply && turn.status == AssistantTurnStatus.COMPLETED) {
                    recovered = recovered.replacePart(card, card.copy(replyError = null))
                    continue
                }
                if (card.resultId == null || card.hasAnswer(turn.status == AssistantTurnStatus.COMPLETED) || card.replyError != null) continue
            }
            val full = if (card.isConversationPreview) {
                val id = card.resultId ?: continue
                conversation.turn(turn.id)?.cardForResult(id) ?: continue
            } else card
            val restored = when {
                full.phase != PlaylistPhase.FINISHED -> interrupted(full)
                full.text.isBlank() && full.replyError == null -> full.copy(
                    replyError = turn.error as? AssistantError ?: AssistantError.STREAM_INTERRUPTED
                )

                else -> full
            }
            recovered = recovered.replacePart(card, restored)
        }
        return recovered
    }
}
