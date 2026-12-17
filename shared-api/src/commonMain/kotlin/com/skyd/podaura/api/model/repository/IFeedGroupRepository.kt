package com.skyd.podaura.api.model.repository

import com.skyd.podaura.api.model.bean.feed.FeedGroup
import com.skyd.podaura.api.model.bean.feed.FeedGroupResult

interface IFeedGroupRepository {
    suspend fun groups(): List<FeedGroup>
    suspend fun createGroup(name: String): FeedGroupResult
    suspend fun renameGroup(groupId: String, name: String): FeedGroupResult
    suspend fun reorderGroup(groupId: String, position: Int): FeedGroupResult

    /** Append the source subscriptions, preserving their relative order and the emptied group. */
    suspend fun moveGroupFeeds(fromGroupId: String, toGroupId: String): FeedGroupResult

    suspend fun muteGroup(groupId: String, muted: Boolean): FeedGroupResult
    suspend fun setGroupExpanded(groupId: String, expanded: Boolean): FeedGroupResult
}
