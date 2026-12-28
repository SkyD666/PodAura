package com.skyd.podaura.nano.runtime

import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.AssistantPhase
import com.skyd.podaura.nano.core.AssistantRunEvent
import com.skyd.podaura.nano.core.AssistantTimeouts
import com.skyd.podaura.nano.core.AssistantTurnRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds

/**
 * Shared request checks, timeout and final events for any capability.
 * The block sends progress, content and reply text; this function sends Completed or Failed.
 */
internal fun assistantRunEvents(
    request: AssistantTurnRequest,
    timeouts: AssistantTimeouts = AssistantTimeouts.STANDARD,
    execute: suspend (event: suspend (AssistantRunEvent) -> Unit) -> Unit,
): Flow<AssistantRunEvent> = channelFlow {
    var contentPublished = false
    var replyPublished = false
    fun hasPublished() = contentPublished || replyPublished
    try {
        send(AssistantRunEvent.Progress(AssistantPhase.PREPARING))
        val finished = withTimeoutOrNull(timeouts.turnMillis.milliseconds) {
            if (request.question.isBlank() || request.question.length > AssistantLimits.INPUT_CHARS) {
                throw AssistantException(AssistantError.INVALID_OUTPUT)
            }
            execute { event ->
                when (event) {
                    is AssistantRunEvent.ContentReady -> contentPublished = true
                    is AssistantRunEvent.ReplyDelta -> if (event.text.isNotEmpty()) replyPublished = true
                    AssistantRunEvent.ReplyReset -> replyPublished = false
                    else -> Unit
                }
                send(event)
            }
            true
        }
        if (finished != true) {
            throw AssistantException(
                if (hasPublished()) AssistantError.STREAM_INTERRUPTED else AssistantError.TIMEOUT,
            )
        }
        send(AssistantRunEvent.Completed)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        currentCoroutineContext().ensureActive()
        send(
            AssistantRunEvent.Failed(
                if (hasPublished()) AssistantError.STREAM_INTERRUPTED else failure.assistantError(),
            )
        )
    }
}
