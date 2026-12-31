package com.skyd.podaura.nano.capabilities.feeds

import ai.koog.agents.core.tools.Tool
import ai.koog.agents.core.tools.fail
import ai.koog.prompt.message.MessagePart
import ai.koog.serialization.typeToken
import com.skyd.podaura.nano.capabilities.SubscriptionReference
import com.skyd.podaura.nano.capabilities.SubscriptionTargetSource
import com.skyd.podaura.nano.capabilities.feeds.model.bean.FeedRecommendation
import com.skyd.podaura.nano.capabilities.feeds.model.bean.FeedSearchContent
import com.skyd.podaura.nano.capabilities.feeds.model.bean.FeedSearchLimits
import com.skyd.podaura.nano.capabilities.feeds.model.bean.RecommendedFeed
import com.skyd.podaura.nano.capabilities.feeds.model.bean.toModelRecommendation
import com.skyd.podaura.nano.capabilities.feeds.model.repository.LocalFeedSearchRepository
import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.core.AssistantContext
import com.skyd.podaura.nano.core.AssistantHistorySnapshot
import com.skyd.podaura.nano.core.AssistantTurnRequest
import com.skyd.podaura.nano.runtime.AdmittingTool
import com.skyd.podaura.nano.runtime.KoogCapability
import com.skyd.podaura.nano.runtime.KoogCapabilityFactory
import com.skyd.podaura.nano.runtime.admitToolArgs
import com.skyd.podaura.nano.runtime.nanoJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import org.koin.core.qualifier.named
import org.koin.dsl.module

@Serializable
internal data class ShowFeedCardsRequest(
    val feeds: List<FeedRecommendation> = emptyList(),
)

internal class FeedSearchCapability private constructor(source: LocalFeedSearchRepository) :
    KoogCapability, SubscriptionTargetSource {
    private val searchTool = SearchFeedsTool(source)
    private val showCardsTool = ShowFeedCardsTool(searchTool = searchTool)
    override val id = FeedSearchContent.CAPABILITY_ID
    override val tools: List<Tool<*, *>> = listOf(searchTool, showCardsTool)
    override val instructions = """
        For broad requests, consider search_feeds for matching subscriptions alongside episodes.
        Use show_feed_cards with feedIds from this turn's search_feeds results (a single episode doesn't establish a show's focus; optional reason up to ${FeedSearchLimits.REASON_CHARS} characters) to show clickable cards, or an empty list after a search with no matches.
    """.trimIndent()

    override fun currentSubscriptions() = searchTool.evidence.mapValues { (_, entry) ->
        SubscriptionReference(title = entry.card.title, feedUrl = entry.feedUrl)
    }

    override fun displayedContent(): List<AssistantContent> = listOfNotNull(showCardsTool.displayed)

    override fun snapshot(textLimit: Int) = buildJsonObject {
        put("successfulSearches", searchTool.records.size)
        // Limit the rebuilt prompt, never the pages the model can query or the IDs it can still use.
        val compact = textLimit == 0
        val queries = if (compact) searchTool.records.takeLast(2) else searchTool.records
        val limit = if (compact) FeedSearchLimits.SEARCH_RESULTS else FeedSearchLimits.CANDIDATES
        val recent =
            queries.flatMap { it.resultIds }.asReversed().distinct().take(limit).asReversed()
        put("queries", nanoJson.encodeToJsonElement(queries))
        put("feeds", feedToolJson.encodeToJsonElement(recent.map { id ->
            val feed = searchTool.evidence.getValue(id).details
            val labelLimit = if (compact) 48 else 200
            feed.copy(
                title = feed.title.take(labelLimit),
                groupName = feed.groupName?.take(labelLimit),
                description = feed.description.take(textLimit),
                settings = feed.settings?.copy(
                    publisherTitle = feed.settings.publisherTitle?.take(labelLimit),
                    nickname = feed.settings.nickname?.take(labelLimit),
                ),
            )
        }))
        showCardsTool.displayed?.let { shown ->
            put(
                "shownFeedIds",
                nanoJson.encodeToJsonElement(shown.feeds.map { it.feed.feedId }),
            )
        }
    }

    override fun history(snapshot: AssistantHistorySnapshot, textLimit: Int) = runCatching {
        nanoJson.encodeToJsonElement(
            nanoJson.decodeFromString<List<RecommendedFeed>>(snapshot.payload)
                .take(FeedSearchLimits.SEARCH_RESULTS)
                .map { it.toModelRecommendation(textLimit) }
        )
    }.getOrNull()

    companion object {
        fun create(
            source: LocalFeedSearchRepository,
            request: AssistantTurnRequest
        ): FeedSearchCapability? =
            if (request.context == AssistantContext.Empty) FeedSearchCapability(source) else null
    }
}

private class ShowFeedCardsTool(
    private val searchTool: SearchFeedsTool,
) : Tool<ShowFeedCardsRequest, JsonObject>(
    argsType = typeToken<ShowFeedCardsRequest>(),
    resultType = typeToken<JsonObject>(),
    name = "show_feed_cards",
    description = "Display clickable subscription cards from this turn's search_feeds results (up to ${FeedSearchLimits.SEARCH_RESULTS} items, optional reason up to ${FeedSearchLimits.REASON_CHARS} characters). Pass an empty list only after a completed search with no matches.",
), AdmittingTool {
    var displayed: FeedSearchContent? = null
        private set

    override fun admit(call: MessagePart.Tool.Call): MessagePart.Tool.Result? =
        admitToolArgs<ShowFeedCardsRequest>(expectedTool = name, call = call)

    override suspend fun execute(args: ShowFeedCardsRequest): JsonObject {
        val selected = args.feeds.distinctBy { it.feedId }
        if (selected.size > FeedSearchLimits.SEARCH_RESULTS) fail("TOO_MANY_ITEMS")
        if (selected.any { it.reason.length > FeedSearchLimits.REASON_CHARS }) {
            fail("REASON_TOO_LONG")
        }
        if (selected.isEmpty() && searchTool.records.isEmpty()) fail("SEARCH_REQUIRED")
        val recommended = selected.map { choice ->
            val found = searchTool.evidence[choice.feedId] ?: fail("UNKNOWN_FEED_ID")
            RecommendedFeed(feed = found.card, reason = choice.reason, feedUrl = found.feedUrl)
        }
        displayed = FeedSearchContent(
            feeds = recommended,
            hadCandidates = searchTool.evidence.isNotEmpty(),
        )
        return buildJsonObject {
            put("status", "SHOWN")
            if (recommended.isEmpty()) put("kind", "NO_MATCH")
            put("count", recommended.size)
        }
    }
}

internal actual val feedSearchRuntimeModule = module {
    single<KoogCapabilityFactory>(named(FeedSearchContent.CAPABILITY_ID)) {
        val source = get<LocalFeedSearchRepository>()
        KoogCapabilityFactory { request ->
            FeedSearchCapability.create(
                source = source,
                request = request,
            )
        }
    }
}
