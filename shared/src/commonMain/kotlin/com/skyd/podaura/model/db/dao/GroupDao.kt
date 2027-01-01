package com.skyd.podaura.model.db.dao

import androidx.paging.PagingSource
import androidx.room3.Dao
import androidx.room3.DaoReturnTypeConverters
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.RewriteQueriesToDropUnusedColumns
import androidx.room3.Transaction
import androidx.room3.paging.PagingSourceDaoReturnTypeConverter
import com.skyd.fundation.di.get
import com.skyd.podaura.model.bean.feed.FEED_TABLE_NAME
import com.skyd.podaura.model.bean.feed.FeedBean
import com.skyd.podaura.model.bean.group.GROUP_TABLE_NAME
import com.skyd.podaura.model.bean.group.GroupBean
import com.skyd.podaura.model.bean.group.GroupWithFeedBean
import com.skyd.podaura.model.bean.group.groupfeed.GroupOrFeedBean
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

@Dao
@DaoReturnTypeConverters(PagingSourceDaoReturnTypeConverter::class)
interface GroupDao {
    @Transaction
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun setGroup(groupBean: GroupBean)

    @Transaction
    @Query("SELECT * FROM `$GROUP_TABLE_NAME` WHERE ${GroupBean.GROUP_ID_COLUMN} = :groupId")
    suspend fun getGroupByIdOrNull(groupId: String): GroupBean?

    suspend fun getGroupById(groupId: String): GroupBean =
        checkNotNull(getGroupByIdOrNull(groupId)) { "Group not found: $groupId" }

    @Query(
        "SELECT * FROM `$GROUP_TABLE_NAME` " +
                "ORDER BY ${GroupBean.ORDER_POSITION_COLUMN}, ${GroupBean.GROUP_ID_COLUMN}"
    )
    suspend fun orderedGroups(): List<GroupBean>

    @Query(
        "SELECT ${FeedBean.GROUP_ID_COLUMN}, COUNT(*) AS feedCount, " +
                "SUM(${FeedBean.MUTE_COLUMN}) AS mutedCount FROM `$FEED_TABLE_NAME` " +
                "GROUP BY ${FeedBean.GROUP_ID_COLUMN}"
    )
    suspend fun feedCounts(): List<GroupFeedCount>

    @Query(
        "SELECT ${FeedBean.GROUP_ID_COLUMN}, COUNT(*) AS feedCount, " +
                "SUM(${FeedBean.MUTE_COLUMN}) AS mutedCount FROM `$FEED_TABLE_NAME` " +
                "GROUP BY ${FeedBean.GROUP_ID_COLUMN}"
    )
    fun observeFeedCounts(): Flow<List<GroupFeedCount>>

    @Transaction
    @Query("DELETE FROM `$GROUP_TABLE_NAME` WHERE ${GroupBean.GROUP_ID_COLUMN} = :groupId")
    suspend fun innerRemoveGroup(groupId: String): Int

    @Transaction
    @Query(
        "UPDATE `$GROUP_TABLE_NAME` SET ${GroupBean.NAME_COLUMN} = :name " +
                "WHERE ${GroupBean.GROUP_ID_COLUMN} = :groupId"
    )
    suspend fun renameGroup(groupId: String, name: String): Int


    @Transaction
    suspend fun removeGroupWithFeed(groupId: String): Int {
        innerRemoveGroup(groupId)
        return get<FeedDao>().removeFeedByGroupId(groupId)
    }

    @Transaction
    @Query(
        "SELECT * FROM `$GROUP_TABLE_NAME` " +
                "ORDER BY ${GroupBean.ORDER_POSITION_COLUMN}, ${GroupBean.GROUP_ID_COLUMN} " +
                "LIMIT 1 OFFSET :index"
    )
    suspend fun getNth(index: Int): GroupBean?

    @Transaction
    @Query("SELECT COALESCE(MAX(`${GroupBean.ORDER_POSITION_COLUMN}`), 0) FROM `$GROUP_TABLE_NAME`")
    suspend fun getMaxOrder(): Double

    @Transaction
    @Query("SELECT COALESCE(MIN(`${GroupBean.ORDER_POSITION_COLUMN}`), 0) FROM `$GROUP_TABLE_NAME`")
    suspend fun getMinOrder(): Double

    @Transaction
    @Query(
        "UPDATE `$GROUP_TABLE_NAME` " +
                "SET ${GroupBean.ORDER_POSITION_COLUMN} = :orderPosition " +
                "WHERE ${GroupBean.GROUP_ID_COLUMN} = :groupId"
    )
    suspend fun reorderGroup(groupId: String, orderPosition: Double): Int

