package com.skyd.podaura.nano.model.repository.conversation

import com.skyd.podaura.nano.core.AssistantConnection
import com.skyd.podaura.nano.core.AssistantConnectionResult
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.AssistantRunEvent
import com.skyd.podaura.nano.core.AssistantRuntime
import com.skyd.podaura.nano.core.AssistantTurnRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class ConversationModelRequestsTest {
    private class Runtime : AssistantRuntime {
        val release = CompletableDeferred<Unit>()
        var failure: AssistantError? = null
        var emitCompleted = true
        var emitResetBeforeFinal = false
        override val available = true

        override fun run(request: AssistantTurnRequest, connection: AssistantConnection) = flow {
            release.await()
            emit(AssistantRunEvent.Completed)
        }

        override fun continueFromReceipt(
            request: AssistantTurnRequest,
            receipt: JsonObject,
            compactReceipt: JsonObject?,
            connection: AssistantConnection,
        ) = flow {
            val error = failure
            if (error != null) {
                emit(AssistantRunEvent.Failed(error))
            } else {
                if (emitResetBeforeFinal) {
                    emit(AssistantRunEvent.ReplyDelta("transient "))
                    emit(AssistantRunEvent.ReplyReset)
                }
                emit(AssistantRunEvent.ReplyDelta(connection.modelId))
                if (emitCompleted) {
                    emit(AssistantRunEvent.Completed)
                }
            }
        }

        override suspend fun verify(connection: suspend () -> AssistantConnection) = AssistantConnectionResult(true)
    }

    private val continuation = AssistantTurnRequest(question = "Read")
    private val receipt = buildJsonObject {}

    @Test
    fun aContinuationWaitsForAnOrdinaryTurnToReleaseItsSlot() = runTest {
        val runtime = Runtime()
        val models = ConversationModelRequests(runtime = runtime, settings = conversationSettings())
        val connection = models.connect(models.currentProfile())
        val turns = List(AssistantLimits.GENERATIONS) {
            launch { models.run(request = continuation, connection = connection).collect() }
        }
        runCurrent()
        val reply = async {
            models.completeContinuation(connection = connection, data = receipt, continuation = continuation)
        }
        runCurrent()
        assertFalse(reply.isCompleted)
        turns.first().cancelAndJoin()
        assertEquals(connection.modelId, reply.await().text)
        runtime.release.complete(Unit)
        turns.joinAll()
    }

    @Test
    fun failedContinuationDoesNotProduceAReply() = runTest {
        val runtime = Runtime().apply { failure = AssistantError.NETWORK }
        val models = ConversationModelRequests(runtime = runtime, settings = conversationSettings())
        val connection = models.connect(models.currentProfile())
        val error = assertFailsWith<AssistantException> {
            models.completeContinuation(connection = connection, data = receipt, continuation = continuation)
        }
        assertEquals(AssistantError.NETWORK, error.error)
    }

    @Test
    fun incompleteContinuationThrowsStreamInterrupted() = runTest {
        val runtime = Runtime().apply { emitCompleted = false }
        val models = ConversationModelRequests(runtime = runtime, settings = conversationSettings())
        val connection = models.connect(models.currentProfile())
        val error = assertFailsWith<AssistantException> {
            models.completeContinuation(connection = connection, data = receipt, continuation = continuation)
        }
        assertEquals(AssistantError.STREAM_INTERRUPTED, error.error)
    }

    @Test
    fun replyResetClearsTransientContinuationText() = runTest {
        val runtime = Runtime().apply { emitResetBeforeFinal = true }
        val models = ConversationModelRequests(runtime = runtime, settings = conversationSettings())
        val connection = models.connect(models.currentProfile())
        val reply = models.completeContinuation(connection = connection, data = receipt, continuation = continuation)
        assertEquals(connection.modelId, reply.text)
    }
}
