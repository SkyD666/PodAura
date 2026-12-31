package com.skyd.podaura.nano.capabilities.articles

import ai.koog.agents.core.tools.Tool
import ai.koog.agents.core.tools.fail
import ai.koog.prompt.message.MessagePart
import ai.koog.serialization.typeToken
import com.skyd.podaura.api.model.bean.article.ArticleSearchScope
import com.skyd.podaura.nano.capabilities.ArticleTargetSource
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleRecommendation
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleSearchContent
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleSearchContext
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleSearchLimits
import com.skyd.podaura.nano.capabilities.articles.model.bean.RecommendedArticle
import com.skyd.podaura.nano.capabilities.articles.model.bean.ValidatedAssistantAnswer
import com.skyd.podaura.nano.capabilities.articles.model.bean.forArticlePrompt
import com.skyd.podaura.nano.capabilities.articles.model.bean.normalizeArticleTitle
import com.skyd.podaura.nano.capabilities.articles.model.repository.LocalArticleSearchRepository
import com.skyd.podaura.nano.capabilities.plainFeedText
import com.skyd.podaura.nano.capabilities.toModelFeedText
import com.skyd.podaura.nano.core.AssistantAnswerKind
import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.core.AssistantContext
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantHistorySnapshot
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.AssistantTurnRequest
import com.skyd.podaura.nano.runtime.AdmittingTool
import com.skyd.podaura.nano.runtime.KoogCapability
import com.skyd.podaura.nano.runtime.KoogCapabilityFactory
import com.skyd.podaura.nano.runtime.admitToolArgs
import com.skyd.podaura.nano.runtime.nanoJson
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import org.koin.core.qualifier.named
import org.koin.dsl.module
import kotlin.time.Instant

@Serializable
internal data class ArticleDetailsRequest(
    val articleIds: List<String>,
)

@Serializable
internal data class ShowArticleCardsRequest(
    val articles: List<ArticleRecommendation> = emptyList(),
)

internal class ArticleSearchCapability private constructor(
    private val searchTool: SearchArticlesTool,
    private val detailsTool: GetArticleDetailsTool,
    private val showCardsTool: ShowArticleCardsTool,
    private val historyEvidence: ArticleHistoryEvidence,
) : KoogCapability, ArticleTargetSource {
    override val id = ArticleSearchContent.CAPABILITY_ID
    override val tools: List<Tool<*, *>> = listOf(searchTool, detailsTool, showCardsTool)
    override val instructions = """
        Use search_articles for articles and episodes, including mentions of a person or topic.
        Use get_article_details to check current title, source name or publication date by articleId.
        Use show_article_cards with articleIds from this turn's search_articles results (in display order, optional reason up to ${ArticleSearchLimits.REASON_CHARS} characters) to show clickable cards, or an empty list after a search with no matches.
    """.trimIndent()

    override val recentArticleIds get() = historyEvidence.recentTitles.keys.toList()
    override val rememberedArticles get() = historyEvidence.rememberedTitles

    override fun currentArticles(): Map<String, String> =
        searchTool.evidence.mapValues { it.value.title }

    override fun displayedContent(): List<AssistantContent> = listOfNotNull(showCardsTool.displayed)

    override fun snapshot(textLimit: Int) = buildJsonObject {
        put("successfulSearches", searchTool.records.size)
        put("queries", nanoJson.encodeToJsonElement(searchTool.records))
        put("knownIds", nanoJson.encodeToJsonElement(searchTool.knownIds.toList()))
        put("candidates", buildJsonArray {
            searchTool.evidence.values.forEach { evidence ->
                add(buildJsonObject {
                    val article = evidence.toModelArticle(textLimit)
                    val hit = if (textLimit == 0) {
                        article.copy(
                            title = article.title.forArticlePrompt(80),
                            sourceName = article.sourceName.forArticlePrompt(40),
                        )
                    } else {
                        article
                    }
                    put("hit", nanoJson.encodeToJsonElement(hit))
                    put(
                        "queryIndex",
                        searchTool.records.indexOfLast { evidence.articleId in it.resultIds },
                    )
                })
            }
        })
        detailsTool.snapshot(textLimit)?.let { put("articleDetails", it) }
        showCardsTool.displayed?.answer?.let { answer ->
            put("shownKind", answer.kind.name)
            put(
                "shownArticleIds",
                nanoJson.encodeToJsonElement(answer.articles.map { it.article.articleId }),
            )
        }
    }

    override fun history(snapshot: AssistantHistorySnapshot, textLimit: Int) =
        nanoJson.encodeToJsonElement(
            boundedHistoryArticles(snapshot = snapshot, snippetChars = textLimit)
        )

    companion object {
        fun create(
            source: LocalArticleSearchRepository,
            request: AssistantTurnRequest,
        ): ArticleSearchCapability? {
            val scope = when (val context = request.context) {
                AssistantContext.Empty -> ArticleSearchScope.All
                is ArticleSearchContext -> context.snapshot().scope
                else -> return null
            }
            val timeZone = TimeZoneContext.System.currentTimeZone()
            val history = articleSearchHistory(request.history)
            val knownIds = history.flatMap { it.articles }.map { it.article.articleId }.toSet()
            val searchTool = SearchArticlesTool(
                source = source,
                scope = scope,
                timeZone = timeZone,
                historyIds = knownIds,
            )
            return ArticleSearchCapability(
                searchTool = searchTool,
                detailsTool = GetArticleDetailsTool(
                    source = source,
                    scope = scope,
                    timeZone = timeZone,
                ),
                showCardsTool = ShowArticleCardsTool(searchTool = searchTool),
                historyEvidence = articleHistoryEvidence(request = request, history = history),
            )
        }
    }
}

