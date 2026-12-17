package com.skyd.podaura.model.repository.feed

import androidx.room3.RoomRawQuery
import com.skyd.podaura.api.model.bean.KeywordMatch
import com.skyd.podaura.api.model.bean.feed.DEFAULT_FEED_GROUP_ID
import com.skyd.podaura.api.model.bean.feed.FeedQuery
import com.skyd.podaura.api.model.bean.feed.FeedRecord
import com.skyd.podaura.model.bean.feed.FEED_TABLE_NAME
import com.skyd.podaura.model.bean.feed.FeedBean
import com.skyd.podaura.model.bean.group.GROUP_TABLE_NAME
import com.skyd.podaura.model.bean.group.GroupBean
import com.skyd.podaura.model.db.dao.FeedDao

internal class FeedQueries(private val feedDao: FeedDao) {
    suspend fun record(url: String): FeedRecord? =
        query(FeedQuery(withinFeedUrls = listOf(url), limit = 1)).singleOrNull()

    suspend fun query(query: FeedQuery): List<FeedRecord> {
        require(query.limit > 0 && query.offset >= 0)
        val arguments = mutableListOf<Any>()
        val filters = mutableListOf("1")
        query.withinFeedUrls?.let { urls ->
            filters += if (urls.isEmpty()) "0" else {
                arguments.addAll(urls)
                "`${FeedBean.URL_COLUMN}` IN (${urls.joinToString { "?" }})"
            }
        }
        query.muted?.let {
            filters += "`${FeedBean.MUTE_COLUMN}` = ?"
            arguments += if (it) 1L else 0L
        }
        query.groupId?.let { groupId ->
            filters += if (groupId == DEFAULT_FEED_GROUP_ID) {
                "`${FeedBean.GROUP_ID_COLUMN}` IS NULL"
            } else {
                arguments += groupId
                "`${FeedBean.GROUP_ID_COLUMN}` = ?"
            }
        }
        if (query.keywords.isNotEmpty()) {
            val columns = listOf(
                FeedBean.TITLE_COLUMN, FeedBean.NICKNAME_COLUMN,
                FeedBean.DESCRIPTION_COLUMN, FeedBean.CUSTOM_DESCRIPTION_COLUMN
            )
            val join = if (query.match == KeywordMatch.ALL) " AND " else " OR "
            filters += query.keywords.joinToString(join, "(", ")") { keyword ->
                val literal =
                    "%${keyword.replace("!", "!!").replace("%", "!%").replace("_", "!_")}%"
                columns.joinToString(" OR ", "(", ")") { column ->
                    arguments += literal
                    "`$column` LIKE ? ESCAPE '!'"
                }
            }
        }
        arguments += query.limit.toLong()
        arguments += query.offset.toLong()
        require(arguments.size <= 999)
        val order = if (query.groupId != null) {
            FeedBean.ORDER_POSITION_COLUMN
        } else {
            "COALESCE(${FeedBean.NICKNAME_COLUMN}, ${FeedBean.TITLE_COLUMN}, '')"
        }
        // Count earlier siblings in the whole group, even for a filtered page.
        val sql = RoomRawQuery(
            """
            SELECT f.*, g.${GroupBean.NAME_COLUMN} AS groupName,
                (SELECT COUNT(*) FROM `$FEED_TABLE_NAME` p
                 WHERE p.${FeedBean.GROUP_ID_COLUMN} IS f.${FeedBean.GROUP_ID_COLUMN}
                   AND (p.${FeedBean.ORDER_POSITION_COLUMN} < f.${FeedBean.ORDER_POSITION_COLUMN}
                     OR (p.${FeedBean.ORDER_POSITION_COLUMN} = f.${FeedBean.ORDER_POSITION_COLUMN}
                       AND p.${FeedBean.URL_COLUMN} <= f.${FeedBean.URL_COLUMN}))) AS position
            FROM (
                SELECT *, $order AS feedOrder FROM `$FEED_TABLE_NAME` WHERE ${filters.joinToString(" AND ")}
                ORDER BY $order, ${FeedBean.URL_COLUMN} LIMIT ? OFFSET ?
            ) f
            LEFT JOIN `$GROUP_TABLE_NAME` g ON g.${GroupBean.GROUP_ID_COLUMN} = f.${FeedBean.GROUP_ID_COLUMN}
            ORDER BY f.feedOrder, f.${FeedBean.URL_COLUMN}
            """.trimIndent()
        ) { statement ->
            arguments.forEachIndexed { index, value ->
                when (value) {
                    is String -> statement.bindText(index + 1, value)
                    is Long -> statement.bindLong(index + 1, value)
                }
            }
        }
        val rows = feedDao.queryFeeds(sql)
        val enabled = feedDao.managedNotificationFeedUrls(rows.map { it.feed.url })
        return rows.map { row ->
            val feed = row.feed
            FeedRecord(
                url = feed.url,
                title = feed.title,
                nickname = feed.nickname,
                description = feed.description,
                customDescription = feed.customDescription,
                muted = feed.mute,
                icon = feed.icon,
                customIcon = feed.customIcon,
                groupId = feed.groupId ?: DEFAULT_FEED_GROUP_ID,
                groupName = row.groupName,
                notificationsEnabled = feed.url in enabled,
                sortXmlArticlesOnUpdate = feed.sortXmlArticlesOnUpdate,
                position = row.position,
            )
        }
    }
}
