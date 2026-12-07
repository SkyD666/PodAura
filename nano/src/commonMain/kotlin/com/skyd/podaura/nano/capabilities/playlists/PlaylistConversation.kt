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
import kotlinx.coroutines.CancellationException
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
            trackedEdit = edits::trackedEdit,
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

        private val actions = PlaylistActionHistory(tools = tools, recover = ::interrupted)

        suspend fun trackedEdit(call: PlaylistToolCall, resolve: suspend () -> PlaylistPlan) =
            actions.execute(call = call, resolve = resolve, apply = ::execute)

        suspend fun execute(plan: PlaylistPlan): PlaylistStep {
            val previous = latest?.let(actions::current)?.takeIf {
                it.phase == PlaylistPhase.FINISHED && it.confirmation == null
            }
            val marker = PlaylistCard(
                resultId = previous?.resultId ?: Uuid.random().toString(),
                facts = previous?.facts.orEmpty(),
                actions = previous?.actions.orEmpty() + listOfNotNull(plan.action?.copy(firstFact = previous?.facts.orEmpty().size)),
                pendingActionKey = plan.action?.key,
                phase = PlaylistPhase.APPLYING,
                usesTurnReply = true,
            )
            actions.save(marker)
            return finish(plan = plan, marker = marker, priorFacts = marker.facts)
        }

        suspend fun choose(choice: PlaylistChoice): PlaylistStep {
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
                actions.save(marker)
            } else {
                tools.save(slot, marker, origin.id) { current ->
                    current.selection(choice)?.consumed()
                        ?: throw AssistantException(AssistantError.STALE_INPUT)
                }
            }
            actions.remember(marker)
            pending.remove(choice.token)
            return finish(
                plan = selected.plan,
                marker = marker,
                priorFacts = if (origin == null) selected.card.facts else emptyList(),
            )
        }

        private suspend fun finish(
            plan: PlaylistPlan?,
            marker: PlaylistCard,
            priorFacts: List<JsonObject>
        ): PlaylistStep {
            val slot = checkNotNull(marker.resultId)
            fun record(card: PlaylistCard, facts: List<JsonObject>): PlaylistCard {
                val action = marker.actions.lastOrNull { it.key == plan?.action?.key }
                    ?: return card.copy(actions = marker.actions)
                val updated = action.copy(
                    facts = facts,
                    target = card.playlist,
                    candidates = card.lists,
                    articles = plan?.acceptedArticles(facts).orEmpty(),
                )
                return card.copy(
                    actions = marker.actions.map { if (it.key == action.key) updated else it },
                    pendingActionKey = action.key.takeIf { card.phase != PlaylistPhase.FINISHED },
                )
            }

            val result = if (plan == null) {
                marker
            } else {
                val outcome = operations.executePlan(plan) { checkpoint ->
                    val card = record(checkpoint, checkpoint.facts).copy(resultId = slot)
                    actions.save(
                        card.checkedCheckpoint(marker.facts).withConfirmationOrigin(turnId)
                    )
                }
                val prepared = resultCard(
                    outcome = record(outcome, outcome.facts).withPrior(marker.facts),
                    plan = plan,
                    marker = marker,
                ).withConfirmationOrigin(turnId)
                actions.save(prepared.playbackCheckpoint())
                prepared
            }.withConfirmationOrigin(turnId)
            val card = if (result.phase == PlaylistPhase.OPENING) {
                val played = operations.awaitPlayback(result)
                val playback = listOfNotNull(played.facts.lastOrNull())
                val step =
                    result.actions.lastOrNull { it.key == plan?.action?.key }?.facts.orEmpty()
                record(played, step + playback).also { actions.save(it) }
            } else result
            card.confirmation?.let { pending[it.token] = card }
            latest = card
            val recorded = card.actions.lastOrNull { it.key == plan?.action?.key }
            val facts = recorded?.facts ?: if (card.facts.take(priorFacts.size) == priorFacts) {
                card.facts.drop(priorFacts.size)
            } else {
                card.facts
            }
            return PlaylistStep(
                display = card,
                receipt = card.copy(facts = facts),
                articles = recorded?.articles ?: plan?.acceptedArticles(facts).orEmpty(),
                targetId = card.playlist?.id ?: plan?.id,
            )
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
                checkNotNull(card.confirmation).plan.result(PlaylistOutcome.CANCELLED)
                    .withPrior(prior)
            } else {
                val saved = prior.any { "chosenBy" !in it }
                PlaylistCard(
                    facts = prior,
                    phase = if (saved) PlaylistPhase.SAVED else PlaylistPhase.APPLYING
                )
            }
            return result.copy(
                resultId = slot,
                playlist = card.playlist,
                queue = card.queue,
                actions = if (origin == null) card.actions else emptyList(),
            )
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
        val pending = confirmation ?: return null
        if (pending.token != choice.token ||
            pending.originTurnId != choice.turn ||
            isConversationPreview
        ) {
            return null
        }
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
            put(
                PlaylistFactKey.OPERATION,
                last?.get(PlaylistFactKey.OPERATION) ?: JsonPrimitive(plan.operation.name)
            )
            val outcome = last?.get(PlaylistFactKey.OUTCOME)?.takeIf { result.confirmation == null }
            put(
                PlaylistFactKey.OUTCOME,
                outcome ?: JsonPrimitive(PlaylistOutcome.ACTION_TOO_LARGE.name)
            )
            put("detailsTruncated", true)
        }
        val facts = if (result.phase == PlaylistPhase.OPENING) {
            listOf(summary, buildJsonObject {
                put(PlaylistFactKey.OPERATION, PlaylistOperation.PLAY.name)
                put(PlaylistFactKey.OUTCOME, PlaylistOutcome.PLAYBACK_NOT_REQUESTED.name)
            })
        } else {
            listOf(summary)
        }
        return PlaylistCard(
            resultId = result.resultId,
            usesTurnReply = result.usesTurnReply,
            facts = facts,
            actions = result.actions,
            openLibrary = result.openLibrary,
        )
    }

    private fun AssistantSessionTurn.cardForResult(resultId: String): PlaylistCard? =
        content.allParts().filterIsInstance<PlaylistCard>().singleOrNull { it.resultId == resultId }

    private suspend fun interrupted(card: PlaylistCard): PlaylistCard {
        val action = card.actions.lastOrNull { it.key == card.pendingActionKey }
        if (action != null) {
            val create = action.operation == PlaylistOperation.CREATE
            var target = action.target
            var targetLookup: String? = null
            if (create && target == null && action.targetId != null) {
                try {
                    target = operations.createdPlaylist(action.targetId)
                    if (target == null) targetLookup = PlaylistOutcome.PLAYLIST_MISSING.name
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    targetLookup = PlaylistQueryError.READ_FAILED.name
                }
            }
            val prior = action.facts
            val facts = prior.toMutableList()
            if (create && prior.isEmpty()) {
                facts += buildJsonObject {
                    put(PlaylistFactKey.OPERATION, PlaylistOperation.CREATE.name)
                    put("targetId", action.targetId)
                    val outcome =
                        if (target == null) PlaylistOutcome.EDIT_OUTCOME_UNKNOWN else PlaylistOutcome.APPLIED
                    put(PlaylistFactKey.OUTCOME, outcome.name)
                    targetLookup?.let { put(PlaylistFactKey.TARGET_LOOKUP, it) }
                    put("detailsUnavailable", true)
                    if (target != null) put("created", true)
                }
            }
            if (!create || action.play && (target != null || prior.isNotEmpty())) {
                val playback = if (card.phase == PlaylistPhase.OPENING) {
                    PlaylistOutcome.PLAYBACK_OUTCOME_UNKNOWN
                } else {
                    PlaylistOutcome.PLAYBACK_NOT_REQUESTED
                }
                facts += card.facts.lastOrNull()?.takeIf {
                    it.playlistOperation == PlaylistOperation.PLAY && it.playlistOutcome == playback
                } ?: buildJsonObject {
                    put(PlaylistFactKey.OPERATION, PlaylistOperation.PLAY.name)
                    put("targetId", action.targetId)
                    put(PlaylistFactKey.OUTCOME, playback.name)
                }
            }
            val prefix = card.facts.take(action.firstFact)
            val updated = action.copy(
                facts = facts,
                target = target,
                recovery = if (facts.any { it.playlistOutcome?.isUnknown == true }) {
                    PlaylistRecovery.UNKNOWN
                } else {
                    PlaylistRecovery.CONFIRMED
                },
            )
            return card.copy(
                phase = PlaylistPhase.FINISHED,
                playlist = target,
                playback = null,
                replyError = AssistantError.STREAM_INTERRUPTED,
                facts = prefix + facts,
                actions = card.actions.map { if (it.key == action.key) updated else it },
                pendingActionKey = null,
            )
        }
        val outcome = when (card.phase) {
            PlaylistPhase.APPLYING -> PlaylistOutcome.EDIT_OUTCOME_UNKNOWN
            PlaylistPhase.SAVED -> PlaylistOutcome.PLAYBACK_NOT_REQUESTED
            PlaylistPhase.OPENING -> PlaylistOutcome.PLAYBACK_OUTCOME_UNKNOWN
            PlaylistPhase.FINISHED -> return card
        }
        val checkpoint = card.facts.lastOrNull()?.takeIf {
            card.phase == PlaylistPhase.OPENING && it.playlistOutcome == outcome
        }
        val receipt = checkpoint
            ?: buildJsonObject { put(PlaylistFactKey.OUTCOME, outcome.name) }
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
