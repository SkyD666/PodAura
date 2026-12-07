package com.skyd.podaura.nano.capabilities.articles

import ai.koog.prompt.message.MessagePart
import ai.koog.prompt.structure.json.JsonStructure
import com.skyd.podaura.api.model.bean.article.ArticleSearchScope
import com.skyd.podaura.nano.capabilities.ArticleTargetSource
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleRecommendation
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleReferences
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleSearchContent
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleSearchContext
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleSearchLimits
import com.skyd.podaura.nano.capabilities.articles.model.bean.RecommendedArticle
import com.skyd.podaura.nano.capabilities.articles.model.bean.ValidatedAssistantAnswer
import com.skyd.podaura.nano.capabilities.articles.model.bean.forArticlePrompt
import com.skyd.podaura.nano.capabilities.articles.model.repository.LocalArticleSearchRepository
import com.skyd.podaura.nano.core.AssistantAnswerKind
import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.core.AssistantContext
import com.skyd.podaura.nano.core.AssistantHistorySnapshot
import com.skyd.podaura.nano.core.AssistantHistoryTurn
import com.skyd.podaura.nano.core.AssistantTurnRequest
import com.skyd.podaura.nano.runtime.CapabilityResult
import com.skyd.podaura.nano.runtime.KoogCapability
import com.skyd.podaura.nano.runtime.KoogCapabilityFactory
import com.skyd.podaura.nano.runtime.nanoJson
import kotlinx.datetime.TimeZone
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import org.koin.core.qualifier.named
import org.koin.dsl.module

internal class ArticleSearchCapability private constructor(
    private val tool: SearchArticlesTool,
    private val historyEvidence: ArticleHistoryEvidence,
    private val lookupTool: ArticleFieldLookup,
) : KoogCapability, ArticleTargetSource {
    override val id = ArticleSearchContent.CAPABILITY_ID
    override val tools = listOf(tool, lookupTool)
    override fun replyReference(
        kind: AssistantAnswerKind?,
        displayed: AssistantContent?
    ): ArticleReferences? {
        val state = lookupTool.reference ?: return null
        if (state.needsSelection && (kind == null || kind == AssistantAnswerKind.CLARIFICATION)) {
            val shown = ArticleReferences.from(displayed?.historySnapshot()) ?: return state
            return state.copy(
                items = shown.items,
                selectedId = null,
                choiceIds = shown.items.map { it.id }
            )
        }
        if (displayed != null) return null
        return if (state.needsSelection) {
            state.copy(pendingField = null, needsSelection = false, choiceIds = emptyList())
        } else state
    }

    override suspend fun prepare() = lookupTool.prepare()
    override val selectionSchema = JsonStructure.create<ArticleSelection>().schema.schema
    override val instructions =
        "search_articles searches local articles and podcast episodes in the authorized scope. " +
                "withinArticleIds and excludeArticleIds filter by article ID."
    override val selectionInstructions =
        """An optional article card takes {"articles":[{"articleId":"…"}]} using current search results, in the specified order. Snippets are excerpts. Each item may include a reason of up to ${ArticleSearchLimits.REASON_CHARS} characters."""

    override fun admit(call: MessagePart.Tool.Call) =
        if (call.tool == lookupTool.name) lookupTool.admit(call) else tool.admit(call)

    override val recentArticleIds get() = historyEvidence.recentTitles.keys.toList()
    override val rememberedArticles get() = historyEvidence.rememberedTitles
    override val focusedArticleId get() = historyEvidence.focusedId

    override fun currentArticles(): Map<String, String> =
        tool.evidence.mapValues { it.value.title }

    override fun snapshot(textLimit: Int) = buildJsonObject {
        put("successfulSearches", tool.records.size)
        put("queries", nanoJson.encodeToJsonElement(tool.records))
        put("knownIds", nanoJson.encodeToJsonElement(tool.knownIds.toList()))
        put("candidates", buildJsonArray {
            tool.evidence.values.forEach { evidence ->
                add(buildJsonObject {
                    val hit = if (textLimit == 0) {
                        evidence.copy(
                            title = evidence.title.forArticlePrompt(80),
                            sourceName = evidence.sourceName.forArticlePrompt(40),
                            snippet = "",
                        )
                    } else {
                        evidence.bounded(textLimit)
                    }
                    put("hit", nanoJson.encodeToJsonElement(hit))
                    put(
                        "queryIndex",
                        tool.records.indexOfLast { evidence.articleId in it.resultIds }
                    )
                })
            }
        })
    }

    override fun toolSnapshot(textLimit: Int, lookupTitleLimit: Int) = buildJsonObject {
        snapshot(textLimit).forEach { (key, value) -> put(key, value) }
        put("lookup", lookupTool.snapshot(lookupTitleLimit))
    }

    override fun history(snapshot: AssistantHistorySnapshot, textLimit: Int) =
        if (snapshot.payload.startsWith("{")) {
            ArticleReferences.from(snapshot)?.let { nanoJson.encodeToJsonElement(it.forPrompt()) }
        } else {
            nanoJson.encodeToJsonElement(
                articleSearchHistory(
                    listOf(AssistantHistoryTurn(question = "", reply = "", content = snapshot))
                ).single().articles.map { it.copy(article = it.article.bounded(textLimit)) }
            )
        }

    override fun validate(kind: AssistantAnswerKind, output: JsonObject): CapabilityResult {
        val selection = nanoJson.decodeFromJsonElement<ArticleSelection>(output)
        if (kind == AssistantAnswerKind.NO_MATCH) {
            require(tool.records.isNotEmpty())
        }
        val articles = selection.articles.distinctBy { it.articleId }.map { choice ->
            require(choice.reason.length <= ArticleSearchLimits.REASON_CHARS)
            RecommendedArticle(
                article = tool.evidence.getValue(choice.articleId),
                reason = choice.reason
            )
        }
        val answer = ValidatedAssistantAnswer(
            kind = kind, text = "", articles = articles, hadCandidates = tool.evidence.isNotEmpty(),
        )
        val content = ArticleSearchContent.recommendations(answer)
        return CapabilityResult(
            content = content,
            itemCount = answer.articles.size,
        )
    }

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
            val history = articleSearchHistory(request.history)
            val knownIds = history.flatMap { it.articles }.map { it.article.articleId }.toSet()
            val references = latestArticleReferences(request)
            return ArticleSearchCapability(
                tool = SearchArticlesTool(
                    source = source,
                    scope = scope,
                    timeZone = TimeZone.currentSystemDefault(),
                    historyIds = knownIds,
                ),
                historyEvidence = articleHistoryEvidence(latest = references, history = history),
                lookupTool = ArticleFieldLookup(
                    source = source,
                    scope = scope,
                    references = references ?: ArticleReferences(items = emptyList()),
                ),
            )
        }
    }
}

@Serializable
private data class ArticleSelection(val articles: List<ArticleRecommendation>)

internal actual val articleSearchRuntimeModule = module {
    single<KoogCapabilityFactory>(named(ArticleSearchContent.CAPABILITY_ID)) {
        val source = get<LocalArticleSearchRepository>()
        KoogCapabilityFactory { request ->
            ArticleSearchCapability.create(
                source = source,
                request = request
            )
        }
    }
}
