package com.skyd.podaura.nano.capabilities.feeds

import com.skyd.podaura.api.model.bean.feed.ArticleProtection
import com.skyd.podaura.api.model.bean.feed.FeedChanges
import com.skyd.podaura.api.model.bean.feed.FeedQuery
import com.skyd.podaura.api.model.bean.feed.FeedRecord
import com.skyd.podaura.api.model.bean.feed.FeedRefreshResult
import com.skyd.podaura.api.model.bean.feed.FeedRemovalPreview
import com.skyd.podaura.api.model.bean.feed.FeedRemovalRequest
import com.skyd.podaura.api.model.bean.feed.FeedTarget
import com.skyd.podaura.api.model.bean.feed.FeedWriteResult
import com.skyd.podaura.api.model.repository.IFeedRepository
import kotlin.test.fail

internal abstract class StubFeedRepository : IFeedRepository {
    override suspend fun query(query: FeedQuery): List<FeedRecord> = fail("Unexpected feed query")

    override suspend fun add(url: String, changes: FeedChanges, allowPartial: Boolean): FeedWriteResult =
        fail("Unexpected feed addition")

    override suspend fun edit(url: String, changes: FeedChanges, allowPartial: Boolean): FeedWriteResult =
        fail("Unexpected feed edit")

    override suspend fun reorderFeed(url: String, position: Int): FeedWriteResult =
        fail("Unexpected feed reorder")

    override suspend fun refresh(
        target: FeedTarget?,
        full: Boolean,
        includeMuted: Boolean,
    ): FeedRefreshResult? = fail("Unexpected feed refresh")

    override suspend fun markRead(target: FeedTarget): Int? = fail("Unexpected mark read")

    override suspend fun articleProtection(): ArticleProtection = fail("Unexpected settings lookup")

    override suspend fun previewRemoval(request: FeedRemovalRequest): FeedRemovalPreview? =
        fail("Unexpected removal preview")

    override suspend fun executeRemoval(preview: FeedRemovalPreview): Boolean = fail("Unexpected removal")
}
