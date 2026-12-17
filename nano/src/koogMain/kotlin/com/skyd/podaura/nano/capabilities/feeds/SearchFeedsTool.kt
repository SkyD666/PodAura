package com.skyd.podaura.nano.capabilities.feeds

import ai.koog.agents.core.tools.Tool
import ai.koog.agents.core.tools.fail
import ai.koog.prompt.message.MessagePart
import ai.koog.serialization.typeToken
import com.skyd.podaura.api.model.bean.feed.FeedQuery
import com.skyd.podaura.api.model.bean.feed.FeedRecord
import com.skyd.podaura.nano.capabilities.displayTitle
import com.skyd.podaura.nano.capabilities.feeds.model.bean.AssistantFeed
import com.skyd.podaura.nano.capabilities.feeds.model.bean.FeedSearchError
import com.skyd.podaura.nano.capabilities.feeds.model.bean.FeedSearchLimits
import com.skyd.podaura.nano.capabilities.feeds.model.bean.FeedSearchQuery
import com.skyd.podaura.nano.capabilities.feeds.model.repository.LocalFeedSearchRepository
import com.skyd.podaura.nano.capabilities.takeFeedText
import com.skyd.podaura.nano.runtime.nanoJson
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

internal class FeedSearchEvidence(
    feedId: String,
    record: FeedRecord,
    includeSettings: Boolean,
) {
    val feedUrl = record.url
    val card: AssistantFeed
    val details: FeedToolDetails

    init {
        val description = record.plainDescription()
        card = AssistantFeed(
            feedId = feedId,
            title = record.displayTitle(),
            description = description.takeFeedText(FeedSearchLimits.DESCRIPTION_CHARS),
            muted = record.muted,
        )
        details = record.toolDetails(
            feedId = feedId,
            plainDescription = description,
            includeSettings = includeSettings,
        )
    }
}

@Serializable
internal data class FeedToolReply(
    val feeds: List<FeedToolDetails> = emptyList(),
    val hasMore: Boolean = false,
    val error: String? = null,
)

@Serializable
internal data class FeedQueryRecord(
    val query: FeedSearchQuery,
    val resultIds: List<String>,
    val hasMore: Boolean
)

internal class SearchFeedsTool(
    private val source: LocalFeedSearchRepository,
) : Tool<FeedSearchQuery, JsonObject>(
    argsType = typeToken<FeedSearchQuery>(),
    resultType = typeToken<JsonObject>(),
    name = "search_feeds",
    description = "Search saved subscriptions by title, nickname or description. Up to 6 keywords of " +
            "80 characters each, limit 1..${FeedSearchLimits.SEARCH_RESULTS}. Empty keywords list saved feeds. " +
            "Filter by muted or groupId. Set includeSettings=true for editable settings. Use offset for more. Feed IDs last one turn.",
) {
    val evidence = linkedMapOf<String, FeedSearchEvidence>()
    val records = mutableListOf<FeedQueryRecord>()

    fun admit(call: MessagePart.Tool.Call): MessagePart.Tool.Result? = try {
        require(call.args.length <= 16_384)
        resolve(nanoJson.decodeFromString<FeedSearchQuery>(call.args))
        null
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        MessagePart.Tool.Result(
            id = call.id,
            tool = call.tool,
            output = feedToolJson.encodeToString(FeedToolReply(error = "INVALID_ARGUMENT")),
            isError = true,
        )
    }

    override suspend fun execute(args: FeedSearchQuery): JsonObject {
        val query = resolve(args)
        return try {
            val rows = source.search(query.copy(limit = query.limit + 1))
            val feeds = rows.take(query.limit).distinctBy { it.url }.map { row ->
                val existing = evidence.values.firstOrNull { it.feedUrl == row.url }
                val id = existing?.card?.feedId ?: "feed-${evidence.size + 1}"
                val withSettings = args.includeSettings || existing?.details?.settings != null
                val entry = FeedSearchEvidence(
                    feedId = id,
                    record = row,
                    includeSettings = withSettings,
                )
                evidence[id] = entry
                if (args.includeSettings) entry.details else entry.details.copy(settings = null)
            }
            records += FeedQueryRecord(
                query = args.copy(keywords = query.keywords),
                resultIds = feeds.mapNotNull { it.feedId },
                hasMore = rows.size > query.limit,
            )
            feedToolJson.encodeToJsonElement(
                FeedToolReply(feeds = feeds, hasMore = rows.size > query.limit)
            ).jsonObject
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            fail(FeedSearchError.LOCAL_SEARCH.name)
        }
    }

    private fun resolve(args: FeedSearchQuery): FeedQuery {
        require(args.keywords.size <= 6 && args.keywords.all { it.length <= 80 })
        require(args.limit in 1..FeedSearchLimits.SEARCH_RESULTS)
        require(args.offset >= 0 && args.groupId?.isBlank() != true)
        return FeedQuery(
            keywords = args.keywords.map(String::trim).filter(String::isNotEmpty).distinct(),
            match = args.match,
            muted = args.muted,
            limit = args.limit,
            groupId = args.groupId,
            offset = args.offset,
        )
    }
}
