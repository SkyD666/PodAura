package com.skyd.podaura.api.model.repository

import com.skyd.podaura.api.model.bean.playlist.PlaylistContents
import com.skyd.podaura.api.model.bean.playlist.PlaylistEdit
import com.skyd.podaura.api.model.bean.playlist.PlaylistEditOptions
import com.skyd.podaura.api.model.bean.playlist.PlaylistEditResult
import com.skyd.podaura.api.model.bean.playlist.QueueIdentity
import kotlinx.coroutines.flow.Flow

interface IPlayerController {
    /** Returns null for an absent or empty queue. Neither reading nor editing opens a session. */
    suspend fun currentQueue(): PlaylistContents?
    suspend fun editQueue(
        queue: QueueIdentity,
        edit: PlaylistEdit,
        editOptions: PlaylistEditOptions
    ): PlaylistEditResult

    /** Collect once to request playback and receive correlated start feedback. */
    fun play(playlistId: String, url: String): Flow<PlaylistPlayResult>
}

enum class PlaylistPlayResult { UNAVAILABLE, REQUESTED, STARTED, ENDED_BEFORE_START }
