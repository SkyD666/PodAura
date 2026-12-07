package com.skyd.podaura.nano.capabilities.downloads

import ai.koog.agents.core.tools.Tool
import ai.koog.serialization.typeToken
import com.skyd.podaura.nano.capabilities.downloads.model.DownloadRequestEvidence
import com.skyd.podaura.nano.capabilities.downloads.model.PendingDownloadSelection
import com.skyd.podaura.nano.capabilities.downloads.model.page
import com.skyd.podaura.nano.core.AssistantLimits
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable
internal data class DownloadHistoryPage(val turnId: Long? = null, val offset: Int = 0)

/** Read one user-authored message and a page of its outstanding options. */
internal class DownloadHistoryTool(
    private val evidence: DownloadRequestEvidence
) : Tool<DownloadHistoryPage, String>(
    argsType = typeToken<DownloadHistoryPage>(),
    resultType = typeToken<String>(),
    name = "read_download_history",
    description = "Read a user message and pending choices by turnId, or omit it to list pending turns. Continue with nextOffset.",
) {
    val messages = mutableMapOf<Long, String>()
    val pages = mutableMapOf<DownloadHistoryPage, PendingDownloadSelection>()

    override suspend fun execute(args: DownloadHistoryPage): String {
        val turnId = args.turnId
        if (args.offset < 0 || turnId != null && (turnId <= 0 || evidence.currentTurnId?.let { turnId > it } == true)) {
            return """{"error":"INVALID_HISTORY_REFERENCE"}"""
        }
        if (turnId == null) {
            val limit = AssistantLimits.RESULT_ITEMS
            evidence.loadPendingPage?.invoke(args.offset, limit)
            val turns = evidence.pendingSelections.asReversed().drop(args.offset)
            return buildJsonObject {
                put("pendingTurnIds", buildJsonArray {
                    turns.take(limit).forEach { add(JsonPrimitive(it.originTurnId)) }
                })
                if (turns.size > limit) put("nextOffset", args.offset + limit)
            }.toString()
        }
        val message = messages[turnId] ?: evidence.userMessage?.invoke(turnId)
        val batch = evidence.pendingSelections.singleOrNull { it.originTurnId == turnId }
        if (message == null && batch == null) return """{"error":"TURN_UNAVAILABLE"}"""
        if (message != null) messages[turnId] = message
        val page = buildJsonObject {
            put("turnId", turnId)
            if (message != null) put("userMessage", message)
            if (batch != null) {
                pages[args] = batch
                put(
                    "pending",
                    batch.page(
                        offset = args.offset,
                        limit = AssistantLimits.RESULT_ITEMS,
                        textLimit = AssistantLimits.INPUT_CHARS
                    )
                )
            }
        }
        return page.toString()
    }
}
