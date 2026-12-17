package com.skyd.podaura.nano.capabilities.feeds

import ai.koog.prompt.message.MessagePart
import ai.koog.prompt.structure.json.JsonStructure
import com.skyd.podaura.nano.capabilities.SubscriptionReference
import com.skyd.podaura.nano.capabilities.SubscriptionTargetSource
import com.skyd.podaura.nano.capabilities.feeds.model.bean.FeedRecommendation
import com.skyd.podaura.nano.capabilities.feeds.model.bean.FeedSearchContent
import com.skyd.podaura.nano.capabilities.feeds.model.bean.FeedSearchLimits
import com.skyd.podaura.nano.capabilities.feeds.model.bean.RecommendedFeed
import com.skyd.podaura.nano.capabilities.feeds.model.bean.toModelRecommendation
import com.skyd.podaura.nano.capabilities.feeds.model.repository.LocalFeedSearchRepository
import com.skyd.podaura.nano.core.AssistantAnswerKind
import com.skyd.podaura.nano.core.AssistantContext
import com.skyd.podaura.nano.core.AssistantHistorySnapshot
import com.skyd.podaura.nano.core.AssistantTurnRequest
import com.skyd.podaura.nano.runtime.CapabilityResult
import com.skyd.podaura.nano.runtime.KoogCapability
import com.skyd.podaura.nano.runtime.KoogCapabilityFactory
import com.skyd.podaura.nano.runtime.nanoJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import org.koin.core.qualifier.named
import org.koin.dsl.module

internal class FeedSearchCapability private constructor(source: LocalFeedSearchRepository) :
    KoogCapability, SubscriptionTargetSource {
    private val tool = SearchFeedsTool(source)
    override val id = FeedSearchContent.CAPABILITY_ID
    override val tools = listOf(tool)
    override val selectionSchema = JsonStructure.create<FeedSelection>().schema.schema
    override val instructions =
        "For broad requests, consider search_feeds for matching subscriptions alongside episodes."
    override val selectionInstructions = """
        Use this turn's feed search results. A single episode doesn't establish a show's focus. Optional reason per item (up to ${FeedSearchLimits.REASON_CHARS} characters).
        {"kind":"RESULTS","text":"","outputs":{"$id":{"feeds":[{"feedId":"<feedId>"}]}}}
    """.trimIndent()

    override fun admit(call: MessagePart.Tool.Call) = tool.admit(call)

    override fun currentSubscriptions() = tool.evidence.mapValues { (_, entry) ->
        SubscriptionReference(title = entry.card.title, feedUrl = entry.feedUrl)
    }

    override fun snapshot(textLimit: Int) = buildJsonObject {
        put("successfulSearches", tool.records.size)
        // Limit the rebuilt prompt, never the pages the model can query or the IDs it can still use.
        val compact = textLimit == 0
        val queries = if (compact) tool.records.takeLast(2) else tool.records
        val limit = if (compact) FeedSearchLimits.SEARCH_RESULTS else FeedSearchLimits.CANDIDATES
        val recent = queries.flatMap { it.resultIds }.asReversed().distinct().take(limit).asReversed()
        put("queries", nanoJson.encodeToJsonElement(queries))
        put("feeds", feedToolJson.encodeToJsonElement(recent.map { id ->
            val feed = tool.evidence.getValue(id).details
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
    }

    override fun history(snapshot: AssistantHistorySnapshot, textLimit: Int) = runCatching {
        nanoJson.encodeToJsonElement(
            nanoJson.decodeFromString<List<RecommendedFeed>>(snapshot.payload)
                .take(FeedSearchLimits.SEARCH_RESULTS)
                .map { it.toModelRecommendation(textLimit) }
        )
    }.getOrNull()

    override fun validate(kind: AssistantAnswerKind, output: JsonObject): CapabilityResult {
        val selection = nanoJson.decodeFromJsonElement<FeedSelection>(output)
        if (kind == AssistantAnswerKind.NO_MATCH) {
            require(tool.records.isNotEmpty())
        }
        val feeds = selection.feeds.distinctBy { it.feedId }.map { choice ->
            require(choice.reason.length <= FeedSearchLimits.REASON_CHARS)
            val found = tool.evidence.getValue(choice.feedId)
            RecommendedFeed(feed = found.card, reason = choice.reason, feedUrl = found.feedUrl)
        }
        val content = FeedSearchContent(feeds = feeds, hadCandidates = tool.evidence.isNotEmpty())
        return CapabilityResult(
            content = content,
            itemCount = content.feeds.size,
        )
    }

    companion object {
        fun create(
            source: LocalFeedSearchRepository,
            request: AssistantTurnRequest
        ): FeedSearchCapability? =
            if (request.context == AssistantContext.Empty) FeedSearchCapability(source) else null
    }
}

@Serializable
private data class FeedSelection(val feeds: List<FeedRecommendation>)

internal actual val feedSearchRuntimeModule = module {
    single<KoogCapabilityFactory>(named(FeedSearchContent.CAPABILITY_ID)) {
        val source = get<LocalFeedSearchRepository>()
        KoogCapabilityFactory { request ->
            FeedSearchCapability.create(
                source = source,
                request = request
            )
        }
    }
}
