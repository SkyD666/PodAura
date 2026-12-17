package com.skyd.podaura.nano.runtime

import com.skyd.podaura.api.model.bean.feed.FeedQuery
import com.skyd.podaura.api.model.bean.feed.FeedRecord
import com.skyd.podaura.nano.capabilities.articles.ArticleSearchCapability
import com.skyd.podaura.nano.capabilities.articles.model.repository.LocalArticleSearchRepository
import com.skyd.podaura.nano.capabilities.feeds.FeedSearchCapability
import com.skyd.podaura.nano.capabilities.feeds.StubFeedRepository
import com.skyd.podaura.nano.capabilities.feeds.model.repository.LocalFeedSearchRepository
import com.skyd.podaura.nano.core.AssistantTurnRequest

internal fun testCapabilities(articles: LocalArticleSearchRepository, feeds: LocalFeedSearchRepository):
    (AssistantTurnRequest) -> List<KoogCapability> = { request ->
    listOfNotNull(ArticleSearchCapability.create(articles, request), FeedSearchCapability.create(feeds, request))
}

internal fun emptyFeedSource() = LocalFeedSearchRepository(object : StubFeedRepository() {
    override suspend fun query(query: FeedQuery) = emptyList<FeedRecord>()
})
