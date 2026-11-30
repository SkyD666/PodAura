package com.skyd.podaura.nano.core

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonObject

interface AssistantRuntime {
    val available: Boolean
    fun run(request: AssistantTurnRequest, connection: AssistantConnection): Flow<AssistantRunEvent>

    suspend fun complete(
        request: AssistantCompletionRequest,
        connection: AssistantConnection
    ): String = throw AssistantException(AssistantError.UNAVAILABLE)

    fun continueFromReceipt(
        request: AssistantTurnRequest,
        receipt: JsonObject,
        compactReceipt: JsonObject? = null,
        connection: AssistantConnection,
    ): Flow<AssistantRunEvent> = flow { throw AssistantException(AssistantError.UNAVAILABLE) }

    /** Uses the saved configuration and synthetic data; does not access application business data. */
    suspend fun verify(connection: suspend () -> AssistantConnection): AssistantConnectionResult
}
