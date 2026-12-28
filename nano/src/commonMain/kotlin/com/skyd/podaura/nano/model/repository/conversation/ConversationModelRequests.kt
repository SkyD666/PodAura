package com.skyd.podaura.nano.model.repository.conversation

import com.skyd.podaura.nano.core.AssistantConnection
import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.AssistantRunEvent
import com.skyd.podaura.nano.core.AssistantRuntime
import com.skyd.podaura.nano.core.AssistantTurnRequest
import com.skyd.podaura.nano.model.bean.conversation.AssistantReplySource
import com.skyd.podaura.nano.settings.AssistantSettings
import com.skyd.podaura.nano.settings.AssistantSettingsRepository
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlin.time.Duration.Companion.milliseconds

internal data class ContinuationResult(val text: String, val content: AssistantContent?)

internal class ConversationModelRequests(
    private val runtime: AssistantRuntime,
    private val settings: AssistantSettingsRepository,
) {
    private val slots = Semaphore(AssistantLimits.GENERATIONS)
    val available: Boolean get() = runtime.available

    suspend fun currentProfile() = settings.snapshot()

    suspend fun connect(profile: AssistantSettings): AssistantConnection {
        val configId =
            profile.configId ?: throw AssistantException(AssistantError.CONFIGURATION_REQUIRED)
        return settings.resolveConnection(configId = configId, expectedRevision = profile.revision)
    }

    fun run(request: AssistantTurnRequest, connection: AssistantConnection) = flow {
        slots.withPermit { emitAll(runtime.run(request = request, connection = connection)) }
    }

    suspend fun completeContinuation(
        connection: AssistantConnection,
        data: JsonObject,
        compactData: JsonObject? = null,
        continuation: AssistantTurnRequest,
    ): ContinuationResult = withTimeoutOrNull(connection.timeouts.turnMillis.milliseconds) {
        slots.withPermit {
            val answer = StringBuilder()
            var content: AssistantContent? = null
            var completed = false
            runtime.continueFromReceipt(
                request = continuation,
                receipt = data,
                compactReceipt = compactData,
                connection = connection,
            ).collect { event ->
                when (event) {
                    is AssistantRunEvent.ReplyDelta -> answer.append(event.text)
                    AssistantRunEvent.ReplyReset -> answer.clear()
                    is AssistantRunEvent.ContentReady -> content = event.content
                    AssistantRunEvent.Completed -> completed = true
                    is AssistantRunEvent.Failed -> throw AssistantException(event.error)

                    else -> Unit
                }
            }
            if (!completed) throw AssistantException(AssistantError.STREAM_INTERRUPTED)
            ContinuationResult(text = answer.toString(), content = content)
        }
    } ?: throw AssistantException(AssistantError.TIMEOUT)
}

internal fun AssistantSettings.replySource(connection: AssistantConnection) = AssistantReplySource(
    configId = checkNotNull(configId),
    profileName = name,
    revision = revision,
    baseUrl = connection.baseUrl,
    modelId = connection.modelId,
    protocol = connection.protocol.id,
    reasoningEffort = connection.reasoningEffort?.id,
)
