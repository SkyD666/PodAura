package com.skyd.podaura.nano.capabilities.playlists

import com.skyd.podaura.api.model.bean.playlist.Playlist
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

        private suspend fun saveCheckpoint(card: PlaylistCard) {
            tools.checkpoint(slot = checkNotNull(card.resultId), content = card)
            latest = card
        }

        suspend fun execute(command: PlaylistCommand): PlaylistStep {
            val previous = latest?.takeIf {
                it.phase == PlaylistPhase.FINISHED && it.confirmation == null
            }
            val create = command as? PlaylistCommand.Create
            val marker = PlaylistCard(
                resultId = previous?.resultId ?: Uuid.random().toString(),
                facts = previous?.facts.orEmpty(),
                phase = PlaylistPhase.APPLYING,
                pendingCreateId = create?.id,
                pendingPlay = create?.play == true,
                usesTurnReply = true,
            )
            saveCheckpoint(marker)
            return finish(
                operation = command.operation,
                command = command,
                removal = null,
                marker = marker,
                priorFacts = marker.facts,
            )
        }

        suspend fun choose(choice: PlaylistChoice): PlaylistStep {
            val origin = if (choice.turn == turnId) null else history.turn(choice.turn)
            val selected = if (choice.turn == turnId) {
                pending[choice.token]?.selection(choice)
            } else {
                origin?.selection(choice)
            }
            if (selected == null || (selected.option == PlaylistDecision.CONFIRM && origin == null)) {
                throw AssistantException(AssistantError.STALE_INPUT)
            }
            val marker = selected.marker().copy(usesTurnReply = true)
            val slot = checkNotNull(marker.resultId)
            if (origin == null) {
                saveCheckpoint(marker)
            } else {
                tools.save(slot, marker, origin.id) { current ->
                    current.selection(choice)?.consumed()
                        ?: throw AssistantException(AssistantError.STALE_INPUT)
                }
                latest = marker
            }
            pending.remove(choice.token)
            val priorFacts = if (origin == null) selected.card.facts else emptyList()
            val plan = selected.plan ?: return buildStep(card = marker, priorFacts = priorFacts)
            return finish(
                operation = plan.operation,
                command = null,
                removal = plan,
                marker = marker,
                priorFacts = priorFacts,
            )
        }

        private suspend fun finish(
            operation: PlaylistOperation,
            command: PlaylistCommand?,
            removal: PlaylistRemovalPlan?,
            marker: PlaylistCard,
            priorFacts: List<JsonObject>,
        ): PlaylistStep {
            val slot = checkNotNull(marker.resultId)
            var fullLists = emptyList<Playlist>()
            val result = try {
                val outcome = if (command != null) {
                    operations.execute(command) { checkpoint ->
                        saveCheckpoint(
                            checkpoint.copy(
                                resultId = slot,
                                usesTurnReply = marker.usesTurnReply,
                                pendingCreateId = null,
                                pendingPlay = false,
                            ).checkedCheckpoint(marker.facts).withConfirmationOrigin(turnId)
                        )
                    }
                } else {
                    operations.executeRemoval(checkNotNull(removal))
                }
                fullLists = outcome.lists
                val prepared = resultCard(
                    outcome = outcome.withPrior(marker.facts),
                    operation = operation,
                    marker = marker,
                ).withConfirmationOrigin(turnId)
                saveCheckpoint(prepared.playbackCheckpoint())
                prepared
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: AssistantException) {
                throw failure
            } catch (_: Exception) {
                interrupted(latest ?: marker).copy(replyError = null).also { saveCheckpoint(it) }
            }
            val card = if (result.phase == PlaylistPhase.OPENING) {
                try {
                    operations.awaitPlayback(result).also { saveCheckpoint(it) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: AssistantException) {
                    throw failure
                } catch (_: Exception) {
                    interrupted(latest ?: result).copy(replyError = null).also { saveCheckpoint(it) }
                }
            } else {
                result
            }
            card.confirmation?.let { pending[it.token] = card }
            latest = card
            return buildStep(
                card = card,
                priorFacts = priorFacts,
                fullLists = fullLists,
                command = command,
                removal = removal,
            )
        }

        private fun buildStep(
            card: PlaylistCard,
            priorFacts: List<JsonObject>,
            fullLists: List<Playlist> = emptyList(),
            command: PlaylistCommand? = null,
            removal: PlaylistRemovalPlan? = null,
        ): PlaylistStep {
            val stepFacts = if (card.facts.take(priorFacts.size) == priorFacts) {
                card.facts.drop(priorFacts.size)
            } else {
                card.facts
            }
            val targetId = card.playlist?.id
                ?: (command as? PlaylistCommand.Create)?.id
                ?: removal?.id
            return PlaylistStep(
                display = card,
                receipt = card.copy(
                    facts = stepFacts,
                    lists = if (fullLists.size > card.lists.size) fullLists else card.lists,
                ),
                articles = command?.acceptedArticles(stepFacts).orEmpty(),
                targetId = targetId,
            )
        }
    }

    override fun handles(action: AssistantAction) = action is RetryPlaylistReply

    private data class Selection(
        val origin: AssistantSessionTurn?,
        val card: PlaylistCard,
        val option: PlaylistDecision,
    ) {
        val plan get() = checkNotNull(card.confirmation).plan.takeIf { option == PlaylistDecision.CONFIRM }

        fun consumed() = checkNotNull(origin).replacePart(
            card,
            card.copy(confirmation = null, resultId = null, replyError = null),
        )

        fun marker(): PlaylistCard {
            val prior = if (origin == null) card.facts else prior(origin)
            val slot = if (origin == null) checkNotNull(card.resultId) else Uuid.random().toString()
            val result = if (plan == null) {
                val removal = checkNotNull(card.confirmation).plan
                playlistResult(
                    operation = removal.operation,
                    outcome = PlaylistOutcome.CANCELLED,
                    targetName = removal.targetName,
                    queueTarget = removal.queueTarget,
                ).withPrior(prior)
            } else {
                PlaylistCard(
                    facts = prior,
                    phase = PlaylistPhase.APPLYING,
                )
            }
            return result.copy(
                resultId = slot,
                playlist = card.playlist,
                queue = card.queue,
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
                        ?: JsonPrimitive(origin.question.take(AssistantLimits.INPUT_CHARS)),
                )
                put("action", option.name)
            }
        }
    }

    private fun PlaylistCard.selection(
        choice: PlaylistChoice,
        origin: AssistantSessionTurn? = null,
    ): Selection? {
        val pending = confirmation ?: return null
        if (pending.token != choice.token || pending.originTurnId != choice.turn) {
            return null
        }
        return Selection(origin = origin, card = this, option = choice.option)
    }

    private fun AssistantSessionTurn.selection(choice: PlaylistChoice): Selection? {
        if (status == AssistantTurnStatus.RUNNING) return null
        return content.allParts().filterIsInstance<PlaylistCard>()
            .firstNotNullOfOrNull { it.selection(choice, this) }
            ?.takeUnless {
                it.option == PlaylistDecision.CONFIRM &&
                        !it.card.hasAnswer(status == AssistantTurnStatus.COMPLETED)
            }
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
        operation: PlaylistOperation,
        marker: PlaylistCard,
    ): PlaylistCard {
        val bounded = if (outcome.listingSize > 0) {
            outcome.boundedPreview()
        } else {
            outcome
        }
        val result = bounded.copy(
            resultId = marker.resultId ?: Uuid.random().toString(),
            usesTurnReply = marker.usesTurnReply,
            pendingCreateId = null,
            pendingPlay = false,
        )
        if (result.playbackCheckpoint().retainedBytes <= AssistantLimits.CONTENT_BYTES) return result
        val compact = result.copy(lists = emptyList(), media = emptyList())
        if (compact.playbackCheckpoint().retainedBytes <= AssistantLimits.CONTENT_BYTES) return compact

        val last = result.facts.lastOrNull()
        val summary = buildJsonObject {
            put(
                PlaylistFactKey.OPERATION,
                last?.get(PlaylistFactKey.OPERATION) ?: JsonPrimitive(operation.name),
            )
            val finalOutcome =
                last?.get(PlaylistFactKey.OUTCOME)?.takeIf { result.confirmation == null }
            put(
                PlaylistFactKey.OUTCOME,
                finalOutcome ?: JsonPrimitive(PlaylistOutcome.ACTION_TOO_LARGE.name),
            )
            put("detailsTruncated", true)
        }
        val facts = if (result.phase == PlaylistPhase.OPENING) {
            listOf(
                summary,
                buildJsonObject {
                    put(PlaylistFactKey.OPERATION, PlaylistOperation.PLAY.name)
                    put(PlaylistFactKey.OUTCOME, PlaylistOutcome.PLAYBACK_NOT_REQUESTED.name)
                },
            )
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

    private suspend fun interrupted(card: PlaylistCard): PlaylistCard {
        val createId = card.pendingCreateId
        if (createId != null && card.phase == PlaylistPhase.APPLYING) {
            var targetLookup: String? = null
            val target = try {
                operations.createdPlaylist(createId).also {
                    if (it == null) targetLookup = PlaylistOutcome.PLAYLIST_MISSING.name
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                targetLookup = PlaylistQueryError.READ_FAILED.name
                null
            }
            val addedFacts = mutableListOf(
                buildJsonObject {
                    put(PlaylistFactKey.OPERATION, PlaylistOperation.CREATE.name)
                    put("targetId", createId)
                    put(
                        PlaylistFactKey.OUTCOME,
                        if (target == null) PlaylistOutcome.EDIT_OUTCOME_UNKNOWN.name else PlaylistOutcome.APPLIED.name,
                    )
                    targetLookup?.let { put(PlaylistFactKey.TARGET_LOOKUP, it) }
                    put("detailsUnavailable", true)
                    if (target != null) put("created", true)
                }
            )
            if (card.pendingPlay && target != null) {
                addedFacts += buildJsonObject {
                    put(PlaylistFactKey.OPERATION, PlaylistOperation.PLAY.name)
                    put("targetId", createId)
                    put(PlaylistFactKey.OUTCOME, PlaylistOutcome.PLAYBACK_NOT_REQUESTED.name)
                }
            }
            return card.copy(
                text = "",
                phase = PlaylistPhase.FINISHED,
                pendingCreateId = null,
                pendingPlay = false,
                playlist = target,
                playback = null,
                resultId = card.resultId ?: Uuid.random().toString(),
                replyError = AssistantError.STREAM_INTERRUPTED,
                facts = card.facts + addedFacts,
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
        val receipt = checkpoint ?: buildJsonObject { put(PlaylistFactKey.OUTCOME, outcome.name) }
        return card.copy(
            text = "",
            phase = PlaylistPhase.FINISHED,
            pendingCreateId = null,
            pendingPlay = false,
            playback = null,
            resultId = card.resultId ?: Uuid.random().toString(),
            replyError = AssistantError.STREAM_INTERRUPTED,
            facts = (if (checkpoint == null) card.facts else card.facts.dropLast(1)) + receipt,
        )
    }

    override suspend fun restore(
        conversation: ConversationAccess,
        turn: AssistantSessionTurn,
    ): AssistantSessionTurn {
        if (turn.status == AssistantTurnStatus.RUNNING) return turn
        var recovered = turn
        for (card in turn.content.allParts().filterIsInstance<PlaylistCard>()) {
            if (card.phase == PlaylistPhase.FINISHED) {
                if (card.replyError != null && card.usesTurnReply && turn.status == AssistantTurnStatus.COMPLETED) {
                    recovered = recovered.replacePart(card, card.copy(replyError = null))
                    continue
                }
                if (card.resultId == null ||
                    card.hasAnswer(turn.status == AssistantTurnStatus.COMPLETED) ||
                    card.replyError != null
                ) {
                    continue
                }
            }
            val restored = when {
                card.phase != PlaylistPhase.FINISHED -> interrupted(card)
                card.text.isBlank() && card.replyError == null -> card.copy(
                    replyError = turn.error as? AssistantError ?: AssistantError.STREAM_INTERRUPTED,
                )

                else -> card
            }
            recovered = recovered.replacePart(card, restored)
        }
        return recovered
    }
}
