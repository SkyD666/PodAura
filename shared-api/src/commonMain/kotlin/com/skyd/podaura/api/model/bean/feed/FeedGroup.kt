package com.skyd.podaura.api.model.bean.feed

const val DEFAULT_FEED_GROUP_ID = "default"

/** Custom groups have one-based positions. The virtual default group always comes first. */
data class FeedGroup(
    val id: String,
    val name: String,
    val position: Int?,
    val expanded: Boolean,
    val feedCount: Int,
    val mutedCount: Int,
)

data class FeedGroupResult(
    val group: FeedGroup? = null,
    val error: FeedWriteError? = null,
    val affectedCount: Int = 0,
)