/** Stateless batch read of current title, sanitized source name and local publication date. */
internal class GetArticleDetailsTool(
    private val source: LocalArticleSearchRepository,
    private val scope: ArticleSearchScope,
    private val timeZone: TimeZone = TimeZoneContext.System.currentTimeZone(),
) : Tool<ArticleDetailsRequest, JsonObject>(
    argsType = typeToken<ArticleDetailsRequest>(),
    resultType = typeToken<JsonObject>(),
    name = "get_article_details",
    description = "Read current title, source name and publication date (YYYY-MM-DD) for 1..${ArticleSearchLimits.RECOMMENDATIONS} articleIds in scope.",
), AdmittingTool {
    private data class Detail(
        val articleId: String,
        val found: Boolean,
        val title: String? = null,
        val source: String? = null,
        val date: String? = null,
    ) {
        fun toJson(titleLimit: Int, sourceLimit: Int): JsonObject = buildJsonObject {
            put("articleId", articleId)
            put("status", if (found) "FOUND" else "ARTICLE_UNAVAILABLE")
            title?.let { put("title", it.forArticlePrompt(titleLimit)) }
            source?.let { put("source", it.forArticlePrompt(sourceLimit)) }
            date?.let { put("date", it) }
        }
    }

    private val fetched = linkedMapOf<String, Detail>()

    override fun admit(call: MessagePart.Tool.Call): MessagePart.Tool.Result? =
        admitToolArgs<ArticleDetailsRequest>(
            expectedTool = name,
            call = call,
            validate = ::validateArgs,
        )

    override suspend fun execute(args: ArticleDetailsRequest): JsonObject {
        try {
            validateArgs(args)
        } catch (_: IllegalArgumentException) {
            fail("INVALID_ARGUMENT")
        }
        val ids = args.articleIds.distinct()
        val rows = try {
            source.records(scope = scope, articleIds = ids).associateBy { it.articleId }
        } catch (error: AssistantException) {
            fail(error.error.toString())
        }
        val results = ids.map { id ->
            val row = rows[id]
            val detail = if (row == null) {
                Detail(articleId = id, found = false)
            } else {
                val title = row.title
                    ?.takeIf(String::isNotBlank)
                    ?.forArticlePrompt(ArticleSearchLimits.TITLE_INPUT_CHARS)
                    ?.let(::normalizeArticleTitle)
                    ?.takeIf(String::isNotBlank)
                val sourceName = row.sourceNickname?.takeIf(String::isNotBlank) ?: row.sourceTitle
                val sanitizedSource = sourceName
                    ?.plainFeedText()
                    ?.toModelFeedText(limit = AssistantLimits.REPLY_CHARS)
                    ?.takeIf(String::isNotBlank)
                val date = row.dateMillis?.let { millis ->
                    Instant.fromEpochMilliseconds(millis)
                        .toLocalDateTime(timeZone).date.toString()
                }
                Detail(
                    articleId = id,
                    found = true,
                    title = title,
                    source = sanitizedSource,
                    date = date,
                )
            }
            fetched.remove(id)
            fetched[id] = detail
            if (fetched.size > ArticleSearchLimits.CANDIDATES) {
                fetched.remove(fetched.keys.first())
            }
            detail.toJson(
                titleLimit = AssistantLimits.REPLY_CHARS,
                sourceLimit = AssistantLimits.REPLY_CHARS,
            )
        }
        return buildJsonObject {
            put("articles", JsonArray(results))
        }
    }

    fun snapshot(textLimit: Int): JsonArray? {
        if (fetched.isEmpty()) return null
        val limit = if (textLimit == 0) {
            ArticleSearchLimits.RECOMMENDATIONS
        } else {
            ArticleSearchLimits.CANDIDATES
        }
        val titleLimit = if (textLimit == 0) 80 else textLimit
        val sourceLimit = if (textLimit == 0) 40 else textLimit
        return JsonArray(
            fetched.values.toList().takeLast(limit).map {
                it.toJson(titleLimit = titleLimit, sourceLimit = sourceLimit)
            }
        )
    }

    private fun validateArgs(args: ArticleDetailsRequest) {
        require(args.articleIds.isNotEmpty() && args.articleIds.size <= ArticleSearchLimits.RECOMMENDATIONS)
        require(args.articleIds.all { it.isNotBlank() && it.length <= 256 })
    }
}

