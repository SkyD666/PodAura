package com.skyd.podaura.model.repository.feed

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.room3.withReadTransaction
import androidx.room3.withWriteTransaction
import com.skyd.podaura.api.model.bean.feed.DEFAULT_FEED_GROUP_ID
import com.skyd.podaura.api.model.bean.feed.FeedGroup
import com.skyd.podaura.api.model.bean.feed.FeedGroupResult
import com.skyd.podaura.api.model.bean.feed.FeedWriteError
import com.skyd.podaura.api.model.repository.IFeedGroupRepository
import com.skyd.podaura.ext.getOrDefaultSuspend
import com.skyd.podaura.ext.put
import com.skyd.podaura.model.bean.group.GroupBean
import com.skyd.podaura.model.db.AppDatabase
import com.skyd.podaura.model.db.dao.GroupDao
import com.skyd.podaura.model.preference.appearance.feed.FeedDefaultGroupExpandPreference
import kotlinx.coroutines.flow.first
import org.jetbrains.compose.resources.getString
import podaura.shared.generated.resources.Res
import podaura.shared.generated.resources.default_feed_group
import kotlin.uuid.Uuid

internal class FeedGroupRepository(
    private val database: AppDatabase,
    private val reorder: ReorderGroupRepository,
    private val preferences: DataStore<Preferences>,
) : IFeedGroupRepository {
    private val groups = database.groupDao()
    private val feeds = database.feedDao()

    private data class DefaultGroupMeta(val name: String, val expanded: Boolean)

    private suspend fun defaultGroupMeta(): DefaultGroupMeta = DefaultGroupMeta(
        name = getString(Res.string.default_feed_group),
        expanded = preferences.getOrDefaultSuspend(FeedDefaultGroupExpandPreference),
    )

    override suspend fun groups(): List<FeedGroup> {
        val defaultMeta = defaultGroupMeta()
        return database.withReadTransaction { snapshot(defaultMeta) }
    }

    private suspend fun snapshot(defaultMeta: DefaultGroupMeta): List<FeedGroup> {
        val counts = groups.feedCounts().associateBy { it.groupId }
        val all = groups.orderedGroups()
        return buildList {
            add(
                FeedGroup(
                    id = DEFAULT_FEED_GROUP_ID,
                    name = defaultMeta.name,
                    position = null,
                    expanded = defaultMeta.expanded,
                    feedCount = counts[null]?.feedCount ?: 0,
                    mutedCount = counts[null]?.mutedCount ?: 0,
                )
            )
            all.forEachIndexed { index, group ->
                val count = counts[group.groupId]
                add(
                    FeedGroup(
                        id = group.groupId,
                        name = group.name,
                        position = index + 1,
                        expanded = group.isExpanded,
                        feedCount = count?.feedCount ?: 0,
                        mutedCount = count?.mutedCount ?: 0,
                    )
                )
            }
        }
    }

    override suspend fun createGroup(name: String): FeedGroupResult =
        saveGroupName(groupId = null, name = name.trim())

    override suspend fun renameGroup(groupId: String, name: String): FeedGroupResult =
        saveGroupName(groupId = groupId, name = name.trim())

    private suspend fun saveGroupName(groupId: String?, name: String): FeedGroupResult {
        if (groupId == DEFAULT_FEED_GROUP_ID) {
            return FeedGroupResult(error = FeedWriteError.DEFAULT_GROUP)
        }
        if (name.isBlank()) {
            return FeedGroupResult(error = FeedWriteError.INVALID_NAME)
        }
        val defaultMeta = defaultGroupMeta()
        return database.withWriteTransaction {
            val ordered = groups.orderedGroups()
            if (groupId != null && ordered.none { it.groupId == groupId }) {
                return@withWriteTransaction FeedGroupResult(error = FeedWriteError.GROUP_NOT_FOUND)
            }
            val duplicateId = when {
                defaultMeta.name.equals(name, ignoreCase = true) -> DEFAULT_FEED_GROUP_ID
                else -> ordered.firstOrNull {
                    it.groupId != groupId && it.name.equals(name, ignoreCase = true)
                }?.groupId
            }
            if (duplicateId != null) {
                return@withWriteTransaction FeedGroupResult(
                    group = groupSnapshot(id = duplicateId, defaultMeta = defaultMeta, ordered = ordered),
                    error = FeedWriteError.DUPLICATE_GROUP_NAME,
                )
            }
            val id = groupId ?: Uuid.random().toString()
            if (groupId == null) {
                groups.setGroup(
                    GroupBean(
                        groupId = id,
                        name = name,
                        isExpanded = true,
                        orderPosition = groups.getMaxOrder() + GroupDao.ORDER_DELTA,
                    )
                )
            } else {
                groups.renameGroup(groupId = id, name = name)
            }
            result(id = id, defaultMeta = defaultMeta)
        }
    }

    override suspend fun reorderGroup(groupId: String, position: Int): FeedGroupResult {
        if (groupId == DEFAULT_FEED_GROUP_ID) {
            return FeedGroupResult(error = FeedWriteError.DEFAULT_GROUP)
        }
        return database.withWriteTransaction {
            val ordered = groups.orderedGroups()
            val index = ordered.indexOfFirst { it.groupId == groupId }
            if (index < 0) {
                return@withWriteTransaction FeedGroupResult(error = FeedWriteError.GROUP_NOT_FOUND)
            }
            if (position !in 1..ordered.size) {
                return@withWriteTransaction FeedGroupResult(error = FeedWriteError.INVALID_POSITION)
            }
            val changed = reorder.reorderGroup(fromIndex = index, toIndex = position - 1).first()
            result(id = groupId, count = changed)
        }
    }

    override suspend fun moveGroupFeeds(fromGroupId: String, toGroupId: String): FeedGroupResult {
        val defaultMeta = if (toGroupId == DEFAULT_FEED_GROUP_ID) defaultGroupMeta() else null
        return database.withWriteTransaction {
            if (!exists(fromGroupId) || !exists(toGroupId)) {
                return@withWriteTransaction FeedGroupResult(error = FeedWriteError.GROUP_NOT_FOUND)
            }
            if (fromGroupId == toGroupId) {
                return@withWriteTransaction result(id = toGroupId, count = 0, defaultMeta = defaultMeta)
            }
            val count = groups.moveGroupFeedsTo(
                fromGroupId = fromGroupId.storedGroupId(),
                toGroupId = toGroupId.storedGroupId(),
            )
            result(id = toGroupId, count = count, defaultMeta = defaultMeta)
        }
    }

    override suspend fun muteGroup(groupId: String, muted: Boolean): FeedGroupResult {
        val defaultMeta = if (groupId == DEFAULT_FEED_GROUP_ID) defaultGroupMeta() else null
        return database.withWriteTransaction {
            if (!exists(groupId)) {
                return@withWriteTransaction FeedGroupResult(error = FeedWriteError.GROUP_NOT_FOUND)
            }
            val count = feeds.muteFeedsInGroup(groupId = groupId.storedGroupId(), mute = muted)
            result(id = groupId, count = count, defaultMeta = defaultMeta)
        }
    }

    override suspend fun setGroupExpanded(groupId: String, expanded: Boolean): FeedGroupResult {
        if (groupId == DEFAULT_FEED_GROUP_ID) {
            preferences.put(FeedDefaultGroupExpandPreference.key, expanded)
            val defaultMeta = DefaultGroupMeta(
                name = getString(Res.string.default_feed_group),
                expanded = expanded,
            )
            return database.withReadTransaction { result(id = groupId, defaultMeta = defaultMeta) }
        }
        return database.withWriteTransaction {
            if (groups.changeGroupExpanded(groupId = groupId, expanded = expanded) == 0) {
                return@withWriteTransaction FeedGroupResult(error = FeedWriteError.GROUP_NOT_FOUND)
            }
            result(id = groupId)
        }
    }

    private suspend fun exists(id: String) =
        id == DEFAULT_FEED_GROUP_ID || groups.getGroupByIdOrNull(id) != null

    private suspend fun groupSnapshot(
        id: String,
        defaultMeta: DefaultGroupMeta? = null,
        ordered: List<GroupBean>? = null,
    ): FeedGroup {
        val counts = groups.feedCounts().associateBy { it.groupId }
        if (id == DEFAULT_FEED_GROUP_ID) {
            val meta = checkNotNull(defaultMeta)
            return FeedGroup(
                id = DEFAULT_FEED_GROUP_ID,
                name = meta.name,
                position = null,
                expanded = meta.expanded,
                feedCount = counts[null]?.feedCount ?: 0,
                mutedCount = counts[null]?.mutedCount ?: 0,
            )
        }
        val all = ordered ?: groups.orderedGroups()
        val index = all.indexOfFirst { it.groupId == id }
        val group = all[index]
        val count = counts[group.groupId]
        return FeedGroup(
            id = group.groupId,
            name = group.name,
            position = index + 1,
            expanded = group.isExpanded,
            feedCount = count?.feedCount ?: 0,
            mutedCount = count?.mutedCount ?: 0,
        )
    }

    private suspend fun result(
        id: String,
        count: Int = 1,
        defaultMeta: DefaultGroupMeta? = null,
    ) = FeedGroupResult(
        group = groupSnapshot(id = id, defaultMeta = defaultMeta),
        affectedCount = count,
    )
}

internal fun String?.storedGroupId(): String? = takeUnless { it == DEFAULT_FEED_GROUP_ID }
