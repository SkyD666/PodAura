package com.skyd.podaura.nano.capabilities.feeds

import com.skyd.podaura.api.model.bean.feed.FeedRemovalAction
import com.skyd.podaura.api.model.bean.feed.FeedRemovalPreview
import com.skyd.podaura.nano.capabilities.SubscriptionHistory
import com.skyd.podaura.nano.capabilities.SubscriptionReference
import com.skyd.podaura.nano.capabilities.plainFeedText
import com.skyd.podaura.nano.capabilities.takeFeedText
import com.skyd.podaura.nano.capabilities.toModelFeedText
import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.core.AssistantHistoryCodec
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.CapabilityRecord
import com.skyd.podaura.nano.model.bean.AttachedContent
import com.skyd.podaura.nano.model.bean.SavedToolContent
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import kotlin.uuid.Uuid

/** Only [data] is public. The subscription address stays in local conversation history. */
@Serializable
internal data class FeedActionResult(
    val data: JsonObject,
    val subscription: SubscriptionReference? = null,
    val failedUrls: List<String> = emptyList(),
)

/** A hidden checkpoint for one operation, including the exact scope of any pending removal. */
@Serializable
internal data class FeedManagementReceipt(
    val turn: Long,
    val operation: String,
    override val toolSlot: String,
    val subscriptionId: String,
    val result: FeedActionResult,
    val pending: FeedRemovalPreview? = null,
    override val attachmentId: String? = null,
    @Transient val allFailedUrls: List<String>? = null,
) : SavedToolContent, SubscriptionHistory, AttachedContent {
    override val capabilityId: String get() = FeedManagementHistoryCodec.capabilityId
    override val keepsPreviousLocalSnapshot: Boolean get() = true
    override val retainedBytes by lazy {
        Json.encodeToString(this).encodeToByteArray().size
    }

    override fun subscriptions() = listOfNotNull(result.subscription)

    fun feedId(): String = subscriptionId

    // Keep the first page locally addressable even after restart. A large failure list
    // belongs in a conversation attachment, outside the turn's serialized size budget.
    fun completed(result: FeedActionResult): FeedManagementReceipt {
        var remaining = AssistantLimits.CONTENT_BYTES / AssistantLimits.MODEL_CALLS / 4
        val first = result.failedUrls.take(AssistantLimits.RESULT_ITEMS).takeWhile {
            remaining -= it.encodeToByteArray().size
            remaining >= 0
        }
        if (first.size == result.failedUrls.size) return copy(result = result)
        return copy(
            result = result.copy(failedUrls = first),
            attachmentId = "feed-failures-${Uuid.random()}",
            allFailedUrls = result.failedUrls,
        )
    }

    override fun compactForStorage(): FeedManagementReceipt =
        if (attachmentId != null && result.failedUrls.isNotEmpty()) {
            copy(result = result.copy(failedUrls = emptyList()))
        } else {
            this
        }

    override val encodeAttachment: (() -> String)?
        get() = allFailedUrls?.let { urls -> { Json.encodeToString(urls) } }

    fun failedFeedId(index: Int) = "failed-$toolSlot-${index + 1}"

    fun failurePage(offset: Int, size: Int, hasMore: Boolean) = buildJsonObject {
        put("reference", toolSlot)
        result.data["failed"]?.let { put("failed", it) }
        put("failedFeeds", buildJsonArray {
            repeat(size) { index ->
                add(buildJsonObject { put("feedId", failedFeedId(offset + index)) })
            }
        })
        if (hasMore) put("nextOffset", offset + size)
    }

    // The management capability projects recent receipts from local evidence on demand.
    override fun historySnapshot() = null

    override fun savedToolReceipt(turnId: Long, compact: Boolean) = describe(compact)

    fun describe(compact: Boolean = false) = buildJsonObject {
        result.data.forEach { (key, value) ->
            if (!compact || pending != null || key == "fieldErrors" ||
                value is JsonPrimitive && (!value.isString || key == "outcome")
            ) {
                put(key, value)
            }
        }
        put("operation", operation)
        put("reference", toolSlot)
        put("turnId", turn)
        if (result.subscription != null) put("feedId", feedId())
        if (!compact && (result.failedUrls.isNotEmpty() || attachmentId != null)) {
            failurePage(offset = 0, size = result.failedUrls.size, hasMore = attachmentId != null)
                .forEach { (key, value) -> put(key, value) }
        }
    }

    fun resolved(outcome: String) = copy(
        result = result.copy(data = JsonObject(result.data + ("outcome" to JsonPrimitive(outcome)))),
        pending = null,
    )
}

internal fun FeedRemovalPreview.confirmation(): FeedActionResult {
    val url = request.target.feedUrl
    val name = targetName.plainFeedText()
    val details = buildJsonObject {
        put("outcome", "CONFIRMATION_REQUIRED")
        put("targetName", name.toModelFeedText())
        request.target.groupId?.let { put("groupId", it) }
        put("feedCount", feedCount)
        put("articleCount", articleCount)
        put("protectedCount", protectedCount)
        if (request.action == FeedRemovalAction.DELETE_GROUP) {
            put("deleteFeeds", request.moveToGroupId == null)
        }
        keep?.let { put("keep", Json.encodeToJsonElement(it)) }
        request.moveToGroupId?.let { put("moveToGroupId", it) }
        moveToGroupName?.let { put("moveToGroupName", it.plainFeedText().toModelFeedText()) }
    }
    return FeedActionResult(
        data = details,
        subscription = url?.let { SubscriptionReference(title = name.takeFeedText(200), feedUrl = it) },
    )
}

internal object FeedManagementHistoryCodec : AssistantHistoryCodec {
    override val capabilityId = "feed_management"
    private val json = Json { ignoreUnknownKeys = true }

    override fun encodeContent(content: AssistantContent): CapabilityRecord? {
        if (content !is FeedManagementReceipt) return null
        return CapabilityRecord(
            capabilityId = capabilityId,
            version = 1,
            payload = json.encodeToString(content),
            fallback = content.operation,
        )
    }

    override fun decodeContent(record: CapabilityRecord): FeedManagementReceipt {
        require(record.version == 1)
        return json.decodeFromString<FeedManagementReceipt>(record.payload)
    }
}
