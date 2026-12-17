package com.skyd.podaura.api.model.repository

import com.skyd.podaura.api.model.bean.feed.ArticleProtection
import com.skyd.podaura.api.model.bean.feed.FeedChanges
import com.skyd.podaura.api.model.bean.feed.FeedQuery
import com.skyd.podaura.api.model.bean.feed.FeedRecord
import com.skyd.podaura.api.model.bean.feed.FeedRefreshResult
import com.skyd.podaura.api.model.bean.feed.FeedRemovalPreview
import com.skyd.podaura.api.model.bean.feed.FeedRemovalRequest
import com.skyd.podaura.api.model.bean.feed.FeedTarget
import com.skyd.podaura.api.model.bean.feed.FeedWriteResult

interface IFeedRepository {
    /** Read saved subscriptions without fetching or changing them. */
    suspend fun query(query: FeedQuery): List<FeedRecord>

    /** Fetch and save a new feed. An existing subscription is always left intact. */
    suspend fun add(
        url: String,
        changes: FeedChanges = FeedChanges(),
        allowPartial: Boolean = false,
    ): FeedWriteResult

    suspend fun edit(
        url: String,
        changes: FeedChanges,
        allowPartial: Boolean = true,
    ): FeedWriteResult

    /** Move a subscription to a one-based position within its current group. */
    suspend fun reorderFeed(url: String, position: Int): FeedWriteResult

    /** A null target refreshes all subscriptions. Invalid or missing targets return null. */
    suspend fun refresh(
        target: FeedTarget? = null,
        full: Boolean = false,
        includeMuted: Boolean = target != null,
    ): FeedRefreshResult?

    /** Returns the number of newly read articles, or null for an invalid or missing target. */
    suspend fun markRead(target: FeedTarget): Int?

    /** Returns the app's current deletion preferences with every field populated. */
    suspend fun articleProtection(): ArticleProtection

    /** Returns null for an invalid operation or missing target. */
    suspend fun previewRemoval(request: FeedRemovalRequest): FeedRemovalPreview?

    /** Applies the operation only if its targets, scope and effects still match the preview. */
    suspend fun executeRemoval(preview: FeedRemovalPreview): Boolean
}
