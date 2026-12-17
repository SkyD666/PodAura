package com.skyd.podaura.nano.capabilities.downloads.model

import com.skyd.podaura.api.model.bean.download.DownloadReceipt
import com.skyd.podaura.nano.capabilities.toModelFeedText
import com.skyd.podaura.nano.core.AssistantHistorySnapshot
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.model.bean.SavedToolContent
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

@Serializable
internal data class DownloadContent(
    val preparing: Boolean = false,
    val originTurnId: Long? = null,
    val choices: List<DownloadChoice> = emptyList(),
    val issues: List<DownloadIssue> = emptyList(),
    val submissions: List<DownloadSubmission> = emptyList(),
    val resolvedLocally: Set<String> = emptySet(),
    val choicesAddedToOrigin: Boolean = false,
) : SavedToolContent {
    override val toolSlot get() = originTurnId?.let { "downloads-$it" } ?: "downloads"

    private val resolvedIds: Set<String>
        get() = submissions
            .filter { it.receipt?.limitExceeded != true }
            .flatMapTo(resolvedLocally.toMutableSet()) { it.choiceIds }

    val availableChoices: List<DownloadChoice>
        get() {
            val taken = resolvedIds
            return choices.filter { it.id !in taken }
        }

    val visibleIssues: List<DownloadIssue>
        get() {
            val taken = resolvedIds
            return issues.filter { it.scopeClarification?.id !in taken }
        }

    val availableScopeClarifications: List<DownloadScopeClarification>
        get() = visibleIssues.mapNotNull { it.scopeClarification }

    val availablePendingIds: Set<String>
        get() = (availableChoices.map { it.id } + availableScopeClarifications.map { it.id }).toSet()

    fun receipt(currentTurnId: Long?, earlier: List<PendingDownloadSelection> = emptyList()) =
        buildJsonObject {
            when (submissions.size) {
                0 -> Unit
                1 -> submissions.single().result().forEach { (key, value) -> put(key, value) }
                else -> put("submissions", JsonArray(submissions.map { it.result() }))
            }
            put("issues", buildJsonArray {
                visibleIssues.forEach { issue ->
                    add(buildJsonObject {
                        put("kind", issue.kind.name)
                        // Older pending cards stored the original feed title in the issue too.
                        put(
                            "title",
                            issue.scopeClarification?.feed?.title?.toModelFeedText() ?: issue.title
                        )
                    })
                }
            })
            val origin = originTurnId ?: currentTurnId
            val pending = if (origin != null && availablePendingIds.isNotEmpty()) {
                PendingDownloadSelection(
                    originTurnId = origin,
                    choices = availableChoices,
                    scopeClarifications = availableScopeClarifications
                )
            } else if (choicesAddedToOrigin || originTurnId != null) {
                earlier.singleOrNull { it.originTurnId == origin }
            } else {
                null
            }
            if (pending != null) {
                put(
                    "pending",
                    pending.page(offset = 0, limit = AssistantLimits.RESULT_ITEMS, textLimit = 150)
                )
            } else if (choicesAddedToOrigin && origin != null) {
                put("pending", buildJsonObject { put("turnId", origin) })
            }
        }

    override fun savedToolReceipt(turnId: Long, compact: Boolean): JsonObject? {
        if (submissions.isEmpty() && visibleIssues.isEmpty() && availablePendingIds.isEmpty() && !choicesAddedToOrigin) return null
        val data = receipt(currentTurnId = turnId)
        return if (compact) data.compactDownloadReceipt() else data
    }

    override val retainedBytes: Int get() = DownloadHistoryCodec.retainedBytes(this)
    override val keepsPreviousLocalSnapshot: Boolean get() = true

    override fun historySnapshot() = AssistantHistorySnapshot(
        capabilityId = DownloadHistoryCodec.capabilityId,
        summary = "Download request. Pending choices or clarifications: ${availablePendingIds.size}. " +
                "Added: ${submissions.sumOf { it.receipt?.added ?: 0 }}. " +
                "Already queued: ${submissions.sumOf { it.receipt?.existing ?: 0 }}. " +
                "Failed: ${submissions.sumOf { it.receipt?.failed ?: 0 }}. " +
                "Submissions without a final receipt: ${submissions.count { it.receipt == null }}.",
        payload = "",
    )
}

internal fun DownloadContent.merge(other: DownloadContent) = copy(
    choices = choices + other.choices,
    issues = issues + other.issues,
    submissions = submissions + other.submissions,
    resolvedLocally = resolvedLocally + other.resolvedLocally,
    choicesAddedToOrigin = choicesAddedToOrigin || other.choicesAddedToOrigin,
)

@Serializable
internal data class DownloadSubmission(
    val id: String,
    val messageId: Long,
    val requestedCount: Int,
    val choiceIds: Set<String> = emptySet(),
    val receipt: DownloadOutcome? = null,
    val state: DownloadSubmissionState = DownloadSubmissionState.SUBMITTING,
    val labelsByKey: Map<String, DownloadTargetLabel> = emptyMap(),
) {
    fun result() = buildJsonObject {
        put("state", state.name)
        receipt?.let { put("receipt", Json.encodeToJsonElement(it)) }
    }
}

internal fun JsonObject.compactDownloadReceipt(): JsonObject {
    fun compactSubmission(item: JsonObject) = JsonObject(item.mapValues { (key, value) ->
        if (key == "receipt" && value is JsonObject) JsonObject(value - "items") else value
    })
    return JsonObject(compactSubmission(this).mapValues { (key, value) ->
        when (key) {
            "submissions" if value is JsonArray -> JsonArray(value.map { compactSubmission(it.jsonObject) })
            "pending" if value is JsonObject -> {
                val entries = value["entries"] as? JsonArray ?: return@mapValues value
                val sample =
                    entries.firstOrNull()?.jsonObject?.let { JsonObject(it - "excludedClauses") }
                JsonObject(value + buildJsonObject {
                    put("entries", JsonArray(listOfNotNull(sample)))
                    if (entries.size > 1) put("nextOffset", 1)
                })
            }

            else -> value
        }
    })
}

@Serializable
internal enum class DownloadSubmissionState { SUBMITTING, FINISHED, INTERRUPTED, FAILED }

@Serializable
internal data class DownloadTargetLabel(val articleId: String?, val fileName: String)

@Serializable
internal data class DownloadOutcome(
    val added: Int,
    val existing: Int,
    val failed: Int,
    val matchedCount: Int,
    val remainingCount: Int,
    val limitExceeded: Boolean,
    val items: List<DownloadItemOutcome> = emptyList(),
) {
    constructor(
        receipt: DownloadReceipt,
        labelsByKey: Map<String, DownloadTargetLabel>
    ) : this(
        added = receipt.queued.size,
        existing = receipt.existing.size,
        failed = receipt.failed.size,
        matchedCount = receipt.matchedCount,
        remainingCount = receipt.remainingCount,
        limitExceeded = receipt.limitExceeded,
        items = buildList {
            for ((keys, state) in listOf(
                receipt.queued.keys to "queued",
                receipt.existing.keys to "existing",
                receipt.failed to "failed"
            )) {
                keys.forEach { key ->
                    labelsByKey[key]?.let { label ->
                        add(
                            DownloadItemOutcome(
                                articleId = label.articleId,
                                fileName = label.fileName,
                                state = state
                            )
                        )
                    }
                }
            }
        },
    )
}

@Serializable
internal data class DownloadItemOutcome(
    val articleId: String?,
    val fileName: String,
    val state: String
)
