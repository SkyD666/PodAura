package com.skyd.podaura.model.repository.playlist

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.map
import androidx.room3.withWriteTransaction
import com.skyd.podaura.api.model.bean.playlist.EpisodeMediaSelection
import com.skyd.podaura.api.model.bean.playlist.MediaFormat
import com.skyd.podaura.api.model.bean.playlist.Playlist
import com.skyd.podaura.api.model.bean.playlist.PlaylistContents
import com.skyd.podaura.api.model.bean.playlist.PlaylistEdit
import com.skyd.podaura.api.model.bean.playlist.PlaylistEditOptions
import com.skyd.podaura.api.model.bean.playlist.PlaylistEditResult
import com.skyd.podaura.api.model.bean.playlist.PlaylistEntry
import com.skyd.podaura.api.model.bean.playlist.PlaylistSort
import com.skyd.podaura.api.model.bean.playlist.PlaylistSortSettings
import com.skyd.podaura.api.model.repository.IPlaylistRepository
import com.skyd.podaura.api.model.repository.PlaylistMoveResult
import com.skyd.podaura.ext.flowOf
import com.skyd.podaura.ext.getOrDefault
import com.skyd.podaura.model.bean.playlist.MediaUrlWithArticleIdBean
import com.skyd.podaura.model.bean.playlist.PlaylistBean
import com.skyd.podaura.model.bean.playlist.PlaylistViewBean
import com.skyd.podaura.model.db.AppDatabase
import com.skyd.podaura.model.db.dao.playlist.PlaylistDao.Companion.ORDER_DELTA
import com.skyd.podaura.model.db.dao.playlist.PlaylistDao.Companion.ORDER_MIN_DELTA
import com.skyd.podaura.model.preference.behavior.playlist.BasePlaylistSortByPreference.Companion.CREATE_TIME
import com.skyd.podaura.model.preference.behavior.playlist.BasePlaylistSortByPreference.Companion.MANUAL
import com.skyd.podaura.model.preference.behavior.playlist.BasePlaylistSortByPreference.Companion.MEDIA_COUNT
import com.skyd.podaura.model.preference.behavior.playlist.BasePlaylistSortByPreference.Companion.NAME
import com.skyd.podaura.model.preference.behavior.playlist.PlaylistSortAscPreference
import com.skyd.podaura.model.preference.behavior.playlist.PlaylistSortByPreference
import com.skyd.podaura.model.repository.BaseRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlin.time.Clock
import kotlin.uuid.Uuid

