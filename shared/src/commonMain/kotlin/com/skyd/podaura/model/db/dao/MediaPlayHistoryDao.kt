package com.skyd.podaura.model.db.dao

import androidx.paging.PagingSource
import androidx.room3.Dao
import androidx.room3.DaoReturnTypeConverters
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.RawQuery
import androidx.room3.RoomRawQuery
import androidx.room3.Transaction
import androidx.room3.paging.PagingSourceDaoReturnTypeConverter
import com.skyd.podaura.model.bean.article.ArticleBean
import com.skyd.podaura.model.bean.feed.FeedBean
import com.skyd.podaura.model.bean.history.MEDIA_PLAY_HISTORY_TABLE_NAME
import com.skyd.podaura.model.bean.history.MediaPlayHistoryBean
import com.skyd.podaura.model.bean.history.MediaPlayHistoryWithArticle

@Dao
@DaoReturnTypeConverters(PagingSourceDaoReturnTypeConverter::class)
interface MediaPlayHistoryDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(history: MediaPlayHistoryBean)

    @Query(
        """
        UPDATE $MEDIA_PLAY_HISTORY_TABLE_NAME
        SET ${MediaPlayHistoryBean.DURATION_COLUMN} = :duration,
            ${MediaPlayHistoryBean.LAST_TIME_COLUMN} = :lastTime,
            ${MediaPlayHistoryBean.ARTICLE_ID_COLUMN} = :articleId
        WHERE ${MediaPlayHistoryBean.PATH_COLUMN} = :path
        """
    )
    suspend fun updateMetadata(path: String, duration: Long, lastTime: Long, articleId: String?)

    @Transaction
    suspend fun recordPlaybackStarted(history: MediaPlayHistoryBean) {
        insertIfAbsent(history)
        updateMetadata(history.path, history.duration, history.lastTime, history.articleId)
    }

    @Transaction
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun updateMediaPlayHistory(mediaPlayHistoryBean: MediaPlayHistoryBean)

    @Transaction
    @Query(
        """
        DELETE FROM $MEDIA_PLAY_HISTORY_TABLE_NAME
        WHERE ${MediaPlayHistoryBean.PATH_COLUMN} = :path
        """
    )
    suspend fun deleteMediaPlayHistory(path: String): Int

    @Transaction
    @Query("DELETE FROM $MEDIA_PLAY_HISTORY_TABLE_NAME")
    suspend fun deleteAllMediaPlayHistory(): Int

    @Transaction
    @Query("SELECT * FROM $MEDIA_PLAY_HISTORY_TABLE_NAME WHERE ${MediaPlayHistoryBean.PATH_COLUMN} = :path")
    suspend fun getMediaPlayHistory(path: String): MediaPlayHistoryBean?

    @Query("SELECT * FROM $MEDIA_PLAY_HISTORY_TABLE_NAME WHERE ${MediaPlayHistoryBean.PATH_COLUMN} IN (:paths)")
    suspend fun histories(paths: List<String>): List<MediaPlayHistoryBean>

    @Transaction
    @Query("SELECT * FROM $MEDIA_PLAY_HISTORY_TABLE_NAME ORDER BY ${MediaPlayHistoryBean.LAST_TIME_COLUMN} DESC")
    fun getMediaPlayHistoryList(): PagingSource<Int, MediaPlayHistoryWithArticle>

    @Transaction
    @RawQuery(observedEntities = [MediaPlayHistoryBean::class, FeedBean::class, ArticleBean::class])
    fun searchMediaPlayHistoryList(sql: RoomRawQuery): PagingSource<Int, MediaPlayHistoryWithArticle>

    @Transaction
    @Query(
        """
        UPDATE $MEDIA_PLAY_HISTORY_TABLE_NAME
        SET ${MediaPlayHistoryBean.LAST_PLAY_POSITION_COLUMN} = :lastPlayPosition
        WHERE ${MediaPlayHistoryBean.PATH_COLUMN} = :path
        """
    )
    suspend fun updateLastPlayPosition(path: String, lastPlayPosition: Long): Int
}
