package com.skyd.podaura.nano.capabilities.downloads.model

import com.skyd.podaura.nano.capabilities.downloads.selection.ValidatedDownloadPlan
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.AssistantRequestEvidence
import com.skyd.podaura.nano.core.AssistantTurnRequest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class DownloadRequestEvidence(
    val pendingSelections: List<PendingDownloadSelection> = emptyList(),
    val loadPendingPage: (suspend (offset: Int, limit: Int) -> Unit)? = null,
    val findPending: (suspend (ids: Set<String>) -> Unit)? = null,
    val currentTurnId: Long? = null,
    val userMessage: (suspend (Long) -> String?)? = null,
    /** Real subscription URLs stay local. The model receives titles and temporary IDs. */
    val localFeeds: List<DownloadFeedReference> = emptyList(),
    /** Original batch of the immediately preceding download message, if there is one. */
    val latestMessageId: Long? = null,
    val resumed: List<DownloadContent> = emptyList(),
    val submit: (suspend (ValidatedDownloadPlan) -> DownloadContent)? = null,
) : AssistantRequestEvidence

data class PendingDownloadSelection(
    val originTurnId: Long,
    val choices: List<DownloadChoice>,
    val scopeClarifications: List<DownloadScopeClarification> = emptyList(),
)

private val emptyDownloadEvidence = DownloadRequestEvidence()

internal val AssistantTurnRequest.downloadEvidence: DownloadRequestEvidence
    get() = evidence.filterIsInstance<DownloadRequestEvidence>().singleOrNull()
        ?: emptyDownloadEvidence

internal fun PendingDownloadSelection.page(offset: Int, limit: Int, textLimit: Int): JsonObject {
    val labelLimit = textLimit.coerceIn(24, 150)
    val clauseLimit = textLimit.coerceIn(24, AssistantLimits.INPUT_CHARS)
    val entries = sequence {
        for (scope in scopeClarifications) {
            yield(buildJsonObject {
                put("scopeClarificationId", scope.id)
                put("field", scope.field.name)
                put("originalRequest", scope.originalClause.take(clauseLimit))
                if (scope.feed != null) put("feedId", "scope-${scope.id}")
                if (scope.excludedClauses.isNotEmpty()) {
                    put(
                        "excludedClauses",
                        buildJsonArray {
                            scope.excludedClauses.forEach {
                                add(JsonPrimitive(it.take(clauseLimit)))
                            }
                        }
                    )
                }
                scope.requestDate?.let { put("requestDate", it) }
            })
        }
        for (choice in choices) {
            for (option in choice.options) {
                yield(buildJsonObject {
                    put("choiceId", choice.id)
                    put("choiceTitle", choice.title.take(labelLimit))
                    put("optionId", option.id)
                    put("title", option.title.take(labelLimit))
                })
            }
        }
    }.drop(offset).take(limit + 1).toList()
    return buildJsonObject {
        put("turnId", originTurnId)
        put("entries", buildJsonArray { entries.take(limit).forEach(::add) })
        if (entries.size > limit) {
            put("nextOffset", offset + limit)
        }
    }
}
