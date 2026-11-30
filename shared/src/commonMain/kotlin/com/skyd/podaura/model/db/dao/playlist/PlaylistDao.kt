package com.skyd.podaura.model.db.dao.playlist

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
import com.skyd.podaura.model.bean.playlist.PLAYLIST_TABLE_NAME
import com.skyd.podaura.model.bean.playlist.PLAYLIST_VIEW_NAME
import com.skyd.podaura.model.bean.playlist.PlaylistBean
import com.skyd.podaura.model.bean.playlist.PlaylistViewBean
import kotlinx.coroutines.flow.Flow

@Dao
@DaoReturnTypeConverters(PagingSourceDaoReturnTypeConverter::class)
interface PlaylistDao {
    @Query("SELECT EXISTS(SELECT 1 FROM $PLAYLIST_TABLE_NAME WHERE ${PlaylistBean.NAME_COLUMN} = :name)")
    suspend fun hasName(name: String): Boolean

    @Query("SELECT * FROM Playlist WHERE playlistId = :playlistId")
    suspend fun getPlaylist(playlistId: String): PlaylistBean?

    @Query("SELECT * FROM Playlist WHERE playlistId = :playlistId")
    fun observePlaylist(playlistId: String): Flow<PlaylistBean?>

    @Query("SELECT EXISTS(SELECT 1 FROM Playlist WHERE mediaSortBy IS NULL)")
    suspend fun hasLegacyMediaSort(): Boolean

    @Query("UPDATE Playlist SET mediaSortBy = :sortBy, mediaSortAsc = :ascending WHERE mediaSortBy IS NULL")
    suspend fun initializeMediaSort(sortBy: String, ascending: Boolean)

    @Query("UPDATE Playlist SET mediaSortBy = :sortBy, mediaSortAsc = :ascending WHERE playlistId = :playlistId")
    suspend fun setMediaSort(playlistId: String, sortBy: String, ascending: Boolean): Int

    @Transaction
    @Query("SELECT * FROM PlaylistView WHERE playlistId = :playlistId")
    fun observePlaylistView(playlistId: String): Flow<PlaylistViewBean>

    @Transaction
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun createPlaylist(playlistBean: PlaylistBean): Long

    @Transaction
    @Query("DELETE FROM $PLAYLIST_TABLE_NAME WHERE ${PlaylistBean.PLAYLIST_ID_COLUMN} = :playlistId")
    suspend fun deletePlaylist(playlistId: String): Int

    @Transaction
    @Query(
        "UPDATE `$PLAYLIST_TABLE_NAME` " +
                "SET ${PlaylistBean.ORDER_POSITION_COLUMN} = :orderPosition " +
                "WHERE ${PlaylistBean.PLAYLIST_ID_COLUMN} = :playlistId"
    )
    suspend fun reorderPlaylist(playlistId: String, orderPosition: Double): Int

    @Transaction
    @Query(
        "UPDATE `$PLAYLIST_TABLE_NAME` SET ${PlaylistBean.NAME_COLUMN} = :name " +
                "WHERE ${PlaylistBean.PLAYLIST_ID_COLUMN} = :playlistId"
    )
    suspend fun renamePlaylist(playlistId: String, name: String): Int

    @Transaction
    @Query("SELECT COALESCE(MAX(`${PlaylistBean.ORDER_POSITION_COLUMN}`), 0) FROM $PLAYLIST_TABLE_NAME")
    suspend fun getMaxOrder(): Double

    @Transaction
    @Query("SELECT COALESCE(MIN(`${PlaylistBean.ORDER_POSITION_COLUMN}`), 0) FROM $PLAYLIST_TABLE_NAME")
    suspend fun getMinOrder(): Double

    @Transaction
    @Query(
        "SELECT `${PlaylistBean.ORDER_POSITION_COLUMN}` FROM $PLAYLIST_TABLE_NAME " +
                "WHERE ${PlaylistBean.PLAYLIST_ID_COLUMN} = :playlistId"
    )
    suspend fun getOrderPosition(playlistId: String): Double?

    @Transaction
    @Query(
        "SELECT EXISTS (SELECT 1 FROM $PLAYLIST_TABLE_NAME " +
                "WHERE ${PlaylistBean.PLAYLIST_ID_COLUMN} = :playlistId)"
    )
    suspend fun exists(playlistId: String): Int

    @Query(
        "SELECT MIN(${PlaylistBean.ORDER_POSITION_COLUMN}) FROM $PLAYLIST_TABLE_NAME WHERE " +
                "${PlaylistBean.ORDER_POSITION_COLUMN} > (" +
                "SELECT ${PlaylistBean.ORDER_POSITION_COLUMN} " +
                "FROM $PLAYLIST_TABLE_NAME " +
                "WHERE ${PlaylistBean.PLAYLIST_ID_COLUMN} = :playlistId" +
                ")"
    )
    suspend fun getNextOrderPosition(playlistId: String): Double?

    @Transaction
    @Query(
        "SELECT * FROM $PLAYLIST_TABLE_NAME " +
                "ORDER BY ${PlaylistBean.ORDER_POSITION_COLUMN}, ${PlaylistBean.PLAYLIST_ID_COLUMN} " +
                "LIMIT 1 OFFSET :index"
    )
    suspend fun getNth(index: Int): PlaylistBean?

    @Transaction
    @Query("SELECT * FROM $PLAYLIST_VIEW_NAME WHERE ${PlaylistBean.PLAYLIST_ID_COLUMN} = :playlistId")
    suspend fun getPlaylistView(playlistId: String): PlaylistViewBean?

    @Transaction
    @RawQuery(observedEntities = [PlaylistViewBean::class])
    fun getPlaylistList(sql: RoomRawQuery): PagingSource<Int, PlaylistViewBean>

    @RawQuery
    suspend fun readPlaylists(sql: RoomRawQuery): List<PlaylistViewBean>

    fun getPlaylistList(
        orderByColumnName: String = PlaylistBean.ORDER_POSITION_COLUMN,
        asc: Boolean = true,
    ): PagingSource<Int, PlaylistViewBean> =
        getPlaylistList(playlistListQuery(orderByColumnName, asc))

    fun playlistListQuery(orderByColumnName: String, asc: Boolean) =
        RoomRawQuery(
            "SELECT * FROM $PLAYLIST_VIEW_NAME " +
                    "ORDER BY `$orderByColumnName` ${if (asc) "ASC" else "DESC"}, ${PlaylistBean.PLAYLIST_ID_COLUMN}"
        )

    @Transaction
    @Query(
        "SELECT ${PlaylistBean.PLAYLIST_ID_COLUMN} FROM $PLAYLIST_TABLE_NAME " +
                "ORDER BY ${PlaylistBean.ORDER_POSITION_COLUMN}, ${PlaylistBean.PLAYLIST_ID_COLUMN}"
    )
    suspend fun getPlaylistIdList(): List<String>

    @Transaction
    suspend fun reindexOrders() = saveOrder(getPlaylistIdList())

    @Transaction
    suspend fun saveOrder(ids: List<String>) {
        ids.forEachIndexed { index, item ->
            reorderPlaylist(
                playlistId = item,
                orderPosition = (index * ORDER_DELTA) + ORDER_DELTA,
            )
        }
    }

    companion object {
        const val ORDER_DELTA = 10.0
        const val ORDER_MIN_DELTA = 1E-5
    }
}
