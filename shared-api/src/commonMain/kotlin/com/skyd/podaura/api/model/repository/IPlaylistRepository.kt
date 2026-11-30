package com.skyd.podaura.api.model.repository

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

interface IPlaylistRepository {
    suspend fun playlists(): List<Playlist>
    suspend fun playlist(id: String): Playlist?
    suspend fun sortPlaylists(sortBy: PlaylistSort, ascending: Boolean?)
    suspend fun sortSettings(): PlaylistSortSettings
    suspend fun movePlaylist(
        id: String,
        toId: String,
        manualFrom: PlaylistSortSettings? = null
    ): PlaylistMoveResult

    /**
     * Inserts the stable ID once. An existing ID is a conflict. A nonempty selection must add media.
     * Source [entries] contribute URLs and article IDs; their other metadata is not copied.
     */
    suspend fun create(
        id: String,
        name: String,
        episodes: List<EpisodeMediaSelection>,
        ifNameAbsent: Boolean = false,
        entries: List<PlaylistEntry> = emptyList(),
    ): PlaylistEditResult

    suspend fun rename(id: String, expectedName: String, newName: String): Boolean
    suspend fun delete(id: String, expectedName: String, expectedUrls: Set<String>): Boolean

    suspend fun contents(id: String): PlaylistContents?
    suspend fun resolveEpisodeMedia(
        articleIds: List<String>,
        format: MediaFormat
    ): List<EpisodeMediaSelection>

    suspend fun edit(
        id: String,
        edit: PlaylistEdit,
        editOptions: PlaylistEditOptions = PlaylistEditOptions(),
    ): PlaylistEditResult
}

enum class PlaylistMoveResult { MOVED, UNCHANGED, SORT_CONFLICT, CHANGED }
