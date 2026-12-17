package com.skyd.podaura.nano.capabilities.articles

import ai.koog.agents.core.tools.Tool
import ai.koog.agents.core.tools.fail
import ai.koog.prompt.message.MessagePart
import ai.koog.serialization.typeToken
import co.touchlab.kermit.Logger
import com.skyd.podaura.api.model.bean.article.ArticleQuery
import com.skyd.podaura.api.model.bean.article.ArticleSearchScope
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleSearchError
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleSearchLimits
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleSearchPage
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleSearchQuery
import com.skyd.podaura.nano.capabilities.articles.model.bean.AssistantArticle
import com.skyd.podaura.nano.capabilities.articles.model.repository.LocalArticleSearchRepository
import com.skyd.podaura.nano.capabilities.toModelFeedText
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.runtime.nanoJson
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.serialization.Serializable

@Serializable
internal data class SearchToolReply(val page: ArticleSearchPage? = null, val error: String? = null)

@Serializable
internal data class QueryRecord(
    val query: ArticleSearchQuery,
    val publishedFromMillis: Long?,
    val publishedBeforeMillis: Long?,
    val resultIds: List<String>,
    val hasMore: Boolean,
)

/** Per-turn article evidence and argument checks. The runtime counts tool calls. */
internal class SearchArticlesTool(
    private val source: LocalArticleSearchRepository,
    val scope: ArticleSearchScope,
    private val timeZone: TimeZone,
    historyIds: Set<String>,
) : Tool<ArticleSearchQuery, SearchToolReply>(
    argsType = typeToken<ArticleSearchQuery>(),
    resultType = typeToken<SearchToolReply>(),
    name = "search_articles",
    description = """
        Search local articles and episodes in scope. Up to 6 keywords of 80 characters each, ${ArticleSearchLimits.SEARCH_RESULTS} results per call.
        Local dates (YYYY-MM-DD) include publishedFrom and exclude publishedBefore. dateMillis is Unix time in milliseconds or null.
        withinArticleIds and excludeArticleIds take up to ${ArticleSearchLimits.CANDIDATES} IDs each. Empty withinArticleIds matches nothing.
    """.trimIndent(),
) {
    private val logger = Logger.withTag("com.skyd.podaura.nano.SearchArticlesTool")
    val evidence = linkedMapOf<String, AssistantArticle>()
    val records = mutableListOf<QueryRecord>()
    val knownIds = historyIds.toMutableSet()

    /** Returns a sanitized protocol error, or a fully checked call safe to pass to Koog. */
    fun admit(call: MessagePart.Tool.Call): MessagePart.Tool.Result? {
        if (call.tool != name) return error(call, "UNKNOWN_TOOL")
        return try {
            require(call.args.length <= 16_384)
            resolve(nanoJson.decodeFromString<ArticleSearchQuery>(call.args))
            null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error(call, "INVALID_ARGUMENT")
        }
    }

    override suspend fun execute(args: ArticleSearchQuery): SearchToolReply {
        val query = resolve(args)
        return try {
            val page = source.search(scope, query)
            val items = page.items.asSequence()
                .filter { it.articleId.isNotBlank() && it.articleId.length <= 256 }
                .distinctBy { it.articleId }
                .take(query.limit)
                .filter { it.articleId in evidence || evidence.size < ArticleSearchLimits.CANDIDATES }
                .onEach {
                    evidence[it.articleId] = it
                    knownIds += it.articleId
                }
                .map { it.toModelArticle() }
                .toList()
            records += QueryRecord(
                args.copy(keywords = query.keywords), query.publishedFromMillis,
                query.publishedBeforeMillis, items.map { it.articleId }, page.hasMore,
            )
            logger.d {
                "Article search: call=${records.size}, limit=${query.limit}, " +
                        "returned=${items.size}, candidates=${evidence.size}, hasMore=${page.hasMore}"
            }
            SearchToolReply(page = ArticleSearchPage(items, page.hasMore))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            fail(
                if ((failure as? AssistantException)?.error == ArticleSearchError.SEARCH_FIELDS_DISABLED) {
                    ArticleSearchError.SEARCH_FIELDS_DISABLED.name
                } else {
                    ArticleSearchError.LOCAL_SEARCH.name
                }
            )
        }
    }

    internal fun resolve(args: ArticleSearchQuery): ArticleQuery {
        require(args.keywords.size <= 6 && args.keywords.all { it.length <= 80 })
        fun ids(values: List<String>?) {
            require(
                values == null || values.size <= ArticleSearchLimits.CANDIDATES &&
                        values.all { it.isNotBlank() && it.length <= 256 })
        }
        ids(args.withinArticleIds)
        ids(args.excludeArticleIds)
        fun date(value: String?): Long? = value?.let {
            require(Regex("\\d{4}-\\d{2}-\\d{2}").matches(it))
            LocalDate.parse(it).atStartOfDayIn(timeZone).toEpochMilliseconds()
        }

        val query = ArticleQuery(
            keywords = args.keywords.map(String::trim).filter(String::isNotEmpty).distinct(),
            match = args.match,
            publishedFromMillis = date(args.publishedFrom),
            publishedBeforeMillis = date(args.publishedBefore),
            read = args.read, favorite = args.favorite,
            withinArticleIds = args.withinArticleIds?.distinct(),
            excludeArticleIds = args.excludeArticleIds.distinct(),
            // Candidate recall must not depend on how many recommendations the model wants to show.
            limit = ArticleSearchLimits.SEARCH_RESULTS,
        )
        val from = query.publishedFromMillis
        val before = query.publishedBeforeMillis
        require(from == null || before == null || from < before)
        return query
    }

    private fun error(call: MessagePart.Tool.Call, code: String) = MessagePart.Tool.Result(
        id = call.id,
        tool = call.tool,
        output = nanoJson.encodeToString(SearchToolReply(error = code)),
        isError = true,
    )
}

/** Project local card data for tool replies, rebuilt prompts and history. */
internal fun AssistantArticle.toModelArticle(
    snippetChars: Int = ArticleSearchLimits.SNIPPET_CHARS
) = copy(
    title = title.take(200),
    sourceName = sourceName.toModelFeedText(limit = 100),
    snippet = snippet.take(snippetChars),
)
