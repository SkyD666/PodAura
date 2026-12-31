package com.skyd.podaura.nano.capabilities.downloads

import com.skyd.podaura.api.model.bean.download.DownloadReceipt
import com.skyd.podaura.api.model.bean.download.DownloadTarget
import com.skyd.podaura.nano.capabilities.SubscriptionReference
import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.core.AssistantHistoryCodec
import com.skyd.podaura.nano.core.AssistantHistorySnapshot
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.AssistantRequestEvidence
import com.skyd.podaura.nano.core.AssistantTurnRequest
import com.skyd.podaura.nano.core.CapabilityRecord
import com.skyd.podaura.nano.model.bean.SavedToolContent
import io.ktor.http.Url
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

internal typealias DownloadFeedReference = SubscriptionReference

internal data class DownloadPlan(
    val targets: List<DownloadTarget>,
    val issues: List<DownloadIssue>,
)

internal data class DownloadRequestEvidence(
    /** Real subscription URLs stay local. The model receives titles and temporary IDs. */
    val localFeeds: List<DownloadFeedReference> = emptyList(),
    val resumed: List<DownloadContent> = emptyList(),
    val submit: (suspend (DownloadPlan) -> DownloadContent)? = null,
) : AssistantRequestEvidence

private val emptyDownloadEvidence = DownloadRequestEvidence()

internal val AssistantTurnRequest.downloadEvidence: DownloadRequestEvidence
    get() = evidence.filterIsInstance<DownloadRequestEvidence>().singleOrNull()
        ?: emptyDownloadEvidence

internal fun downloadLinkLabel(input: String, maxLength: Int = 180): String {
    val parsed = runCatching { Url(input) }.getOrNull()
    return parsed?.segments?.lastOrNull { it.isNotBlank() }?.take(maxLength)
        ?: parsed?.host?.take(maxLength).orEmpty()
}

@Serializable
internal data class DownloadContent(
    /** Kept optional so previously persisted cards still resolve their original download batch. */
    val originTurnId: Long? = null,
    val issues: List<DownloadIssue> = emptyList(),
    val submissions: List<DownloadSubmission> = emptyList(),
) : SavedToolContent {
    override val toolSlot get() = originTurnId?.let { "downloads-$it" } ?: "downloads"

    fun receipt(compact: Boolean = false) = buildJsonObject {
        when (submissions.size) {
            0 -> Unit
            1 -> submissions.single().result(compact = compact).forEach { (key, value) ->
                put(key, value)
            }

            else -> put("submissions", JsonArray(submissions.map { it.result(compact = compact) }))
        }
        val issueLimit = if (compact) COMPACT_RECEIPT_ISSUES else AssistantLimits.RESULT_ITEMS
        val titleLimit = if (compact) COMPACT_ISSUE_TITLE_CHARS else RECEIPT_ISSUE_TITLE_CHARS
        val shownIssues = issues.take(issueLimit)
        put("issues", buildJsonArray {
            shownIssues.forEach { issue ->
                add(buildJsonObject {
                    put("kind", issue.kind.name)
                    put("title", issue.title.take(titleLimit))
                })
            }
        })
        if (issues.size > shownIssues.size) {
            put("omittedIssues", issues.size - shownIssues.size)
        }
    }

    override fun savedToolReceipt(turnId: Long, compact: Boolean): JsonObject? {
        if (submissions.isEmpty() && issues.isEmpty()) return null
        return receipt(compact = compact)
    }

    override fun compactForStorage(): AssistantContent = copy(
        issues = issues.take(MAX_STORED_ISSUES),
        submissions = submissions.map { submission ->
            submission.copy(receipt = submission.receipt?.copy(items = emptyList()))
        },
    )

    override val retainedBytes: Int get() = DownloadHistoryCodec.retainedBytes(this)
    override val keepsPreviousLocalSnapshot: Boolean get() = true

    override fun historySnapshot() = AssistantHistorySnapshot(
        capabilityId = DownloadHistoryCodec.capabilityId,
        summary = "Download request. " +
                "Added: ${submissions.sumOf { it.receipt?.added ?: 0 }}. " +
                "Already queued: ${submissions.sumOf { it.receipt?.existing ?: 0 }}. " +
                "Failed: ${submissions.sumOf { it.receipt?.failed ?: 0 }}. " +
                "Submissions without a final receipt: ${submissions.count { it.receipt == null }}.",
        payload = "",
    )
}

internal fun DownloadContent.merge(other: DownloadContent) = copy(
    originTurnId = originTurnId ?: other.originTurnId,
    issues = (issues + other.issues).distinct(),
    submissions = submissions + other.submissions,
)

@Serializable
internal data class DownloadIssue(
    val title: String,
    val kind: DownloadIssueKind,
)

@Serializable
internal enum class DownloadIssueKind {
    MISSING_ATTACHMENT,
    FILE_LINK_REQUIRED,
    LINK_CHECK_FAILED,
    ARTICLE_UNAVAILABLE,
    NO_MATCH,
}

@Serializable
internal data class DownloadSubmission(
    val id: String,
    val messageId: Long,
    val requestedCount: Int,
    val receipt: DownloadOutcome? = null,
    val state: DownloadSubmissionState = DownloadSubmissionState.SUBMITTING,
    val labelsByKey: Map<String, DownloadTargetLabel> = emptyMap(),
) {
    fun result(compact: Boolean = false) = buildJsonObject {
        put("state", state.name)
        receipt?.let { outcome ->
            val shown = if (compact) outcome.copy(items = emptyList()) else outcome
            val encoded = Json.encodeToJsonElement(shown).jsonObject
            put("receipt", if (compact) JsonObject(encoded - "items") else encoded)
        }
    }
}

private const val COMPACT_RECEIPT_ISSUES = 5
private const val COMPACT_ISSUE_TITLE_CHARS = 60
private const val RECEIPT_ISSUE_TITLE_CHARS = 150
private const val MAX_STORED_ISSUES = 50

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
        labelsByKey: Map<String, DownloadTargetLabel>,
    ) : this(
        added = receipt.queued.size,
        existing = receipt.existing.size,
        failed = receipt.failed.size,
        matchedCount = receipt.matchedCount,
        remainingCount = receipt.remainingCount,
        limitExceeded = receipt.limitExceeded,
        items = buildList {
            for ([keys, state] in listOf(
                receipt.queued.keys to "queued",
                receipt.existing.keys to "existing",
                receipt.failed to "failed",
            )) {
                keys.forEach { key ->
                    labelsByKey[key]?.let { label ->
                        add(
                            DownloadItemOutcome(
                                articleId = label.articleId,
                                fileName = label.fileName,
                                state = state,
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
    val state: String,
)

internal object DownloadHistoryCodec : AssistantHistoryCodec {
    override val capabilityId = "downloads"
    private val json = Json { ignoreUnknownKeys = true }

    override fun encodeContent(content: AssistantContent): CapabilityRecord? {
        if (content !is DownloadContent) return null
        return CapabilityRecord(
            capabilityId = capabilityId,
            version = 1,
            payload = json.encodeToString(content),
            fallback = content.historySnapshot().summary,
        )
    }

    override fun decodeContent(record: CapabilityRecord): AssistantContent {
        require(record.version == 1)
        return json.decodeFromString<DownloadContent>(record.payload)
    }

    fun retainedBytes(content: DownloadContent): Int =
        json.encodeToString(encodeContent(content)).encodeToByteArray().size
}
