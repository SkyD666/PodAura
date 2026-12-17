package com.skyd.podaura.api.model.bean.feed

import kotlinx.serialization.Serializable

/** Exactly one identifier must be supplied. Use [DEFAULT_FEED_GROUP_ID] for ungrouped feeds. */
@Serializable
data class FeedTarget(
    val feedUrl: String? = null,
    val groupId: String? = null,
)

/** [feedCount] includes any feeds in [failedUrls]. */
data class FeedRefreshResult(
    val feedCount: Int,
    val failedUrls: List<String>,
)

/** Null fields inherit the app's current preferences. Overrides apply to one operation. */
@Serializable
data class ArticleProtection(
    val keepUnread: Boolean? = null,
    val keepFavorite: Boolean? = null,
    val keepPlaylist: Boolean? = null,
    val keepDownloads: Boolean? = null,
)

@Serializable
enum class FeedRemovalAction { CLEAR_ARTICLES, DELETE_FEED, DELETE_GROUP }

/** A group removal deletes member feeds unless [moveToGroupId] names a destination. */
@Serializable
data class FeedRemovalRequest(
    val action: FeedRemovalAction,
    val target: FeedTarget,
    val moveToGroupId: String? = null,
    val keep: ArticleProtection = ArticleProtection(),
)

/** [articleCount] counts articles to be deleted. [protectedCount] counts those excluded by [keep]. */
@Serializable
data class FeedRemovalPreview(
    val request: FeedRemovalRequest,
    val targetName: String,
    val feedCount: Int,
    val articleCount: Int,
    val protectedCount: Int,
    val moveToGroupName: String? = null,
    val keep: ArticleProtection? = null,
    val fingerprint: String,
)
