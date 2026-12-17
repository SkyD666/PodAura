package com.skyd.podaura.nano.capabilities.feeds

import com.skyd.podaura.api.model.bean.feed.FeedRemovalPreview
import com.skyd.podaura.api.model.bean.feed.FeedRemovalRequest
import com.skyd.podaura.api.model.repository.IFeedRepository
import com.skyd.podaura.nano.capabilities.SubscriptionHistory
import com.skyd.podaura.nano.capabilities.SubscriptionReference
import com.skyd.podaura.nano.capabilities.SubscriptionTargetSource
import com.skyd.podaura.nano.capabilities.toModelFeedText
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.AssistantRequestEvidence
import com.skyd.podaura.nano.model.bean.allParts
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionTurn
import com.skyd.podaura.nano.model.bean.conversation.AssistantTurnStatus
import com.skyd.podaura.nano.model.bean.parts
import com.skyd.podaura.nano.model.bean.replacePart
import com.skyd.podaura.nano.model.repository.conversation.ConversationCapability
import com.skyd.podaura.nano.model.repository.conversation.ConversationHistory
import com.skyd.podaura.nano.model.repository.conversation.ConversationToolTurn
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.uuid.Uuid

internal class FeedManagementConversation(
    private val feeds: () -> IFeedRepository,
) : ConversationCapability {
    override suspend fun evidence(
        conversation: ConversationHistory,
        history: List<AssistantSessionTurn>,
        currentTurnId: Long,
        tools: ConversationToolTurn,
    ) = FeedManagementEvidence(
        feeds = feeds,
        conversation = conversation,
        history = history.filter { it.id < currentTurnId },
        currentTurnId = currentTurnId,
        tools = tools,
    )
}