    @Transaction
    suspend fun reindexOrders() {
        getGroupIds().first().forEachIndexed { index, item ->
            reorderGroup(
                groupId = item,
                orderPosition = (index * ORDER_DELTA) + ORDER_DELTA,
            )
        }
    }

    @Transaction
    suspend fun moveGroupFeedsTo(fromGroupId: String?, toGroupId: String?): Int {
        val feedDao = get<FeedDao>()
        return feedDao.moveFeedToGroup(
            fromGroupId = fromGroupId,
            toGroupId = toGroupId,
            fromGroupFeedMinOrder = feedDao.getMinOrder(groupId = fromGroupId),
            toGroupFeedMaxOrder = feedDao.getMaxOrder(groupId = toGroupId),
            orderDelta = FeedDao.ORDER_DELTA,
        )
    }

    @Transaction
    @Query(
        "UPDATE `$GROUP_TABLE_NAME` SET ${GroupBean.IS_EXPANDED_COLUMN} = :expanded " +
                "WHERE ${GroupBean.GROUP_ID_COLUMN} = :groupId"
    )
    suspend fun changeGroupExpanded(groupId: String, expanded: Boolean): Int

    @Transaction
    @Query("SELECT * FROM `$GROUP_TABLE_NAME` ORDER BY ${GroupBean.ORDER_POSITION_COLUMN}")
    fun getGroupWithFeeds(): Flow<List<GroupWithFeedBean>>

    @Transaction
    @Query("SELECT * FROM `$GROUP_TABLE_NAME` ORDER BY ${GroupBean.ORDER_POSITION_COLUMN}, ${GroupBean.GROUP_ID_COLUMN}")
    fun getGroups(): PagingSource<Int, GroupBean>

    @Query("SELECT * FROM `$GROUP_TABLE_NAME` ORDER BY ${GroupBean.ORDER_POSITION_COLUMN}")
    fun observeAllGroups(): Flow<List<GroupBean>>

    @Transaction
    @Query(
        "SELECT DISTINCT ${GroupBean.GROUP_ID_COLUMN} FROM `$GROUP_TABLE_NAME` " +
                "ORDER BY ${GroupBean.ORDER_POSITION_COLUMN}, ${GroupBean.GROUP_ID_COLUMN}"
    )
    fun getGroupIds(): Flow<List<String>>

    @Transaction
    @Query(
        "SELECT EXISTS (SELECT 1 FROM `$GROUP_TABLE_NAME` " +
                "WHERE ${GroupBean.IS_EXPANDED_COLUMN} = 1)"
    )
    fun existsExpandedGroup(): Flow<Int>

    @Transaction
    @Query("SELECT COUNT(*) FROM `$GROUP_TABLE_NAME` WHERE ${GroupBean.NAME_COLUMN} LIKE :name")
    suspend fun containsByName(name: String): Int

    @Transaction
    @Query("SELECT COUNT(*) FROM `$GROUP_TABLE_NAME` WHERE ${GroupBean.GROUP_ID_COLUMN} LIKE :groupId")
    suspend fun containsById(groupId: String): Int

    @Transaction
    @Query(
        "SELECT ${GroupBean.GROUP_ID_COLUMN} FROM `$GROUP_TABLE_NAME` " +
                "WHERE ${GroupBean.NAME_COLUMN} LIKE :name " +
                "LIMIT 1"
    )
    suspend fun queryGroupIdByName(name: String): String

    @Transaction
    @Query("UPDATE `$GROUP_TABLE_NAME` SET ${GroupBean.IS_EXPANDED_COLUMN} = NOT :collapse")
    suspend fun collapseAllGroup(collapse: Boolean): Int