private class ShowArticleCardsTool(
    private val searchTool: SearchArticlesTool,
) : Tool<ShowArticleCardsRequest, JsonObject>(
    argsType = typeToken<ShowArticleCardsRequest>(),
    resultType = typeToken<JsonObject>(),
    name = "show_article_cards",
    description = "Display clickable article cards from this turn's search_articles results (up to ${ArticleSearchLimits.RECOMMENDATIONS} items, optional reason up to ${ArticleSearchLimits.REASON_CHARS} characters). Pass an empty list only after a completed search with no matches.",
), AdmittingTool {
    var displayed: ArticleSearchContent? = null
        private set

    override fun admit(call: MessagePart.Tool.Call): MessagePart.Tool.Result? =
        admitToolArgs<ShowArticleCardsRequest>(expectedTool = name, call = call)

    override suspend fun execute(args: ShowArticleCardsRequest): JsonObject {
        val selected = args.articles.distinctBy { it.articleId }
        if (selected.size > ArticleSearchLimits.RECOMMENDATIONS) fail("TOO_MANY_ITEMS")
        if (selected.any { it.reason.length > ArticleSearchLimits.REASON_CHARS }) {
            fail("REASON_TOO_LONG")
        }
        if (selected.isEmpty() && searchTool.records.isEmpty()) fail("SEARCH_REQUIRED")
        val recommended = selected.map { choice ->
            val article = searchTool.evidence[choice.articleId] ?: fail("UNKNOWN_ARTICLE_ID")
            RecommendedArticle(article = article, reason = choice.reason)
        }
        val kind = if (recommended.isEmpty()) {
            AssistantAnswerKind.NO_MATCH
        } else {
            AssistantAnswerKind.RESULTS
        }
        displayed = ArticleSearchContent.recommendations(
            ValidatedAssistantAnswer(
                kind = kind,
                text = "",
                articles = recommended,
                hadCandidates = searchTool.evidence.isNotEmpty(),
            )
        )
        return buildJsonObject {
            put("status", "SHOWN")
            if (recommended.isEmpty()) put("kind", kind.name)
            put("count", recommended.size)
        }
    }
}

internal actual val articleSearchRuntimeModule = module {
    single<KoogCapabilityFactory>(named(ArticleSearchContent.CAPABILITY_ID)) {
        val source = get<LocalArticleSearchRepository>()
        KoogCapabilityFactory { request ->
            ArticleSearchCapability.create(
                source = source,
                request = request,
            )
        }
    }
}
