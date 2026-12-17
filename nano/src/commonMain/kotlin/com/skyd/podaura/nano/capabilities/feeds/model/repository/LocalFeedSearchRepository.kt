package com.skyd.podaura.nano.capabilities.feeds.model.repository

import com.skyd.podaura.api.model.bean.feed.FeedQuery
import com.skyd.podaura.api.model.bean.feed.FeedRecord
import com.skyd.podaura.api.model.repository.IFeedRepository
import com.skyd.podaura.nano.capabilities.feeds.model.bean.FeedSearchError
import com.skyd.podaura.nano.capabilities.feeds.model.bean.FeedSearchLimits
import com.skyd.podaura.nano.core.AssistantException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

class LocalFeedSearchRepository(private val repository: IFeedRepository) {
    suspend fun exists(feedUrl: String): Boolean =
        search(FeedQuery(withinFeedUrls = listOf(feedUrl), limit = 1))
            .any { it.url == feedUrl }

    internal suspend fun search(query: FeedQuery): List<FeedRecord> = withContext(Dispatchers.IO) {
        try {
            require(query.limit in 1..FeedSearchLimits.SEARCH_RESULTS + 1)
            require(query.keywords.size <= 6 && query.keywords.all { it.isNotBlank() && it.length <= 80 })
            repository.query(query).take(query.limit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw AssistantException(FeedSearchError.LOCAL_SEARCH)
        }
    }
}
