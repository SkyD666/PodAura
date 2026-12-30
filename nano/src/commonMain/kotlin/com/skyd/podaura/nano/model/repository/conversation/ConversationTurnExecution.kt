package com.skyd.podaura.nano.model.repository.conversation

import com.skyd.podaura.nano.core.AssistantAnswerKind
import com.skyd.podaura.nano.core.AssistantConnection
import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.AssistantRunEvent
import com.skyd.podaura.nano.core.AssistantTurnRequest
import com.skyd.podaura.nano.model.bean.AssistantReplyContent
import com.skyd.podaura.nano.model.bean.SavedToolContent
import com.skyd.podaura.nano.model.bean.allParts
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionTurn
import com.skyd.podaura.nano.model.bean.conversation.AssistantTurnStatus
import com.skyd.podaura.nano.model.bean.fitStoredSize
import com.skyd.podaura.nano.model.bean.parts
import com.skyd.podaura.nano.model.bean.withSavedResults
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlin.time.Duration.Companion.milliseconds

/** Builds and runs a model request for one turn. The repository owns admission and durable writes. */
internal class ConversationTurnExecution(
    private val modelRequests: ConversationModelRequests,
    private val capabilities: List<ConversationCapability>,
) {
    suspend fun stream(
        access: ConversationHistory,
        generation: ConversationGeneration,
        turn: AssistantSessionTurn,
        tools: ConversationToolTurn,
        connection: AssistantConnection,
        receive: suspend (AssistantRunEvent) -> Boolean,
    ): Boolean {
        val request = request(
            access = access,
            generation = generation,
            turn = turn,
            history = access.recentTurns(
                limit = AssistantLimits.HISTORY_TURNS + 1,
                throughTurnId = turn.id
            ),
            tools = tools,
        )
        currentCoroutineContext().ensureActive()
        return withTimeoutOrNull(connection.timeouts.turnMillis.milliseconds) {
            modelRequests.run(request = request, connection = connection).takeWhile(receive)
                .collect()
            true
        } ?: false
    }

    suspend fun resume(
        access: ConversationAccess,
        turn: AssistantSessionTurn,
        data: JsonObject,
        compactData: JsonObject,
        save: suspend (AssistantSessionTurn) -> Unit,
    ) {
        try {
            val profile = modelRequests.currentProfile()
            val connection = modelRequests.connect(profile)
            val tools = resumedTools(access = access, turn = turn)
            val request = request(
                access = access,
                generation = ConversationGeneration(),
                turn = turn,
                history = access.recentTurns(
                    limit = AssistantLimits.HISTORY_TURNS,
                    throughTurnId = turn.id - 1
                ),
                tools = tools,
            )
            val (answer, content) = modelRequests.completeContinuation(
                connection = connection,
                data = data,
                compactData = compactData,
                continuation = request,
            )
            access.write {
                val current =
                    access.turn(turn.id)?.takeIf { it.status == turn.status } ?: return@write
                if (answer.length > AssistantLimits.REPLY_CHARS) throw AssistantException(
                    AssistantError.INVALID_OUTPUT
                )
                val answered = current.copy(
                    content = (content?.withSavedResults(
                        current.content.allParts().filterIsInstance<SavedToolContent>()
                    ) ?: current.content)?.fitStoredSize(),
                    reply = answer,
                    source = profile.replySource(connection),
                    status = AssistantTurnStatus.COMPLETED,
                    error = null,
                    rawError = null,
                )
                save(capabilities.fold(answered) { value, capability ->
                    capability.restore(access, value)
                })
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            access.reject((failure as? AssistantException)?.error ?: AssistantError.NETWORK)
        }
    }

    private suspend fun request(
        access: ConversationHistory,
        generation: ConversationGeneration,
        turn: AssistantSessionTurn,
        history: List<AssistantSessionTurn>,
        tools: ConversationToolTurn,
    ): AssistantTurnRequest = generation.request(
        turns = history,
        question = turn.question,
        context = turn.context,
        evidence = capabilities.mapNotNull {
            it.evidence(
                conversation = access,
                history = history,
                currentTurnId = turn.id,
                tools = tools
            )
        },
    )

    private suspend fun resumedTools(
        access: ConversationAccess,
        turn: AssistantSessionTurn
    ): ConversationToolTurn {
        suspend fun currentTurn() = access.turn(turn.id)?.takeIf { it.status == turn.status }
            ?: throw AssistantException(AssistantError.STALE_INPUT)

        val resumed = currentTurn().content ?: throw AssistantException(AssistantError.STALE_INPUT)
        val saved = mutableMapOf<String, AssistantContent>()
        for (part in resumed.allParts().filterIsInstance<SavedToolContent>()) {
            part.toolSlot?.let { saved[it] = part }
        }
        return ConversationToolTurn(
            conversationId = access.id,
            resumed = resumed
        ) { slot, content, origin, update ->
            access.write {
                val earlier = origin?.let {
                    access.turn(it)?.let(update)
                        ?: throw AssistantException(AssistantError.STALE_INPUT)
                }
                val live = currentTurn()
                val current = earlier?.takeIf { it.id == turn.id } ?: live
                val previous = saved[slot]
                if (previous != null && previous !in current.content.allParts()) {
                    throw AssistantException(AssistantError.STALE_INPUT)
                }
                val reply = when (val value = current.content) {
                    is AssistantReplyContent -> value.copy(
                        savedResults = value.savedResults.filterNot { it == previous } + content
                    )

                    else -> AssistantReplyContent(
                        parts = value.parts(),
                        kind = AssistantAnswerKind.RESULTS,
                        text = "",
                        savedResults = listOf(content),
                    )
                }.fitStoredSize() as AssistantReplyContent
                reply.requireStoredSize()
                val changed = listOfNotNull(
                    earlier?.takeIf { it.id != turn.id },
                    current.copy(content = reply)
                )
                if (!access.updateTurns(changed)) {
                    throw AssistantException(AssistantError.CONVERSATION_STORAGE)
                }
                for (part in reply.allParts().filterIsInstance<SavedToolContent>()) {
                    part.toolSlot?.let { saved[it] = part }
                }
                saved[slot] = reply.savedResults.last()
            }
        }
    }
}
