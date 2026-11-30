package com.skyd.podaura.nano.capabilities.downloads

import ai.koog.agents.core.tools.Tool
import ai.koog.serialization.typeToken
import com.skyd.podaura.nano.capabilities.downloads.model.DownloadRequestEvidence
import com.skyd.podaura.nano.capabilities.downloads.model.PendingDownloadSelection
import com.skyd.podaura.nano.capabilities.downloads.model.page
import com.skyd.podaura.nano.core.AssistantLimits
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable
internal data class DownloadHistoryPage(val turnId: Long, val offset: Int = 0)

/** Read one user-authored message and a page of its outstanding options. */
internal class DownloadHistoryTool(
    private val evidence: DownloadRequestEvidence
) : Tool<DownloadHistoryPage, String>(
    argsType = typeToken<DownloadHistoryPage>(),
    resultType = typeToken<String>(),
    name = "read_download_history",
    description = "Read the original user message at turnId or page through its pending choices and scope clarifications. Use nextOffset for the next page.",
) {
    val messages = mutableMapOf<Long, String>()
    val pages = mutableMapOf<DownloadHistoryPage, PendingDownloadSelection>()

    override suspend fun execute(args: DownloadHistoryPage): String {
        if (args.turnId <= 0 || args.offset < 0 || evidence.currentTurnId?.let { args.turnId > it } == true) {
            return """{"error":"INVALID_HISTORY_REFERENCE"}"""
        }
        val batch = evidence.pendingSelections.singleOrNull { it.originTurnId == args.turnId }
        val message = messages[args.turnId] ?: evidence.userMessage?.invoke(args.turnId)
        if (message == null && batch == null) return """{"error":"TURN_UNAVAILABLE"}"""
        if (message != null) messages[args.turnId] = message
        val page = buildJsonObject {
            put("turnId", args.turnId)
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