internal class FeedManagementEvidence(
    private val feeds: () -> IFeedRepository,
    private val conversation: ConversationHistory,
    history: List<AssistantSessionTurn>,
    private val currentTurnId: Long,
    private val tools: ConversationToolTurn,
) : AssistantRequestEvidence, SubscriptionTargetSource {
    private data class DisplayedFeed(
        val turn: Long,
        val position: Int,
        val feed: SubscriptionReference
    ) {
        val id = "shown-$turn-$position"
    }

    // Ordinals belong to the visible list on one turn. Hidden receipts never shift them.
    private val displayed = history.flatMap { turn ->
        turn.content.parts().filterIsInstance<SubscriptionHistory>()
            .flatMap { it.subscriptions() }
            .mapIndexed { index, feed ->
                DisplayedFeed(turn = turn.id, position = index + 1, feed = feed)
            }
    }
    private val receipts = linkedMapOf<String, FeedManagementReceipt>()
    private val targets = displayed.associate { it.id to it.feed }.toMutableMap()
    private var oldestScannedTurnId = history.minOfOrNull { it.id } ?: currentTurnId
    private var olderHistoryExhausted = oldestScannedTurnId <= 1L
    val subscriptions: Map<String, SubscriptionReference> get() = targets
    override fun currentSubscriptions() = subscriptions

    private val AssistantSessionTurn.hasReply: Boolean
        get() = status == AssistantTurnStatus.COMPLETED && reply.isNotBlank()

    init {
        history.forEach(::rememberTurn)
        tools.resumed.allParts().filterIsInstance<FeedManagementReceipt>().forEach(::remember)
    }

    private fun rememberTurn(turn: AssistantSessionTurn) {
        for (receipt in turn.content.allParts().filterIsInstance<FeedManagementReceipt>()) {
            if (receipt.pending != null && !turn.hasReply) continue
            if (receipt.turn == turn.id) remember(receipt)
        }
    }

    private fun remember(receipt: FeedManagementReceipt) {
        receipts[receipt.toolSlot] = receipt
        receipt.result.subscription?.let { sub ->
            targets[receipt.feedId()] = sub
        }
        registerFailures(receipt = receipt, offset = 0, urls = receipt.result.failedUrls)
    }

    private fun registerFailures(receipt: FeedManagementReceipt, offset: Int, urls: List<String>) {
        urls.forEachIndexed { index, url ->
            targets[receipt.failedFeedId(offset + index)] =
                SubscriptionReference(title = "", feedUrl = url)
        }
    }

    private suspend fun scanOlderHistory(stopWhen: () -> Boolean) {
        while (!olderHistoryExhausted && !stopWhen()) {
            val page = conversation.recentCapabilityTurns(
                capabilityId = FeedManagementHistoryCodec.capabilityId,
                beforeTurnId = oldestScannedTurnId,
                limit = AssistantLimits.CAPABILITY_HISTORY_TURNS,
            )
            page.forEach(::rememberTurn)
            val earliest = page.minOfOrNull { it.id }
            if (earliest == null || earliest >= oldestScannedTurnId || page.size < AssistantLimits.CAPABILITY_HISTORY_TURNS) {
                olderHistoryExhausted = true
            }
            if (earliest != null && earliest < oldestScannedTurnId) {
                oldestScannedTurnId = earliest
            }
            if (oldestScannedTurnId <= 1L) olderHistoryExhausted = true
        }
    }

    private suspend fun findReceipt(reference: String): FeedManagementReceipt? {
        receipts[reference]?.let { return it }
        scanOlderHistory { reference in receipts }
        return receipts[reference]
    }

    private fun parseFailedFeedId(feedId: String): Pair<String, Int>? {
        if (!feedId.startsWith("failed-")) return null
        val body = feedId.removePrefix("failed-")
        val split = body.lastIndexOf('-')
        if (split <= 0 || split == body.lastIndex) return null
        val number = body.substring(split + 1).toIntOrNull() ?: return null
        if (number <= 0) return null
        return body.substring(0, split) to (number - 1)
    }

    private suspend fun loadFailedUrls(receipt: FeedManagementReceipt): List<String>? = try {
        when {
            receipt.attachmentId == null -> receipt.result.failedUrls
            receipt.allFailedUrls != null -> receipt.allFailedUrls
            else -> {
                val payload = conversation.attachment(receipt.attachmentId) ?: return null
                Json.decodeFromString<List<String>>(payload)
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    suspend fun resolveSubscription(feedId: String): SubscriptionReference? {
        targets[feedId]?.let { return it }
        if (feedId.startsWith("managed-")) {
            scanOlderHistory { feedId in targets }
            return targets[feedId]
        }
        val (reference, index) = parseFailedFeedId(feedId) ?: return null
        val receipt = findReceipt(reference) ?: return null
        targets[feedId]?.let { return it }
        val url = loadFailedUrls(receipt)?.getOrNull(index) ?: return null
        return SubscriptionReference(title = "", feedUrl = url).also { targets[feedId] = it }
    }

    suspend fun refreshFailures(reference: String, offset: Int = 0): JsonObject {
        if (offset < 0) return outcome("INVALID_OFFSET")
        val receipt = findReceipt(reference)
            ?.takeIf { it.operation == "refresh_feeds" && "failed" in it.result.data }
            ?: return outcome("FAILURES_UNAVAILABLE")
        val urls = loadFailedUrls(receipt) ?: return outcome("FAILURES_UNAVAILABLE")
        if (offset > urls.size) return outcome("INVALID_OFFSET")
        val size = minOf(urls.size - offset, AssistantLimits.RESULT_ITEMS)
        registerFailures(
            receipt = receipt,
            offset = offset,
            urls = urls.subList(offset, offset + size)
        )
        return receipt.failurePage(
            offset = offset,
            size = size,
            hasMore = offset + size < urls.size
        )
    }

    fun snapshot(textLimit: Int) = buildJsonObject {
        val limit = if (textLimit == 0) 4 else AssistantLimits.RESULT_ITEMS
        put("displayedFeeds", buildJsonArray {
            displayed.takeLast(limit).forEach { item ->
                add(buildJsonObject {
                    put("turnId", item.turn)
                    put("position", item.position)
                    put("feedId", item.id)
                    put("title", item.feed.title.toModelFeedText(textLimit.coerceIn(32, 200)))
                })
            }
        })
        put("operations", buildJsonArray {
            val recent = receipts.values
                .filter { it.turn < currentTurnId }
                .sortedBy { it.turn }
                .takeLast(limit)
            recent.forEach { add(it.describe(compact = textLimit <= 160)) }
            receipts.values.filter { it.turn == currentTurnId }.forEach {
                add(it.describe(compact = textLimit == 0))
            }
        })
    }

    private fun receipt(
        operation: String,
        result: FeedActionResult,
        pending: FeedRemovalPreview? = null,
    ): FeedManagementReceipt {
        val index = receipts.values.count { it.turn == currentTurnId } + 1
        return FeedManagementReceipt(
            turn = currentTurnId,
            operation = operation,
            toolSlot = if (pending == null) "feed-action-$currentTurnId-$index" else Uuid.random()
                .toString(),
            subscriptionId = "managed-$currentTurnId-$index",
            result = result,
            pending = pending,
        )
    }

    private suspend fun save(receipt: FeedManagementReceipt): JsonObject {
        tools.checkpoint(slot = receipt.toolSlot, content = receipt)
        remember(receipt)
        return receipt.describe()
    }

    /** An interrupted write has an unknown outcome. A retry can explain it without running it again. */
    suspend fun record(operation: String, action: suspend () -> FeedActionResult): JsonObject {
        val marker =
            receipt(operation = operation, result = FeedActionResult(outcome("OUTCOME_UNKNOWN")))
        save(marker)
        return apply(marker, action)
    }

    private suspend fun apply(
        marker: FeedManagementReceipt,
        action: suspend () -> FeedActionResult,
    ): JsonObject {
        val result = try {
            action()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return marker.describe()
        }
        return save(marker.completed(result))
    }

    suspend fun previewRemoval(request: FeedRemovalRequest): JsonObject {
        val preview = try {
            feeds().previewRemoval(request) ?: return outcome("INVALID_TARGET")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return outcome("UNAVAILABLE")
        }
        return save(
            receipt(
                operation = request.action.name,
                result = preview.confirmation(),
                pending = preview,
            )
        )
    }

    suspend fun choose(reference: String, confirm: Boolean): JsonObject {
        val offered = findReceipt(reference)?.takeIf { it.turn < currentTurnId }
        val preview = offered?.pending ?: return outcome("CHOICE_UNAVAILABLE")
        val consumed = offered.resolved(if (confirm) "CONFIRMATION_CONSUMED" else "CANCELLED")
        val marker = receipt(
            operation = offered.operation,
            result = if (confirm) offered.resolved("OUTCOME_UNKNOWN").result else consumed.result,
        )
        // Recheck the original under the conversation write lock. Consume it in the same
        // transaction that records the decision, before executing the frozen scope.
        try {
            tools.save(marker.toolSlot, marker, offered.turn) { origin ->
                val original = origin.content.allParts().singleOrNull { it == offered }
                if (original == null || origin.id != offered.turn || !origin.hasReply) {
                    throw AssistantException(AssistantError.STALE_INPUT)
                }
                origin.replacePart(old = original, new = consumed)
            }
        } catch (failure: AssistantException) {
            if (failure.error == AssistantError.STALE_INPUT) return outcome("CHOICE_UNAVAILABLE")
            throw failure
        }
        remember(consumed)
        remember(marker)
        if (!confirm) return marker.describe()
        return apply(marker) {
            val status = if (feeds().executeRemoval(preview)) "APPLIED" else "TARGET_CHANGED"
            offered.resolved(status).result
        }
    }

    private fun outcome(value: String) = buildJsonObject { put("outcome", value) }
}
