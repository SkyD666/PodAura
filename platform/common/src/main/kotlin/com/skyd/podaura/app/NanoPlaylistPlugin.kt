package com.skyd.podaura.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.skyd.podaura.api.model.bean.playlist.QueueIdentity
import com.skyd.podaura.api.model.repository.IPlayerController
import com.skyd.podaura.nano.capabilities.playlists.PlaylistQueuePreview
import com.skyd.podaura.nano.capabilities.playlists.ViewPlaylist
import com.skyd.podaura.nano.capabilities.playlists.playlistModule
import com.skyd.podaura.ui.screen.playlist.PlaylistRoute
import com.skyd.podaura.ui.screen.playlist.medialist.PlaylistMediaListRoute

internal val playlistPlugin = NanoPlugin(
    id = "playlists",
    modules = arrayOf(playlistModule)
) { scope, navigate ->
    var queue by remember { mutableStateOf<QueueIdentity?>(null) }
    queue?.let { expected ->
        PlaylistQueuePreview(
            expected = expected,
            onDismissRequest = { queue = null },
            read = { scope.get<IPlayerController>().currentQueue() },
        )
    }
    return@NanoPlugin { _, action ->
        if (action is ViewPlaylist) {
            if (action.queue != null && action.id == null) {
                queue = action.queue
            } else {
                navigate(action.id?.let(::PlaylistMediaListRoute) ?: PlaylistRoute)
            }
        }
    }
}
