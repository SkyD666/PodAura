package com.skyd.podaura.nano.capabilities

import com.skyd.podaura.api.model.bean.article.ArticleSearchScope
import com.skyd.podaura.nano.core.AssistantContext

interface ArticleTargetContext : AssistantContext {
    val scope: ArticleSearchScope
}

/** Local IDs in recommendation order and live evidence from this turn's tool calls. */
internal interface ArticleTargetSource {
    val recentArticleIds: List<String> get() = emptyList()
    val rememberedArticles: Map<String, String> get() = emptyMap()
    val focusedArticleId: String? get() = null
    fun currentArticles(): Map<String, String>
}

/** Ordinals describe one displayed list. Distinct histories cannot be concatenated into a new display order. */
internal class ArticleTargets(private val sources: List<ArticleTargetSource>) {
    val recentArticleIds = sources
        .map { it.recentArticleIds }
        .filter { it.isNotEmpty() }
        .distinct()
        .singleOrNull()
        .orEmpty()
    val focusedArticleId = sources
        .mapNotNull { it.focusedArticleId }
        .distinct()
        .singleOrNull()
        ?.takeIf { it in recentArticleIds }
    val rememberedArticles =
        agreedTargets(sources.map { it.rememberedArticles }).filterValuesNotNull()

    fun currentArticles() = agreedTargets(sources.map { it.currentArticles() })

    fun candidates(
        context: Map<String, String>,
        current: Map<String, String?> = currentArticles()
    ): Map<String, String> {
        // Keep conflicts until after merging so older titles cannot revive them.
        return (rememberedArticles + context + current).filterValuesNotNull()
    }
}

internal fun <T : Any> agreedTargets(sources: List<Map<String, T>>): Map<String, T?> =
    sources
        .flatMap { it.entries }
        .groupBy({ it.key }, { it.value })
        .mapValues { (_, values) -> values.distinct().singleOrNull() }

internal fun <T : Any> Map<String, T?>.filterValuesNotNull(): Map<String, T> =
    mapNotNull { (id, value) -> value?.let { id to it } }.toMap()