    // NULL sorts the default group first. Both headers and children need the same group key
    // when imported groups share a position. The URL breaks ties between sibling feeds.
    @Transaction
    @RewriteQueriesToDropUnusedColumns
    @Query(
        "WITH feed_counts AS (SELECT ${FeedBean.GROUP_ID_COLUMN}, COUNT(*) AS feed_count, " +
                "    SUM(CASE WHEN ${FeedBean.MUTE_COLUMN} THEN 1 ELSE 0 END) AS muted_feed_count " +
                "    FROM `$FEED_TABLE_NAME` GROUP BY ${FeedBean.GROUP_ID_COLUMN}) " +
                "SELECT " +
                "    NULL AS ${GroupBean.GROUP_ID_COLUMN}, " +
                "    NULL AS ${FeedBean.URL_COLUMN}, " +
                "    COALESCE((SELECT feed_count FROM feed_counts WHERE ${FeedBean.GROUP_ID_COLUMN} IS NULL), 0) AS feed_count, " +
                "    COALESCE((SELECT muted_feed_count FROM feed_counts WHERE ${FeedBean.GROUP_ID_COLUMN} IS NULL), 0) AS muted_feed_count, " +
                "    NULL AS group_order, " +
                "    NULL AS group_key, " +
                "    0 AS is_feed, " +
                "    '' AS feed_order " +
                "WHERE NOT :hideEmptyDefaultGroup OR " +
                "    EXISTS(SELECT 1 FROM `$FEED_TABLE_NAME` WHERE ${FeedBean.GROUP_ID_COLUMN} IS NULL) " +
                "UNION ALL " +
                "SELECT " +
                "    NULL AS ${GroupBean.GROUP_ID_COLUMN}, " +
                "    f.${FeedBean.URL_COLUMN} AS ${FeedBean.URL_COLUMN}, " +
                "    0 AS feed_count, " +
                "    0 AS muted_feed_count, " +
                "    NULL AS group_order, " +
                "    NULL AS group_key, " +
                "    1 AS is_feed, " +
                "    f.${FeedBean.ORDER_POSITION_COLUMN} AS feed_order " +
                "FROM `$FEED_TABLE_NAME` f " +
                "WHERE f.${FeedBean.GROUP_ID_COLUMN} IS NULL AND " +
                "    :defaultGroupIsExpanded AND (NOT f.${FeedBean.MUTE_COLUMN} OR NOT :hideMutedFeed) " +

                "UNION ALL " +
                "SELECT * FROM (" +
                "    SELECT " +
                "        g.${GroupBean.GROUP_ID_COLUMN} AS ${GroupBean.GROUP_ID_COLUMN}, " +
                "        NULL AS ${FeedBean.URL_COLUMN}, " +
                "        COALESCE(c.feed_count, 0) AS feed_count, " +
                "        COALESCE(c.muted_feed_count, 0) AS muted_feed_count, " +
                "        g.${GroupBean.ORDER_POSITION_COLUMN} AS group_order, " +
                "        g.${GroupBean.GROUP_ID_COLUMN} AS group_key, " +
                "        0 AS is_feed, " +
                "        '' AS feed_order " +
                "    FROM `$GROUP_TABLE_NAME` g " +
                "    LEFT JOIN feed_counts c ON c.${FeedBean.GROUP_ID_COLUMN} = g.${GroupBean.GROUP_ID_COLUMN} " +
                "    UNION ALL " +
                "    SELECT " +
                "        NULL AS ${GroupBean.GROUP_ID_COLUMN}, " +
                "        f.${FeedBean.URL_COLUMN} AS ${FeedBean.URL_COLUMN}, " +
                "        0 AS feed_count, " +
                "        0 AS muted_feed_count, " +
                "        g.${GroupBean.ORDER_POSITION_COLUMN} AS group_order, " +
                "        g.${GroupBean.GROUP_ID_COLUMN} AS group_key, " +
                "        1 AS is_feed, " +
                "        f.${FeedBean.ORDER_POSITION_COLUMN} AS feed_order " +
                "    FROM `$FEED_TABLE_NAME` f " +
                "    INNER JOIN `$GROUP_TABLE_NAME` g ON f.${FeedBean.GROUP_ID_COLUMN} = g.${GroupBean.GROUP_ID_COLUMN} AND " +
                "        g.${GroupBean.IS_EXPANDED_COLUMN} = 1 " +
                "    WHERE :hideMutedFeed = 0 OR NOT f.${FeedBean.MUTE_COLUMN}" +
                ")" +
                "ORDER BY group_order, group_key, is_feed, feed_order, ${FeedBean.URL_COLUMN}"
    )
    fun getGroupsAndFeeds(
        defaultGroupIsExpanded: Boolean,
        hideEmptyDefaultGroup: Boolean,
        hideMutedFeed: Boolean,
    ): PagingSource<Int, GroupOrFeedBean>

    companion object {
        const val ORDER_DELTA = 10.0
        const val ORDER_MIN_DELTA = 1E-5
    }
}

data class GroupFeedCount(val groupId: String?, val feedCount: Int, val mutedCount: Int)
