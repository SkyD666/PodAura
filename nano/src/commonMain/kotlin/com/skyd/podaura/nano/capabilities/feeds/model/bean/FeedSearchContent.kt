package com.skyd.podaura.nano.capabilities.feeds.model.bean

import com.skyd.podaura.nano.capabilities.SubscriptionHistory
import com.skyd.podaura.nano.capabilities.SubscriptionReference
import com.skyd.podaura.nano.capabilities.toModelFeedText
import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.core.AssistantHistorySnapshot
import kotlinx.serialization.json.Json

/** Only locally checked feeds can be turned into clickable cards. */
data class FeedSearchContent(
    val feeds: List<RecommendedFeed>,
    val hadCandidates: Boolean,
    val resultsChanged: Boolean = false,
) : AssistantContent, SubscriptionHistory {
    override fun subscriptions() = feeds.filter { it.feedUrl.isNotBlank() }.map {
        SubscriptionReference(title = it.feed.title, feedUrl = it.feedUrl)
    }

    override val retainedBytes: Int = feeds.sumOf {
        it.feed.feedId.encodeToByteArray().size + it.feed.title.encodeToByteArray().size +
                it.feed.description.encodeToByteArray().size + it.reason.encodeToByteArray().size +
                it.feedUrl.encodeToByteArray().size + 64
    } + 128

    override fun historySnapshot() = snapshot(feeds)

    override fun promptHistorySnapshot() = snapshot(feeds.map { it.toModelRecommendation() })

    private fun snapshot(items: List<RecommendedFeed>) = AssistantHistorySnapshot(
        capabilityId = CAPABILITY_ID,
        summary = if (items.isEmpty()) "NO_MATCH" else "RESULTS",
        payload = Json.encodeToString(items),
    )

    companion object {
        const val CAPABILITY_ID = "feeds"
    }
}

internal fun RecommendedFeed.toModelRecommendation(
    textLimit: Int = FeedSearchLimits.DESCRIPTION_CHARS,
) = RecommendedFeed(
    feed = feed.copy(
        title = feed.title.toModelFeedText(),
        description = feed.description.toModelFeedText(textLimit),
    ),
    reason = reason.toModelFeedText(FeedSearchLimits.REASON_CHARS),
)
