package com.skyd.podaura.nano.capabilities.articles

import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleSearchContent
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleSearchLimits
import com.skyd.podaura.nano.capabilities.articles.model.bean.RecommendedArticle
import com.skyd.podaura.nano.core.AssistantHistorySnapshot
import com.skyd.podaura.nano.core.AssistantHistoryTurn
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.AssistantTurnRequest
import com.skyd.podaura.nano.model.bean.forCapability
import com.skyd.podaura.nano.model.bean.snapshotsFor
import kotlinx.serialization.Serializable

internal data class ArticleHistoryEvidence(
    val recentTitles: Map<String, String>,
    val rememberedTitles: Map<String, String>,
)

internal fun articleHistoryEvidence(
    request: AssistantTurnRequest,
    history: List<ArticleHistoryTurn>,
): ArticleHistoryEvidence {
    val latestSnapshot = (request.latestLocalSnapshot ?: request.history.lastOrNull()?.content)
        .snapshotsFor(ArticleSearchContent.CAPABILITY_ID)
        .lastOrNull()
    val recent = ArticleSearchContent.historyArticles(latestSnapshot)
        .take(ArticleSearchLimits.RECOMMENDATIONS)
        .filter { it.article.articleId.isNotBlank() && it.article.articleId.length <= 256 }
        .associate { it.article.articleId to it.article.title.take(200) }
    val remembered = (recent.toList() + history.asReversed().flatMap { turn ->
        turn.articles.map { it.article.articleId to it.article.title }
    }).distinctBy { it.first }.toMap()
    return ArticleHistoryEvidence(
        recentTitles = recent,
        rememberedTitles = remembered,
    )
}

internal fun boundedHistoryArticles(
    snapshot: AssistantHistorySnapshot?,
    snippetChars: Int = ArticleSearchLimits.SNIPPET_CHARS,
): List<RecommendedArticle> = ArticleSearchContent.historyArticles(snapshot)
    .take(ArticleSearchLimits.RECOMMENDATIONS)
    .filter { it.article.articleId.isNotBlank() && it.article.articleId.length <= 256 }
    .map {
        it.copy(
            article = it.article.toModelArticle(snippetChars = snippetChars),
            reason = it.reason.take(ArticleSearchLimits.REASON_CHARS),
        )
    }

/** Read only article history and keep its text and article count within the limits. */
internal fun articleSearchHistory(history: List<AssistantHistoryTurn>): List<ArticleHistoryTurn> {
    val seenIds = mutableSetOf<String>()
    return history.takeLast(AssistantLimits.HISTORY_TURNS).asReversed().map { turn ->
        val snapshot = turn.content.forCapability(ArticleSearchContent.CAPABILITY_ID)
        val articles = boundedHistoryArticles(snapshot)
            .filter { seenIds.size < ArticleSearchLimits.CANDIDATES && seenIds.add(it.article.articleId) }
        ArticleHistoryTurn(
            question = turn.question.take(AssistantLimits.INPUT_CHARS),
            reply = turn.reply.take(AssistantLimits.HISTORY_REPLY_CHARS),
            articles = articles,
        )
    }.asReversed()
}

@Serializable
internal data class ArticleHistoryTurn(
    val question: String,
    val reply: String,
    val articles: List<RecommendedArticle>,
)