class PlaylistRepository(
    private val database: AppDatabase,
    private val preferences: DataStore<Preferences>,
    private val editor: PlaylistContentsEditor,
    private val pagingConfig: PagingConfig,
    private val currentQueue: suspend () -> PlaylistContents?,
) : BaseRepository(), IPlaylistRepository {
    private val playlistDao = database.playlistDao()
    private val playlistMediaDao = database.playlistItemDao()

    private suspend fun PlaylistViewBean.updateThumbnails() = apply {
        thumbnails = playlistMediaDao.getPlaylistMediaArticles(
            playlistId = playlist.playlistId,
            count = 4,
        ).mapNotNull { it.getThumbnail() }
    }

    fun requestPlaylist(playlistId: String): Flow<PlaylistViewBean> =
        playlistDao.observePlaylistView(playlistId).map { it.updateThumbnails() }
            .flowOn(Dispatchers.IO)

    fun requestPlaylistList(): Flow<PagingData<PlaylistViewBean>> {
        return preferences.flowOf(
            PlaylistSortByPreference, PlaylistSortAscPreference
        ).distinctUntilChanged().flatMapLatest { (sortBy, sortAsc) ->
            val realSortAsc = sortBy == MANUAL || sortAsc
            Pager(pagingConfig) {
                playlistDao.getPlaylistList(
                    orderByColumnName = sortColumn(sortBy),
                    asc = realSortAsc,
                )
            }.flow.map { pagingData ->
                pagingData.map { playlistView -> playlistView.updateThumbnails() }
            }
        }.flowOn(Dispatchers.IO)
    }

    private fun sortColumn(sortBy: String) = when (sortBy) {
        NAME -> PlaylistBean.NAME_COLUMN
        MEDIA_COUNT -> PlaylistViewBean.ITEM_COUNT_COLUMN
        MANUAL -> PlaylistBean.ORDER_POSITION_COLUMN
        CREATE_TIME -> PlaylistBean.CREATE_TIME_COLUMN
        else -> PlaylistBean.ORDER_POSITION_COLUMN
    }

    override suspend fun playlist(id: String): Playlist? = playlistDao.getPlaylistView(id)?.let {
        toPlaylist(bean = it.playlist, count = it.itemCount, preferences = preferences)
    }

    override suspend fun playlists() = preferences.flowOf(
        PlaylistSortByPreference, PlaylistSortAscPreference,
    ).first().let { (by, asc) ->
        playlistDao.readPlaylists(
            playlistDao.playlistListQuery(sortColumn(by), by == MANUAL || asc)
        ).map { toPlaylist(bean = it.playlist, count = it.itemCount, preferences = preferences) }
    }

    override suspend fun sortPlaylists(sortBy: PlaylistSort, ascending: Boolean?) {
        preferences.edit {
            it[PlaylistSortByPreference.key] = when (sortBy) {
                PlaylistSort.MANUAL -> MANUAL
                PlaylistSort.NAME -> NAME
                PlaylistSort.MEDIA_COUNT -> MEDIA_COUNT
                PlaylistSort.CREATED -> CREATE_TIME
            }
            if (ascending != null && sortBy != PlaylistSort.MANUAL) {
                it[PlaylistSortAscPreference.key] = ascending
            }
        }
    }

    private fun Preferences.playlistSortSettings(): PlaylistSortSettings {
        val sortBy = when (this[PlaylistSortByPreference.key]) {
            NAME -> PlaylistSort.NAME
            MEDIA_COUNT -> PlaylistSort.MEDIA_COUNT
            CREATE_TIME -> PlaylistSort.CREATED
            else -> PlaylistSort.MANUAL
        }
        return PlaylistSortSettings(
            sortBy = sortBy,
            ascending = sortBy == PlaylistSort.MANUAL || (this[PlaylistSortAscPreference.key]
                ?: PlaylistSortAscPreference.default),
        )
    }

    override suspend fun sortSettings() = preferences.data.first().playlistSortSettings()

    private class PlaylistSortSettingsChanged : Exception()

    override suspend fun movePlaylist(id: String, toId: String, manualFrom: PlaylistSortSettings?) =
        try {
            database.withWriteTransaction {
                val prefs = preferences.data.first()
                val settings = prefs.playlistSortSettings()
                if (manualFrom != null && settings != manualFrom) return@withWriteTransaction PlaylistMoveResult.CHANGED
                val ids = if (manualFrom == null) {
                    playlistDao.getPlaylistIdList()
                } else {
                    val by = prefs[PlaylistSortByPreference.key] ?: PlaylistSortByPreference.default
                    playlistDao.readPlaylists(
                        playlistDao.playlistListQuery(sortColumn(by), settings.ascending)
                    ).map { it.playlist.playlistId }
                }
                val from = ids.indexOf(id)
                val to = ids.indexOf(toId)
                if (from < 0 || to < 0) return@withWriteTransaction PlaylistMoveResult.CHANGED
                if (from == to) return@withWriteTransaction PlaylistMoveResult.UNCHANGED
                if (manualFrom == null) {
                    if (settings.sortBy != PlaylistSort.MANUAL) {
                        return@withWriteTransaction PlaylistMoveResult.SORT_CONFLICT
                    }
                    if (reorderPlaylist(fromIndex = from, toIndex = to).first() == 0) {
                        return@withWriteTransaction PlaylistMoveResult.CHANGED
                    }
                } else {
                    val visibleOrder = ids.toMutableList().apply { add(to, removeAt(from)) }
                    playlistDao.saveOrder(visibleOrder)
                    preferences.edit {
                        if (it.playlistSortSettings() != manualFrom) throw PlaylistSortSettingsChanged()
                        it[PlaylistSortByPreference.key] = MANUAL
                    }
                }
                PlaylistMoveResult.MOVED
            }
        } catch (_: PlaylistSortSettingsChanged) {
            // The Room transaction also rolls back its move when the sort preference changed.
            PlaylistMoveResult.CHANGED
        }

    override suspend fun create(
        id: String,
        name: String,
        episodes: List<EpisodeMediaSelection>,
        ifNameAbsent: Boolean,
        entries: List<PlaylistEntry>,
    ): PlaylistEditResult =
        editor.writeMedia(::queueSources) { queue, downloads ->
            require(id.isNotBlank())
            if (playlistDao.getPlaylist(id) != null || ifNameAbsent && playlistDao.hasName(name)) {
                return@writeMedia PlaylistEditResult.Changed
            }
            val add = editor.prepareMediaToAdd(
                id = id,
                episodes = episodes,
                entries = entries,
                queueSources = queue,
                downloads = downloads,
            ) ?: return@writeMedia null
            if ((episodes.isNotEmpty() || entries.isNotEmpty()) && add.rows.isEmpty()) {
                return@writeMedia PlaylistEditResult.NothingPlayable
            }
            val list = PlaylistBean(
                playlistId = id,
                name = name,
                orderPosition = playlistDao.getMaxOrder() + ORDER_DELTA,
                createTime = Clock.System.now().toEpochMilliseconds(),
                deleteMediaOnFinish = false,
            )
            if (playlistDao.createPlaylist(list) == -1L) return@writeMedia PlaylistEditResult.Changed
            editor.appendToPlaylist(id, add.rows)
            PlaylistEditResult.Applied(
                add.summarizeAdditions(
                    playlistId = id,
                    previousRows = emptyList(),
                    insertedRows = add.rows
                )
            )
        }

    override suspend fun delete(id: String, expectedName: String, expectedUrls: Set<String>) =
        database.withWriteTransaction {
            playlistDao.getPlaylist(id)?.name == expectedName &&
                    playlistMediaDao.getPlaylistMediaIdList(id).toSet() == expectedUrls &&
                    playlistDao.deletePlaylist(id) == 1
        }

    override suspend fun rename(id: String, expectedName: String, newName: String) =
        database.withWriteTransaction {
            newName.isNotBlank() && playlistDao.getPlaylist(id)?.name == expectedName &&
                    playlistDao.renamePlaylist(playlistId = id, name = newName) == 1
        }

    override suspend fun contents(id: String) = editor.readPlaylistContents(id)

    override suspend fun resolveEpisodeMedia(articleIds: List<String>, format: MediaFormat) =
        editor.findEpisodeMedia(articleIds = articleIds, format = format)

    private suspend fun queueSources() = currentQueue()?.media.orEmpty().map {
        MediaUrlWithArticleIdBean(url = it.url, articleId = it.articleId)
    }

    override suspend fun edit(id: String, edit: PlaylistEdit, editOptions: PlaylistEditOptions) =
        editor.applyMediaEdit(
            id = id,
            edit = edit,
            editOptions = editOptions,
            queue = null,
            readQueue = ::queueSources,
        ).result

    fun createPlaylist(name: String): Flow<Unit> = flow {
        check(
            create(
                id = Uuid.random().toString(),
                name = name,
                episodes = emptyList()
            ) is PlaylistEditResult.Applied
        )
        emit(Unit)
    }.flowOn(Dispatchers.IO)

    fun deletePlaylist(playlistId: String): Flow<Int> = flow {
        emit(playlistDao.deletePlaylist(playlistId = playlistId))
    }.flowOn(Dispatchers.IO)

    fun renamePlaylist(playlistId: String, newName: String): Flow<Int> = flow {
        emit(playlistDao.renamePlaylist(playlistId = playlistId, name = newName))
    }.flowOn(Dispatchers.IO)

    fun reorderPlaylist(
        fromIndex: Int,
        toIndex: Int,
    ): Flow<Int> = flow {
        if (preferences.getOrDefault(PlaylistSortByPreference) != MANUAL ||
            fromIndex == toIndex
        ) {
            emit(0)
            return@flow
        }
        val fromPlaylist = playlistDao.getNth(fromIndex)
        if (fromPlaylist == null) {
            emit(0)
            return@flow
        }
        val prevPlaylist = if (fromIndex < toIndex) {
            playlistDao.getNth(toIndex)
        } else {
            if (toIndex - 1 >= 0) playlistDao.getNth(toIndex - 1) else null
        }

        val prevOrder: Double
        val nextOrder: Double

        if (prevPlaylist == null) {  // Insert to first
            val minOrder = playlistDao.getMinOrder()
            prevOrder = minOrder - ORDER_DELTA * 2
            nextOrder = minOrder
        } else {
            val nextPlaylist = playlistDao.getNth(
                index = if (fromIndex < toIndex) toIndex + 1 else toIndex,
            )
            if (nextPlaylist == null) {
                val maxOrder = playlistDao.getMaxOrder()
                prevOrder = maxOrder
                nextOrder = maxOrder + ORDER_DELTA * 2
            } else {
                prevOrder = prevPlaylist.orderPosition
                nextOrder = nextPlaylist.orderPosition
            }
        }
        if (nextOrder - prevOrder < ORDER_MIN_DELTA * 2) {
            playlistDao.reindexOrders()
            emit(reorderPlaylist(fromIndex = fromIndex, toIndex = toIndex).first())
            return@flow
        } else {
            emit(
                playlistDao.reorderPlaylist(
                    playlistId = fromPlaylist.playlistId,
                    orderPosition = (prevOrder + nextOrder) / 2.0,
                )
            )
        }
    }.flowOn(Dispatchers.IO)
}
